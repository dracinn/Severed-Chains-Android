package legend.game.submap.albertfield;

import legend.game.unpacker.DevelopmentAssetSource;
import legend.game.release.ReleaseRuntime;

import legend.game.modding.events.RenderEvent;
import legend.game.modding.events.engine.EngineStateChangeEvent;
import legend.game.modding.events.submap.SubmapLoadEvent;
import legend.game.scripting.ScriptLifecycleEvent;
import legend.game.submap.RetailSubmap;
import legend.game.submap.SMap;
import legend.game.submap.SubmapObject210;
import legend.game.submap.feyrbrand.FeyrbrandFieldMod;
import legend.game.submap.feyrbrand.FeyrbrandFieldModel;
import legend.game.tmd.TmdObjTable1c;
import legend.game.types.CContainer;
import legend.game.unpacker.FileData;
import org.apache.logging.log4j.LogManager;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;

import legend.core.gte.MV;
import org.joml.Vector3f;

import java.nio.file.Files;
import java.nio.file.Path;

import static legend.core.GameEngine.EVENTS;
import static legend.core.GameEngine.SCRIPTS;
import static legend.game.EngineStates.currentEngineState_8004dd04;
import static legend.game.Graphics.GsGetLw;
import static legend.game.Graphics.vsyncMode_8007a3b8;
import static legend.game.scripting.ScriptState.FLAG_CHILD_SCRIPT;
import static legend.game.scripting.ScriptState.FLAG_RENDERER_NOT_SET;

/**
 * Opt-in HD Albert (authored clips plus attached Tripo sceptre) for the cut 93 throne room.
 * Enabled only with -DalbertField.assets (prepared payload) and -DalbertField.source (hash-checked master).
 * The native actor keeps position, heading, hiding, shadow and scripts; native parts are masked while HD draws.
 */
