package legend.game.submap.fieldparty;

import legend.game.unpacker.DevelopmentAssetSource;
import legend.game.release.ReleaseRuntime;

import legend.game.modding.events.submap.SubmapLoadEvent;
import legend.game.modding.events.RenderEvent;
import legend.game.modding.events.engine.EngineStateChangeEvent;
import legend.game.scripting.ScriptLifecycleEvent;
import legend.game.submap.*;
import legend.game.submap.dartfield.DartFieldMod;
import legend.game.tmd.TmdObjTable1c;
import legend.game.types.CContainer;
import legend.game.types.Model124;
import legend.game.unpacker.FileData;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;
import legend.core.gte.MV;
import org.joml.Vector3f;
import java.nio.file.*;
import java.util.*;
import static legend.core.GameEngine.*;
import static legend.game.EngineStates.currentEngineState_8004dd04;
import static legend.game.Graphics.GsGetLw;
import static legend.game.Graphics.vsyncMode_8007a3b8;
import static legend.game.scripting.ScriptState.*;

/** Default-off Shana/Lavitz cut7 experiment through existing mod lifecycle events. */
@Mod(id="field_party_hd_probe",version="^3.0.0")
public final class FieldPartyMod {
  public static volatile boolean enabled=true;
  public static final long[] created=new long[FieldPartyModel.ALL.length],deleted=new long[FieldPartyModel.ALL.length],draws=new long[FieldPartyModel.ALL.length];
  public static long visibilityFallbacks,identityRejections,failures;
  /** Step-turn clips played / submitted to the renderer / skipped (too small), and direction self-check against the real world matrix. */
  /** TEST HOOK (trial fixtures only): draw this turn clip at this progress for the character instead of the native pose. Off when fixtureProgress < 0. */
  public static volatile int fixtureCharacter=-1;public static volatile String fixtureClip;public static volatile float fixtureProgress=-1;
  public static final long[] rotMoving=new long[FieldPartyModel.ALL.length],rotStationary=new long[FieldPartyModel.ALL.length];public static final java.util.Set<String> rotAnims=java.util.concurrent.ConcurrentHashMap.newKeySet();
  /** Frames drawn with the authored clasped-hands idle (native slot 0, stationary). */
  private final java.util.Set<String> diagSeen=new java.util.HashSet<>();
  public static final long[] claspedDraws=new long[FieldPartyModel.ALL.length];
  public static final long[] turnsPlayed=new long[FieldPartyModel.ALL.length],turnDraws=new long[FieldPartyModel.ALL.length],turnsSkipped=new long[FieldPartyModel.ALL.length],turnSignOk=new long[FieldPartyModel.ALL.length],turnSignBad=new long[FieldPartyModel.ALL.length];
  /** Frames drawn with authored walk/run clips, plus a histogram of native animation slot x moving/still per character (diagnostic). */
  public static final long[] locoDraws=new long[FieldPartyModel.ALL.length];public static final java.util.Map<String,Long> animHist=new java.util.concurrent.ConcurrentHashMap<>();public static volatile String fixtureLoco;
  /** Frames the rigid HD prop (Kongol's axe on the native blade part) was queued. */
  public static final long[] propDraws=new long[FieldPartyModel.ALL.length];
  /** Per natural locomotion frame: {distance travelled this frame, cycle count after advancing, 0 walk / 1 run, new-run flag}; for the offline foot-slide check. */
  public static final java.util.concurrent.ConcurrentLinkedQueue<float[]> locoLog=new java.util.concurrent.ConcurrentLinkedQueue<>();
  private record Target(int character,FieldPartyModel.Spec spec,TmdObjTable1c[] tables,Path assets,Path source,Path turns,Path clasped,Path loco,Path axe,Path foldedPose) { }
  private static final String HASCHEL_CUT11_CLASPED="fieldparty.haschelCut11Clasped";