@Mod(id = "albert_field_hd", version = "^3.0.0")
public final class AlbertFieldMod {
  public static final int CUT = 93;
  private static final int FIELD_CUT = 11;
  private static final String FIELD_NATIVE_SHA = "8be1a684cddf27126917b7dddbd5c31e0beef2c4b00a5db8d98559d4b3009762";
  /** Albert's native model: DRGN21 bank 284 file 99 (model 3, 23 parts incl. the native sceptre as part 18). */
  private static final String NATIVE_SHA = System.getProperty("albertField.nativeSha",
    "0fc981d7da33af7e4953ca88ef937cc6c4e3c0dacf0e8303925140221dfe9317");
  /** Albert field LODs that share the one HD payload (it is drawn at the actor root at a fixed height, independent of the native part layout): the cut 11 model (8be1a684) and the queue LODs 7d46f6ab, e3f8c3eb, 5a1378c5. */
  private static final java.util.Set<String> FIELD_NATIVE_SHAS = java.util.Set.of(FIELD_NATIVE_SHA,
    "7d46f6abd4cf909b2f68af303929c176606309283ecba9245b5c209af232357e",
    "e3f8c3eb0fe485b94bff2e7c06f628a1202fbcd51aa34610a631d4bd8014a3c5",
    "5a1378c5864ac2ab3d730af4f480d0a428452effaf855285e293a8cedadb03c5",
    "f2b558ffbbe2e355b19b3aebe6405257ace5a84950d1ef97b809ba0b979fceda",
    "4054a9d656246297a0c18b18bec73f467828b4c19d908fd1ba64b438e0740a7e");
  /** Armed Albert (spear in hand): the spear is native part 3 (a pole about 110 units long with a leaf-shaped head). Without the HD spear payload (armedAssets) that one native part keeps drawing next to the HD body while the native mask does not hide it. */
  private static final java.util.Map<String, Integer> WEAPON_PART = java.util.Map.of("f2b558ffbbe2e355b19b3aebe6405257ace5a84950d1ef97b809ba0b979fceda", 3, "4054a9d656246297a0c18b18bec73f467828b4c19d908fd1ba64b438e0740a7e", 3);
  private int weaponPart = -1;
  /** -DalbertField.nativeDriven=f2b558ff,4054a9d6,e3f8c3eb,5a1378c5: native model sha prefixes that the party mod draws natively driven; this authored path leaves them alone. */
  private static final java.util.Set<Integer> PROTECTED_CUTS = java.util.Set.of(11, 93, 212, 232, 327); // same list as FieldPartyMod: approved authored Albert cuts
  private static final java.util.Set<String> NATIVE_DRIVEN = java.util.Set.of(System.getProperty("albertField.nativeDriven", "").split(","));
  /** -DalbertField.armedAssets=<payload>: the field payload with his HD spear in the sceptre slot (tools/albertfield/prepare_albert_spear.py); used for the armed native models instead of keeping the native spear part. */
  private static final String ARMED_ASSETS = System.getProperty("albertField.armedAssets");
  /** Opt-in (-DalbertField.ignoreMask=true): a partial scripted hide mask keeps the HD body (the HD mesh draws every part). */
  private static final boolean IGNORE_MASK = Boolean.getBoolean("albertField.ignoreMask");
  private static final java.util.Map<String, String> LOD_IDENTITY = new java.util.concurrent.ConcurrentHashMap<>();
  private static final String SOURCE_SHA = "59422ba24704459ad0b6e84311a076320d276440e95b25fa6afde545b19c3b8e";
  private static AlbertFieldMod active;
  public static volatile boolean enabled = Boolean.parseBoolean(System.getProperty("albertField.enabled", "true"));
  public static volatile long created, deleted, fallbacks, maskedFallbacks, unsupportedSlots, failures, sceptreDraws;
  /** Turns played, and how the real world rotation compared with the assumed direction (positive amount = turn right). */
  public static volatile long turnsPlayed, turnSignOk, turnSignBad, turnsSkipped;
  /** HD submissions per clip, indexed like {@link AlbertFieldModel#CLIPS}. */
  public static final long[] draws = new long[AlbertFieldModel.CLIPS.size()];
  public static volatile String authoredClip;
  public static volatile int authoredFrame = -1, authoredSlot = -1;
  /** Native slots that reached the renderer without an HD clip (should stay empty). */
  public static final java.util.Set<Integer> unsupported = java.util.concurrent.ConcurrentHashMap.newKeySet();

  private SMap map;
  private boolean fieldAppearance;
  private TmdObjTable1c[] tables;
  /** Every Albert native model of the scene (unarmed and armed forms are separate objects) with the native spear part it carries (-1: none). */
  private java.util.IdentityHashMap<TmdObjTable1c[], Integer> known = new java.util.IdentityHashMap<>();
  /** The armed form is a second native actor drawn at the same time as the unarmed one, so it gets its own handler (own mesh, clip and turn state); null for the twin itself. */
  private final java.util.IdentityHashMap<SubmapObject210, AlbertFieldMod> children = new java.util.IdentityHashMap<>();
  private boolean hasArmed;
  private final boolean isTwin;
  private SubmapObject210 owner;
  private int ownerScript = -1;
  private AlbertFieldModel mesh;
  private boolean replacing, wasHd, failed, ready;
  private long nativeMask;
  private String lastClip;
  private String turnClip;
  private int turnFramesTotal;
  private float turnAmountSign;
  private final MV turnRoot = new MV();
  private final Vector3f turnFront = new Vector3f(), turnLeft = new Vector3f();

  /** Resolves the payload directory for throne (Cut 93, !fieldAppearance), ordinary field (Cuts 11/212/232/327), or armed spear. */
  public static Path resolveAssetsPath(boolean fieldAppearance, boolean armedSpear) {
    String armed = System.getProperty("albertField.armedAssets");
    if(armedSpear && armed != null && !armed.isBlank()) return Path.of(armed);
    if(!fieldAppearance) {
      String throne = System.getProperty("albertField.throneAssets");
      if(throne != null && !throne.isBlank()) return Path.of(throne);
    }
    String base = System.getProperty("albertField.assets");
    return base == null || base.isBlank() ? null : Path.of(base);
  }

  /** True when AlbertFieldMod has any asset path configured (does not prove attachment). */
  public static boolean isConfigured() {
    String a = System.getProperty("albertField.assets");
    String t = System.getProperty("albertField.throneAssets");
    return (a != null && !a.isBlank()) || (t != null && !t.isBlank());
  }

  /** True only when AlbertFieldMod passed native identity, source hash, and payload manifest verification and is enabled. */
  public static boolean isReady() {
    var a = active;
    return a != null && a.map != null && a.ready && !a.failed && enabled;
  }

  /** True only when AlbertFieldMod has a live mesh attached. */
  public static boolean isAttached() {
    var a = active;
    return a != null && a.owner != null && a.mesh != null && !a.failed && enabled;
  }

  /** Validates source hash and resolved payload manifest without requiring GL context. */
  public static boolean verifyConfiguredPayload(boolean fieldAppearance, boolean armedSpear) {
    try {
      String src = System.getProperty("albertField.source");
      Path assets = resolveAssetsPath(fieldAppearance, armedSpear);
      if(assets == null || (!ReleaseRuntime.enabled() && (src == null || src.isBlank()))) return false;
      if(!sourceMatches(assets, src)) return false;
      AlbertFieldModel.verify(assets);
      return true;
    } catch(Exception e) {
      return false;
    }
  }

  private static boolean sourceMatches(Path assets, String source) throws Exception {
    return ReleaseRuntime.enabled() ? ReleaseRuntime.matchesLineage(assets, SOURCE_SHA)
      : SOURCE_SHA.equals(FeyrbrandFieldModel.hash(Path.of(source)));
  }

  private AlbertFieldMod(AlbertFieldMod parent) {
    isTwin = true;
    known = parent.known;
    map = parent.map;
    fieldAppearance = true;
    ready = parent.ready;
  }

  public AlbertFieldMod() {
    isTwin = false;
    if(active != null) active.leave();
    active = this;
    if(isConfigured()) EVENTS.register(this);
  }

  /** Native slot to clip. Slot 1 is the native step cycle: walk while travelling, turn-step while rotating, idle otherwise. */
  static String clipFor(SubmapObject210 actor) {
    return switch(actor.animIndex_132) {
      case 0 -> "slot0";
      case 1 -> actor.movementTicks_144 > 0 ? "slot1_walk" : "slot0";
      case 5 -> "slot5";
      case 6 -> "slot6";
      case 7 -> "slot7";
      case 8 -> "slot8";
      case 10 -> "slot10";
      default -> null;
    };
  }

  public static java.util.List<String> clipNames() { return AlbertFieldModel.CLIPS; }

  /** Picks the step-turn clip nearest the native rotation, or null when the turn is too small or instantaneous to step. */
  static String turnClipFor(float totalDegrees, int frames) {
    float angle = Math.abs(totalDegrees);
    if(frames < 4 || angle < 20) return null;
    int nearest = angle < 45 ? 30 : angle < 75 ? 60 : angle < 112 ? 90 : angle < 157 ? 135 : 180;
    // Native rotationAmount.y > 0 turns the model toward its -X side, which is the character's right (left is +X).
    return (totalDegrees > 0 ? "turnR" : "turnL") + nearest;
  }

  private void finishTurn(SubmapObject210 actor) {
    if(turnClip == null) return;
    // Self-check of the direction assumption from the real world matrix: a right turn moves the front toward -left.
    GsGetLw(actor.model_00.coord2_14, turnRoot);
    var front = turnRoot.transform(new Vector3f(0, 0, -1));
    float lateral = front.dot(turnLeft);
    int degrees = Integer.parseInt(turnClip.substring(5));
    if(degrees < 150 && Math.abs(lateral) > 0.1f) {
      if(lateral * turnAmountSign < 0) turnSignOk++; else turnSignBad++;
    }
    turnClip = null;
  }