  static Path claspedPath(FieldPartyModel.Spec spec,int cut){
    String value=spec==FieldPartyModel.HASCHEL&&cut==11?System.getProperty(HASCHEL_CUT11_CLASPED):null;
    if(value==null)value=System.getProperty("fieldparty."+spec.name()+"Clasped");
    return value==null?null:Path.of(value);
  }
  private static final class Entry {
    final SubmapObject210 owner;final Target target;final FieldPartyModel mesh;FieldPartyProp prop;
    long mask;boolean replacing,wasHd,drawsTurn,drawsClasp,drawsLoco,wasLoco,hasLast;double locoCycles;float lastX,lastZ;final long idleStart=System.nanoTime();
    String turnClip;int turnFrames;float turnSign;final MV turnRoot=new MV();final Vector3f turnLeft=new Vector3f();String lastMode="";static int modeLogs;int gapFrames;float lastMoveDist;long perfStartNs,perfLastNs;int perfFrames;
    Entry(SubmapObject210 owner,Target target,FieldPartyModel mesh){this.owner=owner;this.target=target;this.mesh=mesh;}
  }
  /** Extra opt-in host cuts (comma list); only specs with cut -1 apply there, still gated by exact model fingerprint. */
  /** A prop on a native part that the game itself hides at times (Rose's drawn blade, part 17) is only drawn while the native part is visible. */
  private static boolean propVisible(Entry e){return e.target.spec.name().equals("shana30w")?((e.mask>>>2)&3L)==0:e.target.spec.name().equals("miranda423w")?((e.mask>>>2)&7L)==0:e.target.spec.name().equals("meru190")?((e.mask>>>27)&1L)==0:!e.target.spec.name().startsWith("rose121w")||((e.mask>>>17)&1L)==0;}
  private static boolean extraCut(int cut){if(legend.game.submap.dartfield.DartFieldMod.inPlan(cut))return true;var list=System.getProperty("fieldparty.extraCuts");if(list==null)return false;for(var part:list.split(","))if(part.trim().equals(Integer.toString(cut)))return true;return false;}
  /** REVIEW AID (default 0 = off): bit mask of native parts left visible under the HD body, e.g. -Dfieldparty.keepNativePartMask=4 shows native part 2 (the blade) so a prop can be compared against it. */
  /** OPT-IN (-Dfieldparty.ignoreMask=kongol107,...): spec names whose HD body stays drawn when the native script hides only some parts (cut 327 Kongol hides 6 of 17 parts in one pose). */
  private static final Set<String> IGNORE_MASK=new HashSet<>(Arrays.asList(System.getProperty("fieldparty.ignoreMask","").split(",")));
  private static final long KEEP_NATIVE_PARTS=Long.getLong("fieldparty.keepNativePartMask",0L);
  /** Rigid HD prop payload for a spec: -Dfieldparty.<name>Prop (generic) or -Dfieldparty.<name>Axe (Kongol axe, kept for compatibility). */
  private static Path propPath(String name){var v=System.getProperty("fieldparty."+name+"Prop");if(v==null)v=System.getProperty("fieldparty."+name+"Axe");return v==null?null:Path.of(v);}
  private static boolean lavitzSpearConfigured(){
    return System.getProperty("fieldparty.lavitz112Assets")!=null&&System.getProperty("fieldparty.lavitz112Source")!=null&&propPath("lavitz112")!=null;
  }
  /** Authored Pose Studio pose JSON for Kongol's folded-arms or Meru's Cut 381 hammer-hold animation. */
  private static Path foldedPosePath(FieldPartyModel.Spec spec){var v=System.getProperty("fieldparty."+spec.name()+"FoldedPose");if(v==null&&spec.name().equals("kongol96"))v=System.getProperty("fieldparty.kongol96Pose");if(v==null&&FieldPartyModel.isKongol(spec))v=System.getProperty("fieldparty.kongolFoldedPose");if(v==null&&spec.name().equals("meru190"))v=System.getProperty("fieldparty.meruHammerPose");if(v==null&&spec.name().equals("miranda423w"))v=System.getProperty("fieldparty.miranda423wPose");if(v==null&&(spec.name().equals("albert689")||spec.name().equals("albert869")))v=System.getProperty("fieldparty.albertSpearPose");if(v==null&&FieldPartyModel.isUnarmedAlbert(spec))v=System.getProperty("fieldparty.albertIdlePose");return v==null?null:Path.of(v);}
  private static List<Path> animCorrectionPaths(){
    var v=System.getProperty("fieldparty.animCorrection");
    if(v==null||v.isBlank())return List.of();
    var out=new ArrayList<Path>();
    for(var p:v.split("[;,]"))if(!p.isBlank())out.add(Path.of(p.trim()));
    return out;
  }
  private static FieldPartyMod active;
  private final Set<Integer> skipLogged=new HashSet<>();
  private final Map<Integer,Entry> entries=new HashMap<>();
  private final List<Target> targets=new ArrayList<>();
  private final Set<Target> failed=Collections.newSetFromMap(new IdentityHashMap<>());
  /** Opt-in global FieldParty matching (-Dfieldparty.globalMatch=true): activates exact canonical TMD fingerprint matching for playable party specs across any cut while preserving dedicated Cut 704 Rose and protected Albert ownership guards. */
  public static boolean isGlobalMatch(){return Boolean.getBoolean("fieldparty.globalMatch");}
  /** True when a dedicated single-owner mod (AlbertFieldMod on protected cuts, or RoseFieldMod when configured on Cut 704) owns this spec on the given cut. */
  public static boolean shouldSkipForDedicatedOwner(FieldPartyModel.Spec spec,int cut){
    if(spec.name().startsWith("albert")&&(cut==11||cut==93||cut==212||cut==232||cut==327))return true;
    if(spec==FieldPartyModel.ROSE&&cut==legend.game.submap.rosefield.RoseFieldMod.CUT&&legend.game.submap.rosefield.RoseFieldMod.isConfigured())return true;
    return false;
  }
  private SMap smap;
  public FieldPartyMod(){if(active!=null)active.clear();active=this;boolean on=isGlobalMatch()||Boolean.getBoolean("fieldparty.cut7")||Boolean.getBoolean("fieldparty.cut11")||Boolean.getBoolean("fieldparty.cut461")||Boolean.getBoolean("fieldparty.cutMiranda")||System.getProperty("fieldparty.extraCuts")!=null||Boolean.getBoolean("fieldparty.lloydCloaked")||lavitzSpearConfigured()||!animCorrectionPaths().isEmpty();org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).info("FieldParty mod constructed; registered={}",on);if(on)EVENTS.register(this);}
  @EventListener public void load(SubmapLoadEvent event){
    clear();targets.clear();failed.clear();smap=null;
    if(!(event.getSubmap() instanceof RetailSubmap retail))return;
    boolean animCorrCut=!animCorrectionPaths().isEmpty();
    boolean global=isGlobalMatch();
    boolean partyCut = global||retail.cut==7||retail.cut==11||retail.cut==461||retail.cut==371||retail.cut==373||retail.cut==375||extraCut(retail.cut)||animCorrCut;
    boolean lloydCut = (retail.cut==15||retail.cut==87||retail.cut==FieldPartyModel.LLOYD_CLOAKED.cut())&&Boolean.getBoolean("fieldparty.lloydCloaked");
    // The spear pose follows the exact native clip into other hosts when armed HD Lavitz is configured.
    final var spearHosts = !partyCut&&lavitzSpearConfigured()
      ? event.submapObjects.stream().filter(object -> object.animations.stream().anyMatch(LavitzSpearPose::matchesClip)).toList()
      : java.util.List.<legend.game.submap.SubmapObject>of();
    if(!partyCut&&!lloydCut&&spearHosts.isEmpty())return;
    var specs=FieldPartyModel.ALL;
    var claimedTables=Collections.newSetFromMap(new IdentityHashMap<TmdObjTable1c[],Boolean>());
    for(int character=0;character<specs.length;character++){
      var spec=specs[character];
      if(shouldSkipForDedicatedOwner(spec,retail.cut))continue; // dedicated authoritative owner (Albert protected cuts; Rose Cut 704 when RoseFieldMod is configured)
      final boolean spearOnly = spec==FieldPartyModel.LAVITZ112&&!spearHosts.isEmpty();
      if(!spearOnly&&(spec==FieldPartyModel.LLOYD_CLOAKED ? !lloydCut : !partyCut||spec.cut()>=0&&spec.cut()!=retail.cut&&!extraCut(retail.cut)&&!global))continue;
      String root=System.getProperty("fieldparty."+spec.name()+"Assets"),master=System.getProperty("fieldparty."+spec.name()+"Source");
      if(root==null||(!ReleaseRuntime.enabled()&&master==null))continue;
      try {
        var source=ReleaseRuntime.enabled()?null:Path.of(master);var assets=Path.of(root);
        FieldPartyModel.verifiedData(assets,source,spec);
        var nativeFile=DevelopmentAssetSource.fieldPath("SECT/"+spec.archive()+"/"+spec.bank()+"/"+spec.nativeFile());
        if(!FieldPartyModel.hash(nativeFile).equals(spec.nativeSha()))throw new IllegalArgumentException("Party canonical source changed");
        var canonical=new CContainer("Verified "+spec.name(),new FileData(Files.readAllBytes(nativeFile)));
        String identity=DartFieldMod.fingerprint(canonical.tmdPtr_00.tmd.objTable);
        int canonicalParts=canonical.tmdPtr_00.tmd.objTable.length;
        for(var object:spearOnly?spearHosts:event.submapObjects)if(object.model!=null&&object.model.tmdPtr_00.tmd.objTable.length==canonicalParts&&identity.equals(DartFieldMod.fingerprint(object.model.tmdPtr_00.tmd.objTable))&&claimedTables.add(object.model.tmdPtr_00.tmd.objTable))targets.add(new Target(character,spec,object.model.tmdPtr_00.tmd.objTable,assets,source,System.getProperty("fieldparty."+spec.name()+"Turns")==null?null:Path.of(System.getProperty("fieldparty."+spec.name()+"Turns")),claspedPath(spec,retail.cut),System.getProperty("fieldparty."+spec.name()+"Loco")==null?null:Path.of(System.getProperty("fieldparty."+spec.name()+"Loco")),propPath(spec.name()),foldedPosePath(spec)));
      }catch(Exception e){org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).warn("Party candidate unavailable; native fallback: {}: {}",spec.name(),e.toString());}
    }
    smap=event.getEngineState();
    org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).info("FieldParty load: cut={} objects={} matchedTargets={}",retail.cut,event.submapObjects.size(),targets.size());
  }
  @EventListener public void render(RenderEvent event){if(smap!=null&&(currentEngineState_8004dd04!=smap||switch(smap.smapLoadingStage_800cb430){case TRANSITION_TO_ENGINE_STATE_18,TRANSITION_TO_COMBAT_19,TRANSITION_TO_TITLE_20,TRANSITION_TO_FMV_21 -> true;default -> false;})){clear();targets.clear();smap=null;}}
  @EventListener public void state(EngineStateChangeEvent event){if(smap!=null&&event.engineState!=smap){clear();targets.clear();smap=null;}}
  @EventListener public void lifecycle(ScriptLifecycleEvent event){
    int index=event.scriptIndex;
    if(event.getLifecycle()==ScriptLifecycleEvent.Lifecycle.PRE_DEALLOCATE){remove(index);return;}
    var entry=entries.get(index);
    if(event.getLifecycle()==ScriptLifecycleEvent.Lifecycle.POST_RENDER_CALLBACK){
      if(entry != null && entry.replacing) {
        final var model = entry.owner.model_00;
        final int character = entry.target.character;
        model.partInvisible_f4 = entry.mask;
        entry.replacing = false;
        entry.mesh.queue(model);
        if(legend.game.npc.UserNpcReplacement.hasActiveRules()) legend.game.npc.UserNpcReplacement.submitHd(model);
        if(legend.game.devbridge.NativeActorDiscovery.enabled()) {
          legend.game.devbridge.NativeActorDiscovery.submitHd(model);
        }
        final boolean propQueued = entry.prop != null && propVisible(entry) && entry.prop.queue(model, entry.mesh);
        if(propQueued) propDraws[character]++;
        entry.wasHd = true;
        draws[character]++;
        if(entry.drawsTurn) turnDraws[character]++;
        if(entry.drawsClasp) claspedDraws[character]++;
        if(entry.drawsLoco) locoDraws[character]++;
        if(entry.target.spec.name().equals(PARITY_TRACE)) traceParity(entry, propQueued);
      }
      return;
    }
    if(event.getLifecycle()!=ScriptLifecycleEvent.Lifecycle.PRE_RENDER_CALLBACK||smap==null)return;
    if(currentEngineState_8004dd04!=smap){clear();smap=null;return;}
    var state=SCRIPTS.getState(index);if(state==null||!(state.innerStruct_00 instanceof SubmapObject210 owner))return;
    Target target=null;for(var candidate:targets)if(DartFieldMod.sameTables(owner.model_00,candidate.tables)){target=candidate;break;}
    if(TRACE&&traceCount<800)trace(index,owner,state,target,entry);
    if(entry!=null&&(entry.owner!=owner||entry.target!=target)){remove(index);entry=null;}
    if(target==null){identityRejections++;return;}
    // An imported field body draws this model this frame; the built-in HD model takes over again if it cannot.
    if(legend.game.submap.dartfield.ImportedPartyFieldDraw.handles(owner.model_00)){if(entry!=null)remove(index);return;}
    boolean lloyd = target.spec == FieldPartyModel.LLOYD_CLOAKED;
    boolean lloydWalking = lloyd && owner.animIndex_132 == 1;
    boolean lloydGuard = lloyd && owner.animIndex_132==8 && owner.movementTicks_144==0
      && owner.model_00.totalFrames_9a==80 && smap.submap instanceof RetailSubmap retail && retail.cut==87;
    boolean unsupportedLloydPose = lloyd && !lloydWalking && !lloydGuard
      && (owner.animIndex_132!=0 || owner.movementTicks_144!=0);
    long nativeMask=owner.model_00.partInvisible_f4;
    boolean maskBlocks=nativeMask!=0&&!(IGNORE_MASK.contains(target.spec.name())&&nativeMask!=-1L&&(nativeMask&((1L<<owner.model_00.modelParts_00.length)-1))!=((1L<<owner.model_00.modelParts_00.length)-1)); // opt-in: a partial hide mask (pose variants) keeps the HD body; a fully hidden model stays hidden
    if(!enabled||unsupportedLloydPose||owner.hidden_128||state.hasAnyFlag(FLAG_RENDERER_NOT_SET|FLAG_CHILD_SCRIPT)||maskBlocks){
      if(entry==null&&skipLogged.add(index))org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).info("FieldParty target {} script {} sobj {} skipped: enabled={} hidden={} flags={} mask={}",target.spec.name(),index,owner.sobjIndex_12e,enabled,owner.hidden_128,state.hasAnyFlag(FLAG_RENDERER_NOT_SET|FLAG_CHILD_SCRIPT),owner.model_00.partInvisible_f4);
      if(entry!=null&&entry.wasHd){DartFieldMod.invalidateNativeCoordinates(owner.model_00);entry.wasHd=false;}
      if(maskBlocks)visibilityFallbacks++;return;
    }
    if(entry==null&&!failed.contains(target)){
      try{var made=new FieldPartyModel(target.assets,target.source,target.spec);
        if(target.turns!=null){try{made.loadTurns(target.turns,target.assets,target.spec);}catch(Exception e){org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).warn("Turn clips unavailable; native-cue turns: {}: {}",target.spec.name(),e.toString());}}
        if(target.clasped!=null){try{made.loadClasped(target.clasped,target.assets,target.spec);
          if(TRACE&&FieldPartyModel.isHaschel(target.spec))org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).info("FieldParty {} idle loaded from {}",target.spec.name(),target.clasped);
        }catch(Exception e){org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).warn("Clasped idle unavailable; native-cue idle: {}: {}",target.spec.name(),e.toString());}}
        if(target.loco!=null){try{made.loadLoco(target.loco,target.assets,target.spec);}catch(Exception e){org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).warn("Locomotion clips unavailable; native-cue walk: {}: {}",target.spec.name(),e.toString());}}
        if(target.foldedPose!=null){try{made.loadFoldedPose(target.foldedPose,target.spec);}catch(Exception e){org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).warn("Folded pose unavailable; native-cue arms: {}: {}",target.spec.name(),e.toString());}}
        if(target.spec==FieldPartyModel.KONGOL96){final var s3=System.getProperty("fieldparty.kongol96Slot3Pose");final var s8=System.getProperty("fieldparty.kongol96Slot8Pose");if(s3!=null||s8!=null){try{made.loadKongol96ExtraPoses(s3==null?null:Path.of(s3),s8==null?null:Path.of(s8),target.spec);}catch(Exception e){org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).warn("Kongol96 extra poses unavailable: {}",e.toString());}}}
        for(final var corrPath:animCorrectionPaths()){try{made.addAnimationCorrection(corrPath,target.spec);org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).info("Loaded generic animation correction {} for {}",corrPath,target.spec.name());}catch(Exception e){org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).warn("Animation correction {} skipped for {}: {}",corrPath,target.spec.name(),e.toString());}}
        final var horizontalPose=(target.spec==FieldPartyModel.ALBERT689||target.spec==FieldPartyModel.ALBERT869)
          ?System.getProperty("fieldparty.albertHorizontalSpearPose"):null;
        if(horizontalPose!=null){try{made.loadHorizontalSpearPose(Path.of(horizontalPose),target.spec);}catch(Exception e){org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).warn("Horizontal Albert spear pose unavailable: {}",e.toString());}}
        entry=new Entry(owner,target,made);
        try {
          if(target.axe!=null) {
            entry.prop=new FieldPartyProp(target.axe,target.spec,made);
          } else if(target.spec==FieldPartyModel.LAVITZ15W) {
            throw new IllegalArgumentException("Armed Lavitz spear is not configured");
          }
        } catch(final Exception e) {
          if(target.spec==FieldPartyModel.LAVITZ15W) {
            // Keep the native hand and its spear together if the HD pair is incomplete.
            made.delete();
            failed.add(target);
            org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).warn("Prop unavailable; native fallback: {}: {}",target.spec.name(),e.toString());
            return;
          }
          org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).warn("Prop unavailable; no HD prop: {}: {}",target.spec.name(),e.toString());
        }
        entries.put(index,entry);created[target.character]++;org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).info("FieldParty created {} for script {} sobj {} at {} parts={}",target.spec.name(),index,owner.sobjIndex_12e,owner.model_00.coord2_14.coord.transfer,owner.model_00.modelParts_00.length);}
      catch(Exception e){failed.add(target);failures++;org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).error("Party mesh failed; native fallback",e);}
    }
    if(entry==null)return;
    if(lloydWalking&&!entry.mesh.hasLoco("walk") || lloydGuard&&!entry.mesh.hasClasped()){
      if(entry.wasHd){DartFieldMod.invalidateNativeCoordinates(owner.model_00);entry.wasHd=false;}
      return;
    }
    try{
      if(entry.prop!=null)entry.prop.prepare(owner.model_00,entry.mesh,owner.animIndex_132);
      final int currentCut=smap.submap instanceof RetailSubmap retail?retail.cut:-1;
      final boolean haschel=FieldPartyModel.isHaschel(target.spec);
      final boolean scopedHaschel=haschel&&System.getProperty(HASCHEL_CUT11_CLASPED)!=null;
      final boolean scopedClasp=scopedHaschel&&target.spec==FieldPartyModel.HASCHEL&&currentCut==11;
      final boolean ownerPosture=scopedClasp&&entry.mesh.hasCut11OwnerPosture()&&owner.sobjIndex_12e==2&&smap.currentSubmapScene()==0;
      final boolean legacyHaschel=haschel&&!scopedHaschel&&entry.mesh.hasClasped();
      // Cut 11 keeps script-driven facing without selecting an authored step-turn clip.
      var actor=owner;entry.mesh.setPlant(actor.movementTicks_144==0);boolean stepTurn=!legacyHaschel&&!scopedClasp&&actor.rotationFrames_188>0&&actor.movementTicks_144==0&&(actor.animIndex_132==0||actor.animIndex_132==1);
      if(actor.rotationFrames_188>0){(actor.movementTicks_144>0?rotMoving:rotStationary)[target.character]++;rotAnims.add(target.spec.name()+":"+(actor.movementTicks_144>0?"moving":"still")+":slot"+actor.animIndex_132);}
      if(stepTurn){
        if(entry.turnClip==null){
          float total=(float)Math.toDegrees(actor.rotationAmount_17c.y*actor.rotationFrames_188);String clip=turnClipFor(total,actor.rotationFrames_188);
          if(clip==null)turnsSkipped[target.character]++;
          else if(entry.mesh.hasTurn(clip)){entry.turnClip=clip;entry.turnFrames=actor.rotationFrames_188;entry.turnSign=Math.signum(actor.rotationAmount_17c.y);GsGetLw(actor.model_00.coord2_14,entry.turnRoot);entry.turnLeft.set(entry.turnRoot.transform(new Vector3f(1,0,0)));turnsPlayed[target.character]++;}
        }
      }else finishTurn(entry,target.character);
      var at=actor.model_00.coord2_14.coord.transfer;float px=at.x,pz=at.z;float dist=entry.hasLast?(float)Math.hypot(px-entry.lastX,pz-entry.lastZ):0f;entry.lastX=px;entry.lastZ=pz;entry.hasLast=true;
      animHist.merge(target.spec.name()+":slot"+actor.animIndex_132+":"+(actor.movementTicks_144>0?"moving":"still"),1L,Long::sum);
      // The script drops movementTicks to 0 for a few frames between move segments while the actor is still in its walk/run slot; the native-cue pose in those frames reads as a flicker next to the authored cycle, so the authored clip is held (at the last travelled distance) for a short gap.
      boolean gapHold=false;
      if(!lloydWalking&&!stepTurn&&(!scopedHaschel||actor.rotationFrames_188==0)&&actor.movementTicks_144==0&&entry.wasLoco&&locoClipFor(actor.animIndex_132)!=null&&entry.gapFrames<LOCO_GAP_FRAMES){entry.gapFrames++;gapHold=true;dist=entry.lastMoveDist;}
      else if(actor.movementTicks_144>0){entry.gapFrames=0;float capped=Math.min(dist,5f);entry.lastMoveDist=entry.lastMoveDist==0f?capped:entry.lastMoveDist*0.8f+capped*0.2f;} // smoothed and capped: a one-off teleport-sized step must not spin the held cycle
      String loco=lloydWalking?"walk":!stepTurn&&(actor.movementTicks_144>0||gapHold)?locoClipFor(actor.animIndex_132):null;
      if(fixtureLoco!=null&&fixtureCharacter==target.character&&fixtureProgress>=0)loco=fixtureLoco; // TEST HOOK: forced walk/run at a fixed cycle position (labelled fixture)
      boolean useLoco=loco!=null&&entry.mesh.hasLoco(loco);
      if(useLoco&&fixtureLoco==null){if(!entry.wasLoco)entry.locoCycles=0;entry.locoCycles+=dist/entry.mesh.locoStride(loco);if(lloyd||target.spec.name().equals("meru"))locoLog.add(new float[]{dist,(float)entry.locoCycles,loco.equals("walk")?0f:1f,entry.wasLoco?0f:1f});}
      entry.wasLoco=useLoco;
      entry.drawsLoco=useLoco;
      boolean forced=fixtureLoco==null&&fixtureCharacter==target.character&&fixtureProgress>=0&&fixtureClip!=null&&entry.mesh.hasTurn(fixtureClip);
      entry.drawsTurn=forced||(stepTurn&&entry.turnClip!=null);
      entry.drawsClasp=!useLoco&&!entry.drawsTurn&&entry.mesh.hasClasped()&&actor.movementTicks_144==0
        &&(!entry.mesh.hasCut11OwnerPosture()||ownerPosture)
        &&(lloydGuard||!lloyd&&(scopedHaschel
          ?ownerPosture
            ?haschelOwnerPostureCue(actor.animIndex_132,actor.model_00)
            :haschelIdleSlot(currentCut,scopedClasp,actor.animIndex_132,actor.rotationFrames_188>0)
          :actor.animIndex_132==0||claspSlot(target.spec.name(),actor.animIndex_132)||legacyHaschel&&switch(actor.animIndex_132){case 1,3,9,10,11,13,14,15 -> true;default -> currentCut==212;}));
      if(FieldPartyModel.isHaschel(target.spec)&&diagSeen.add(actor.animIndex_132+":"+actor.movementTicks_144+":"+entry.drawsClasp+":"+entry.drawsTurn+":"+useLoco+":"+entry.mesh.hasClasped()))org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).info("FieldParty haschel anim {} moving {} clasp {} turn {} loco {} hasClasped {} lloyd {}",actor.animIndex_132,actor.movementTicks_144,entry.drawsClasp,entry.drawsTurn,useLoco,entry.mesh.hasClasped(),lloyd);
      final boolean studioIdle=entry.mesh.hasStudioIdle()&&actor.animIndex_132==0&&actor.movementTicks_144==0&&actor.rotationFrames_188==0
        &&!useLoco&&!forced&&!entry.drawsTurn&&!entry.drawsClasp;
      final boolean horizontalSpear=entry.mesh.setHorizontalSpearActive(actor.model_00,entry.prop!=null&&actor.disableAnimation_12a&&actor.movementTicks_144==0&&!useLoco&&!forced&&!entry.drawsTurn&&!entry.drawsClasp);
      final boolean repairCape=FieldPartyModel.isUnarmedAlbert(target.spec)
        &&Boolean.parseBoolean(System.getProperty("fieldparty.albertCapeCorrection","true"))
        &&!useLoco&&!forced&&!entry.drawsTurn&&!entry.drawsClasp&&!studioIdle
        &&entry.mesh.matchesAlbertCapeCue(actor.model_00);
      String mode=(TRACE||PERF_LOG)?(useLoco?"loco-"+loco:entry.drawsTurn?"turn":entry.drawsClasp?(ownerPosture?"owner-posture":"clasp"):studioIdle?"studio-idle":horizontalSpear?"studio-spear-hold":repairCape?"cape-corrected":"native"):null;
      if(TRACE&&Entry.modeLogs<800&&!mode.equals(entry.lastMode)){entry.lastMode=mode;Entry.modeLogs++;org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).info("FieldPartyMode {} script {} mode {} anim {} movementTicks {} dist {}",target.spec.name(),index,mode,actor.animIndex_132,actor.movementTicks_144,String.format("%.2f",dist));}
      long perfNow=PERF_LOG?System.nanoTime():0L;
      entry.mesh.setAnimationContext(currentCut,smap.currentSubmapScene(),owner.sobjIndex_12e,owner.animIndex_132);
      if(useLoco)entry.mesh.updateLoco(loco,fixtureLoco!=null?fixtureProgress:entry.locoCycles);
      else if(forced)entry.mesh.updateTurn(fixtureClip,fixtureProgress);
      else if(entry.drawsTurn)entry.mesh.updateTurn(entry.turnClip,(entry.turnFrames-actor.rotationFrames_188)/(float)entry.turnFrames);
      else if(lloydGuard)entry.mesh.updateGuard(owner.model_00,4/vsyncMode_8007a3b8);
      else if(entry.drawsClasp&&ownerPosture)entry.mesh.updateCut11OwnerPosture(owner.model_00);
      else if(entry.drawsClasp)entry.mesh.updateIdle((System.nanoTime()-entry.idleStart)/1e9);
      else if(studioIdle)entry.mesh.updateStudioIdle(owner.model_00);
      else entry.mesh.update(owner.model_00,repairCape);
      if(PERF_LOG){long perfEnd=System.nanoTime();if(entry.perfStartNs==0L)entry.perfStartNs=perfNow;double tMs=(perfNow-entry.perfStartNs)/1e6,dtMs=entry.perfLastNs==0L?0.0:(perfNow-entry.perfLastNs)/1e6,skinMs=(perfEnd-perfNow)/1e6;entry.perfLastNs=perfNow;entry.perfFrames++;if(entry.perfFrames<=1200)org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).info("FieldPartyPerf {} script={} frame={} tMs={} dtMs={} skinMs={} mode={} anim={} moving={} rot={} cycles={}",target.spec.name(),index,entry.perfFrames,String.format("%.2f",tMs),String.format("%.2f",dtMs),String.format("%.2f",skinMs),mode,actor.animIndex_132,actor.movementTicks_144,actor.rotationFrames_188,String.format("%.3f",entry.locoCycles));}
      entry.mask=owner.model_00.partInvisible_f4;owner.model_00.partInvisible_f4=-1L&~(KEEP_NATIVE_PARTS|(target.spec.name().startsWith("rose121w")&&entry.prop==null?(1L<<17)&~entry.mask:target.spec.name().equals("shana30w")&&entry.prop==null?((1L<<2)|(1L<<3))&~entry.mask:target.spec.name().equals("miranda423w")&&entry.prop==null?((1L<<2)|(1L<<3)|(1L<<4))&~entry.mask:(target.spec==FieldPartyModel.LAVITZ112||target.spec.name().equals("albert689")||target.spec.name().equals("albert869"))&&entry.prop==null?(1L<<3)&~entry.mask:target.spec.name().equals("meru190")&&entry.prop==null?(1L<<27)&~entry.mask:target.spec.name().equals("meru197")?((1L<<27)|(1L<<28))&~entry.mask:0L));entry.replacing=true;}
    catch(Exception e){failed.add(target);failures++;remove(index);org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).error("Party pose failed; native fallback",e);}
  }
  /** REVIEW AID (-Dfieldparty.trace=true): logs every change of an object's model fingerprint, visibility, animation slot or HD match, so a character that flips between HD and native can be explained from the log. */
  private static final boolean TRACE=Boolean.getBoolean("fieldparty.trace");
  private static final String PARITY_TRACE = System.getProperty("fieldparty.parityTrace", "");

  private void traceParity(final Entry entry, final boolean propQueued) {
    final var owner = entry.owner;
    final var model = owner.model_00;
    final var rig = entry.mesh.rig();
    if(rig == null) return;
    final var root = new MV();
    GsGetLw(model.coord2_14, root);
    final var joints = new LinkedHashMap<String, float[]>();
    final var identity = new MV();
    final var joint = new MV();
    for(final int index : rig.jointOrder()) {
      rig.jointWorld(index, identity, joint);
      joints.put(rig.jointName(index), traceMatrix(joint));
    }
    final var row = new LinkedHashMap<String, Object>();
    row.put("cut", smap.submap instanceof RetailSubmap retail ? retail.cut : -1);
    row.put("scene", smap.currentSubmapScene());
    row.put("actor", owner.sobjIndex_12e);
    row.put("animation", owner.animIndex_132);
    row.put("key", FieldAnimationCorrection.keyPosForModel(model));
    row.put("counter", model.currentKeyframe_94);
    row.put("subframe", model.subFrameIndex);
    row.put("remaining", model.remainingFrames_9e);
    row.put("moving", owner.movementTicks_144);
    row.put("mask", entry.mask);
    row.put("entity", traceMatrix(root));
    row.put("scale", rig.scale());
    final var origin = rig.studioSceneOrigin();
    row.put("origin", new float[]{origin.x, origin.y, origin.z});
    row.put("joints", joints);
    row.put("corrected", entry.mesh.activeAnimCorrection() != null);
    row.put("ownerPosture", entry.drawsClasp && entry.mesh.hasCut11OwnerPosture());
    row.put("weaponVisible", propQueued);
    if(propQueued) {
      row.put("weapon", traceMatrix(entry.prop.queuedTransform()));
    }
    org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).info("FieldParity {}",
      new com.google.gson.Gson().toJson(row));
  }

  private static float[] traceMatrix(final MV matrix) {
    return new float[]{matrix.m00(), matrix.m10(), matrix.m20(), matrix.transfer.x,
      matrix.m01(), matrix.m11(), matrix.m21(), matrix.transfer.y,
      matrix.m02(), matrix.m12(), matrix.m22(), matrix.transfer.z};
  }
  private static final boolean PERF_LOG=Boolean.getBoolean("fieldparty.perfLog");
  private static final int LOCO_GAP_FRAMES=Integer.getInteger("fieldparty.locoGapFrames",30);
  /** -Dfieldparty.<spec>ClaspSlots=4,7: extra native animation slots (besides 0) that play the authored idle when the actor is stationary (e.g. Kongol's folded-arms pose is slot 4 in cut 327). */
  private static boolean claspSlot(String spec,int slot){var v=System.getProperty("fieldparty."+spec+"ClaspSlots");if(v==null)return false;for(var s:v.split(","))if(s.trim().equals(Integer.toString(slot)))return true;return false;}
  static boolean haschelIdleSlot(int cut,boolean cut11Clasp,int slot,boolean rotating){
    // Slot 1 can remain selected after the last yaw tick. Translation is excluded by the caller.
    if(cut11Clasp&&(slot==0||slot==1))return true;
    if(rotating)return false;
    // Cut 11 uses its clasped wait bank. Cut 212 holds its folded pose in slot 4.
    return slot==0||cut11Clasp&&slot>=4&&slot<=8||cut==212&&slot==4;
  }

  private static boolean haschelOwnerPostureCue(int slot,Model124 model){
    // Slot 10 moves the head and spine while the local arms stay in their resting pose.
    if(slot==0||slot==1||slot==10)return true;
    // These two gestures end on the same resting arm pose as slot 0.
    final int lastRestKey=switch(slot){case 3->29;case 11->10;default->-1;};
    return lastRestKey>=0&&model.keyframes_90!=null&&model.keyframes_90.length==lastRestKey+1&&
      FieldAnimationCorrection.keyPosForModel(model)>=lastRestKey;
  }
  private final Map<TmdObjTable1c,String> traceFp=new IdentityHashMap<>();
  private final Map<Integer,String> traceLast=new HashMap<>();
  private int traceCount;
  private void trace(int index,SubmapObject210 owner,legend.game.scripting.ScriptState<?> state,Target target,Entry entry){
    var parts=owner.model_00.modelParts_00;String fp="?";
    if(parts.length>0){var first=parts[0].tmd_08;fp=traceFp.computeIfAbsent(first,k->{try{var tables=new TmdObjTable1c[parts.length];for(int i=0;i<tables.length;i++)tables[i]=parts[i].tmd_08;return DartFieldMod.fingerprint(tables).substring(0,8);}catch(Exception e){return "?";}});}
    String key=fp+"|"+owner.model_00.modelParts_00.length+"|"+owner.hidden_128+"|"+state.hasAnyFlag(FLAG_RENDERER_NOT_SET|FLAG_CHILD_SCRIPT)+"|"+owner.model_00.partInvisible_f4+"|"+owner.animIndex_132+"|"+(owner.movementTicks_144>0)+"|"+(target==null?"-":target.spec.name())+"|"+(entry!=null);
    if(key.equals(traceLast.put(index,key)))return;
    traceCount++;
    org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).info("FieldPartyTrace script {} sobj {} fp {} parts {} hidden {} flags {} mask {} anim {} moving {} target {} entry {}",index,owner.sobjIndex_12e,fp,owner.model_00.modelParts_00.length,owner.hidden_128,state.hasAnyFlag(FLAG_RENDERER_NOT_SET|FLAG_CHILD_SCRIPT),owner.model_00.partInvisible_f4,owner.animIndex_132,owner.movementTicks_144>0,target==null?"-":target.spec.name(),entry!=null);
  }
  /** Native animation slot -> authored locomotion clip while the actor is translating (1 = walk, 2 = run; confirm per character from animHist). */
  static String locoClipFor(int animIndex){return animIndex==1?"walk":animIndex==2?"run":null;}
  /** Picks the step-turn clip nearest the native rotation, or null when the turn is too small or instantaneous to step. */
  static String turnClipFor(float totalDegrees,int frames){
    float angle=Math.abs(totalDegrees);if(frames<4||angle<20)return null;
    int nearest=angle<45?30:angle<75?60:angle<112?90:angle<157?135:180;
    // Native rotationAmount.y > 0 turns the model to the character's right (left is +X).
    return (totalDegrees>0?"turnR":"turnL")+nearest;
  }
  private void finishTurn(Entry entry,int character){
    if(entry.turnClip==null)return;
    GsGetLw(entry.owner.model_00.coord2_14,entry.turnRoot);float lateral=entry.turnRoot.transform(new Vector3f(0,0,-1)).dot(entry.turnLeft);
    if(Integer.parseInt(entry.turnClip.substring(5))<150&&Math.abs(lateral)>0.1f){if(lateral*entry.turnSign<0)turnSignOk[character]++;else turnSignBad[character]++;}
    entry.turnClip=null;
  }
  private void remove(int index){var entry=entries.remove(index);if(entry!=null){if(entry.replacing)entry.owner.model_00.partInvisible_f4=entry.mask;DartFieldMod.invalidateNativeCoordinates(entry.owner.model_00);if(entry.prop!=null)entry.prop.delete();entry.mesh.delete();deleted[entry.target.character]++;}}
  private void clear(){
    boolean any=!entries.isEmpty();
    for(int index:entries.keySet().toArray(Integer[]::new))remove(index);
    if(any)org.apache.logging.log4j.LogManager.getLogger(FieldPartyMod.class).info("FieldParty summary [shana,lavitz,haschel,kongol,miranda]: created={} deleted={} draws={} turnsPlayed={} turnDraws={} claspedDraws={} skipped={} signOk={} signBad={} rotStationary={} failures={}",java.util.Arrays.toString(created),java.util.Arrays.toString(deleted),java.util.Arrays.toString(draws),java.util.Arrays.toString(turnsPlayed),java.util.Arrays.toString(turnDraws),java.util.Arrays.toString(claspedDraws),java.util.Arrays.toString(turnsSkipped),java.util.Arrays.toString(turnSignOk),java.util.Arrays.toString(turnSignBad),java.util.Arrays.toString(rotStationary),failures);
  }
}