  /** -DalbertField.fieldCuts=cut=SECT/DRGN22.BIN/641/99;cut=...: more cuts where Albert has the cut 11 field model (hash 8be1a684...), same appearance and payload. */
  private static String extraFieldPath(int cut) {
    var v = System.getProperty("albertField.fieldCuts");
    if(v != null) for(var s : v.split(";")) { var p = s.trim().split("="); if(p.length == 2 && p[0].equals(Integer.toString(cut))) return p[1]; }
    return null;
  }

  /** -DalbertField.lodFiles=SECT/DRGN21.BIN/38/132;SECT/DRGN21.BIN/536/99;...: native Albert LOD files (hash must be one of FIELD_NATIVE_SHAS); in every scene an object with the same geometry fingerprint gets the field HD Albert. */
  private static String[] lodFiles() {
    var v = System.getProperty("albertField.lodFiles");
    return v == null || v.isBlank() ? new String[0] : v.split(";");
  }

  @EventListener
  public void loaded(SubmapLoadEvent event) {
    leave();
    if(!(event.getSubmap() instanceof RetailSubmap retail)) return;
    var extraPath = extraFieldPath(retail.cut);
    fieldAppearance = retail.cut == FIELD_CUT && Boolean.getBoolean("albertField.cut11") || extraPath != null;
    var lods = lodFiles();
    var driven = PROTECTED_CUTS.contains(retail.cut) ? java.util.Set.<String>of() : NATIVE_DRIVEN; // approved authored cuts always keep the authored path
    if(retail.cut != CUT && !fieldAppearance && lods.length == 0) return;
    try {
      if(retail.cut != CUT && !fieldAppearance) { // generic LOD gate: quiet when this scene has no Albert LOD
        var drivenIdentities = new java.util.HashSet<String>(); // geometry of the models the party mod owns: a twin LOD with the same geometry must not be claimed here either
        for(var rel : lods) {
          var file = DevelopmentAssetSource.fieldPath(rel.trim());
          if(!Files.exists(file) || !driven.contains(FeyrbrandFieldModel.hash(file).substring(0, 8))) continue;
          var id = LOD_IDENTITY.computeIfAbsent(file.toString(), k -> {
            try { return FeyrbrandFieldMod.fingerprint(new CContainer("Verified Albert LOD", new FileData(Files.readAllBytes(file))).tmdPtr_00.tmd.objTable); }
            catch(Exception e) { return ""; }
          });
          if(!id.isEmpty()) drivenIdentities.add(id);
        }
        for(var rel : lods) {
          var file = DevelopmentAssetSource.fieldPath(rel.trim());
          if(!Files.exists(file)) continue;
          var fileHash = FeyrbrandFieldModel.hash(file);
          if(driven.contains(fileHash.substring(0, 8))) continue; // FieldPartyMod (albert specs) owns these native models: never draw the same actor twice
          if(!FIELD_NATIVE_SHAS.contains(fileHash)) { LogManager.getLogger(AlbertFieldMod.class).warn("Albert LOD file {} is not a known Albert model; ignored", rel); continue; }
          var identity = LOD_IDENTITY.computeIfAbsent(file.toString(), k -> {
            try { return FeyrbrandFieldMod.fingerprint(new CContainer("Verified Albert LOD", new FileData(Files.readAllBytes(file))).tmdPtr_00.tmd.objTable); }
            catch(Exception e) { return ""; }
          });
          if(identity.isEmpty() || drivenIdentities.contains(identity)) continue;
          for(var object : event.submapObjects) {
            if(object.model != null && identity.equals(FeyrbrandFieldMod.fingerprint(object.model.tmdPtr_00.tmd.objTable))) {
              if(tables == null) tables = object.model.tmdPtr_00.tmd.objTable;
              known.put(object.model.tmdPtr_00.tmd.objTable, WEAPON_PART.getOrDefault(fileHash, -1));
              LogManager.getLogger(AlbertFieldMod.class).info("AlbertField LOD match {} fingerprint of file {}", fileHash.substring(0, 8), rel.trim());
            }
          }
        }
        if(tables == null) return;
        fieldAppearance = true;
        hasArmed = known.values().stream().anyMatch(w -> w >= 0);
        boolean allArmed = known.values().stream().allMatch(w -> w >= 0);
        if(!verifyConfiguredPayload(true, allArmed && ARMED_ASSETS != null)) {
          tables = null;
          known.clear();
          throw new IllegalStateException("Albert field assets/source unavailable or mismatch");
        }
        ready = true;
        map = event.getEngineState();
        return;
      }
      var path = DevelopmentAssetSource.fieldPath(extraPath != null ? extraPath : fieldAppearance ? "SECT/DRGN21.BIN/38/132" : "SECT/DRGN21.BIN/284/99");
      if(!(fieldAppearance ? FIELD_NATIVE_SHA : NATIVE_SHA).equals(FeyrbrandFieldModel.hash(path))) throw new IllegalStateException("Albert native hash mismatch");
      var canonical = new CContainer("Verified Albert", new FileData(Files.readAllBytes(path)));
      var identity = FeyrbrandFieldMod.fingerprint(canonical.tmdPtr_00.tmd.objTable);
      for(var object : event.submapObjects) {
        if(object.model != null && identity.equals(FeyrbrandFieldMod.fingerprint(object.model.tmdPtr_00.tmd.objTable))) {
          tables = object.model.tmdPtr_00.tmd.objTable;
          break;
        }
      }
      if(tables == null) throw new IllegalStateException("Albert field identity mismatch");
      if(!verifyConfiguredPayload(fieldAppearance, false)) {
        tables = null;
        throw new IllegalStateException("Albert assets/source unavailable or mismatch");
      }
      known.put(tables, -1);
      ready = true;
      map = event.getEngineState();
    } catch(Exception error) {
      ready = false;
      LogManager.getLogger(AlbertFieldMod.class).warn("Albert candidate unavailable; native fallback: {}", error.toString());
    }
  }

  @EventListener
  public void rendering(RenderEvent event) {
    if(map != null && (map != currentEngineState_8004dd04 || switch(map.smapLoadingStage_800cb430) {
      case TRANSITION_TO_ENGINE_STATE_18, TRANSITION_TO_COMBAT_19, TRANSITION_TO_TITLE_20, TRANSITION_TO_FMV_21 -> true;
      default -> false;
    })) leave();
  }

  @EventListener
  public void stateChanged(EngineStateChangeEvent event) {
    if(map != null && event.engineState != map) leave();
  }

  @EventListener
  public void lifecycle(ScriptLifecycleEvent event) {
    if(map == null) return;
    var state = SCRIPTS.getState(event.scriptIndex);
    if(state == null || !(state.innerStruct_00 instanceof SubmapObject210 actor)) return;
    var model = actor.model_00;
    if(model == null || model.modelParts_00 == null) return;
    // An imported field body draws this model this frame; the built-in HD model takes over again if it cannot.
    if(event.getLifecycle() == ScriptLifecycleEvent.Lifecycle.PRE_RENDER_CALLBACK && legend.game.submap.dartfield.ImportedPartyFieldDraw.handles(model)) {
      if(actor == owner) release();
      return;
    }
    int modelWeapon = -2;
    for(var entry : known.entrySet()) if(FeyrbrandFieldMod.sameTables(model, entry.getKey())) { modelWeapon = entry.getValue(); break; }
    if(modelWeapon == -2) return;
    if(!isTwin && modelWeapon >= 0 && hasArmed) { // every armed actor (the armed form can be on screen twice) gets its own handler so the meshes never trade owners
      var child = children.computeIfAbsent(actor, a -> new AlbertFieldMod(this));
      child.lifecycle(event);
      if(event.getLifecycle() == ScriptLifecycleEvent.Lifecycle.PRE_DEALLOCATE) children.remove(actor);
      return;
    }
    if(isTwin && modelWeapon < 0) return;
    if(event.getLifecycle() == ScriptLifecycleEvent.Lifecycle.PRE_DEALLOCATE) {
      if(actor == owner) release();
      return;
    }
    if(event.getLifecycle() == ScriptLifecycleEvent.Lifecycle.POST_RENDER_CALLBACK) {
      if(actor == owner && replacing) {
        model.partInvisible_f4 = nativeMask;
        replacing = false;
        mesh.queue(model);
        if(legend.game.npc.UserNpcReplacement.hasActiveRules()) legend.game.npc.UserNpcReplacement.submitHd(model);
        if(legend.game.devbridge.NativeActorDiscovery.enabled()) legend.game.devbridge.NativeActorDiscovery.submitHd(model);
        wasHd = true;
        authoredFrame = mesh.frame();
        int index = AlbertFieldModel.CLIPS.indexOf(lastClip);
        draws[index]++;
        if(!fieldAppearance) sceptreDraws++;
      }
      return;
    }
    if(event.getLifecycle() != ScriptLifecycleEvent.Lifecycle.PRE_RENDER_CALLBACK) return;
    if(owner != null && owner != actor && (actor.hidden_128 || maskBlocks(model) || state.hasAnyFlag(FLAG_RENDERER_NOT_SET | FLAG_CHILD_SCRIPT))) return; // a hidden twin (the other form) must not steal the mesh
    if(owner != null && owner != actor) {
      LogManager.getLogger(AlbertFieldMod.class).info("AlbertField handoff twin={} script {} takes over from script {} (hidden={} mask={} anim={} ownerHidden={})", isTwin, event.scriptIndex, ownerScript, actor.hidden_128, Long.toHexString(model.partInvisible_f4), actor.animIndex_132, owner.hidden_128);
      release();
    }
    if(owner == null) weaponPart = modelWeapon;
    // The field scene has a standing actor and a different native slot table.
    String baseClip = fieldAppearance ? (actor.movementTicks_144 > 0 ? "slot1_walk" : "slot0") : clipFor(actor);
    String clip;
    boolean stepTurn = actor.rotationFrames_188 > 0 && actor.movementTicks_144 == 0 && (fieldAppearance || actor.animIndex_132 == 0 || actor.animIndex_132 == 1);
    if(stepTurn) {
      if(turnClip == null) {
        float total = (float)Math.toDegrees(actor.rotationAmount_17c.y * actor.rotationFrames_188);
        turnClip = turnClipFor(total, actor.rotationFrames_188);
        if(turnClip == null) turnsSkipped++;
        else {
          turnFramesTotal = actor.rotationFrames_188;
          turnAmountSign = Math.signum(actor.rotationAmount_17c.y);
          GsGetLw(model.coord2_14, turnRoot);
          turnLeft.set(turnRoot.transform(new Vector3f(1, 0, 0)));
          turnsPlayed++;
        }
      }
      clip = turnClip != null ? turnClip : baseClip;
    } else {
      finishTurn(actor);
      clip = baseClip;
    }
    if(clip == null && enabled && !actor.hidden_128 && !maskBlocks(model)) {
      unsupportedSlots++;
      unsupported.add(actor.animIndex_132);
    }
    if(failed || !enabled || actor.hidden_128 || maskBlocks(model) ||
      state.hasAnyFlag(FLAG_RENDERER_NOT_SET | FLAG_CHILD_SCRIPT) || clip == null) {
      if(enabled && !actor.hidden_128 && maskBlocks(model)) maskedFallbacks++;
      if(wasHd) FeyrbrandFieldMod.invalidateNativeCoordinates(model);
      wasHd = false;
      lastClip = null;
      authoredClip = null;
      authoredSlot = -1;
      fallbacks++;
      return;
    }
    try {
      if(mesh == null) {
        boolean armedSpear = weaponPart >= 0 && ARMED_ASSETS != null;
        Path resolved = resolveAssetsPath(fieldAppearance, armedSpear);
        if(resolved == null) throw new IllegalStateException("Albert assets path missing");
        if(!sourceMatches(resolved, System.getProperty("albertField.source"))) throw new IllegalStateException("Albert source hash mismatch");
        mesh = new AlbertFieldModel(resolved, !fieldAppearance || armedSpear);
        owner = actor;
        ownerScript = event.scriptIndex;
        LogManager.getLogger(AlbertFieldMod.class).info("AlbertField created script {} parts={} weaponPart={} twin={} assets={}", event.scriptIndex, model.modelParts_00.length, weaponPart, isTwin, resolved.getFileName());
        created++;
      }
      if(fieldAppearance && weaponPart < 0 && actor.animIndex_132 == 2 && actor.movementTicks_144 > 0 && mesh.hasRun()) {
        clip = AlbertFieldModel.RUN_CLIP;
      }
      if(stepTurn && clip.equals(turnClip)) {
        mesh.updateAt(clip, (turnFramesTotal - actor.rotationFrames_188) / (float)turnFramesTotal);
      } else {
        mesh.update(clip, SCRIPTS.isPaused() ? 0 : vsyncMode_8007a3b8, false);
      }
      lastClip = clip;
      authoredClip = clip;
      authoredSlot = actor.animIndex_132;
      nativeMask = model.partInvisible_f4;
      model.partInvisible_f4 = weaponPart >= 0 && ARMED_ASSETS == null && (nativeMask & (1L << weaponPart)) == 0 ? ~(1L << weaponPart) : -1L; // armed Albert without the HD spear: the native spear part stays drawn
      replacing = true;
    } catch(Exception error) {
      failed = true;
      failures++;
      release();
      LogManager.getLogger(AlbertFieldMod.class).warn("Albert playback failed; retaining native model: {}", error.toString());
    }
  }

  /** True when the native model has a scripted hide mask that must keep the native model; with ignoreMask only a fully hidden model does. */
  private static boolean maskBlocks(legend.game.types.Model124 model) {
    long m = model.partInvisible_f4;
    if(m == 0) return false;
    if(!IGNORE_MASK || m == -1L) return true;
    long all = (1L << model.modelParts_00.length) - 1;
    return (m & all) == all;
  }

  private void release() {
    if(owner != null) {
      if(replacing) owner.model_00.partInvisible_f4 = nativeMask;
      if(wasHd) FeyrbrandFieldMod.invalidateNativeCoordinates(owner.model_00);
      mesh.delete();
      deleted++;
    }
    owner = null;
    mesh = null;
    replacing = false;
    wasHd = false;
    turnClip = null;
    lastClip = null;
    authoredClip = null;
    authoredSlot = -1;
    authoredFrame = -1;
  }

  private void leave() {
    for(var child : children.values()) child.leave();
    children.clear();
    release();
    if(map != null && !isTwin) {
      var summary = new StringBuilder("AlbertField summary: created=" + created + " deleted=" + deleted + " fallbacks=" + fallbacks +
        " masked=" + maskedFallbacks + " unsupportedSlots=" + unsupportedSlots + " unsupported=" + unsupported + " failures=" + failures +
        " sceptreDraws=" + sceptreDraws + " skinMs=" + (AlbertFieldModel.skinCalls == 0 ? 0 : AlbertFieldModel.skinNanos / 1e6 / AlbertFieldModel.skinCalls) + " skinCalls=" + AlbertFieldModel.skinCalls + " queueMs=" + (AlbertFieldModel.queueCalls == 0 ? 0 : AlbertFieldModel.queueNanos / 1e6 / AlbertFieldModel.queueCalls) + " queueCalls=" + AlbertFieldModel.queueCalls + " bodyVerts=" + AlbertFieldModel.bodyVerts + " spearVerts=" + AlbertFieldModel.spearVerts + " turns=" + turnsPlayed + " skippedTurns=" + turnsSkipped + " turnSignOk=" + turnSignOk + " turnSignBad=" + turnSignBad);
      for(int i = 0; i < draws.length; i++) summary.append(' ').append(AlbertFieldModel.CLIPS.get(i)).append('=').append(draws[i]);
      LogManager.getLogger(AlbertFieldMod.class).info(summary);
    }
    map = null;
    weaponPart = -1;
    if(!isTwin) known.clear();
    tables = null;
    failed = false;
    ready = false;
  }
}
