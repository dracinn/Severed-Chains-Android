package legend.game.submap.plos;

import legend.game.unpacker.DevelopmentAssetSource;

import legend.game.modding.events.submap.SubmapLoadEvent;
import legend.game.modding.events.RenderEvent;
import legend.game.modding.events.engine.EngineStateChangeEvent;
import legend.game.scripting.ScriptLifecycleEvent;
import legend.game.submap.RetailSubmap;
import legend.game.submap.SMap;
import legend.game.submap.SubmapObject210;
import legend.game.tmd.TmdObjTable1c;
import legend.game.types.CContainer;
import legend.game.types.Model124;
import legend.game.unpacker.FileData;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;

import static legend.core.GameEngine.*;
import static legend.game.EngineStates.currentEngineState_8004dd04;
import static legend.game.scripting.ScriptState.*;

/** Opt-in field integration through existing load/script lifecycle events. */
@Mod(id="plos_hd_probe",version="^3.0.0")
public final class PlosFieldMod {
  public static volatile boolean enabled=true;
  public static volatile long created,deleted,fullFrames,woundedFrames,visibilityFallbacks,identityRejections;
  public static volatile long lastSkinNanos,lastUploadNanos;
  private record Target(TmdObjTable1c[] tables,boolean wounded) { }
  private static final class Entry {
    final SubmapObject210 owner;final Target target;final PlosFieldModel mesh;
    long visibility;boolean replacing;
    Entry(SubmapObject210 owner,Target target,PlosFieldModel mesh){this.owner=owner;this.target=target;this.mesh=mesh;}
  }
  private final Map<Integer,Entry> entries=new HashMap<>();
  private final List<Target> targets=new ArrayList<>();
  private final Set<Target> failed=Collections.newSetFromMap(new IdentityHashMap<>());
  private SMap smap;
  private static PlosFieldMod active;
  public PlosFieldMod(){
    // Native return-to-title reboots mods without script deallocation events.
    // Dispose the previous manager before the event bus replaces its listeners.
    if(active!=null)active.clear();active=this;
    if(System.getProperty("plos.assetDir")!=null)EVENTS.register(this);
  }
  @EventListener public void rendering(RenderEvent event) {
    if(smap==null)return;
    boolean leaving=currentEngineState_8004dd04!=smap||switch(smap.smapLoadingStage_800cb430) {
      case TRANSITION_TO_ENGINE_STATE_18,TRANSITION_TO_COMBAT_19,TRANSITION_TO_TITLE_20,TRANSITION_TO_FMV_21 -> true;
      default -> false;
    };
    if(leaving){clear();targets.clear();smap=null;}
  }
  @EventListener public void stateChanged(EngineStateChangeEvent event) {
    if(smap!=null&&event.engineState!=smap){clear();targets.clear();smap=null;}
  }

  public static String fingerprint(TmdObjTable1c[] tables) throws Exception {
    return geometryFingerprint(tables);
  }

  public static String geometryFingerprint(TmdObjTable1c[] tables) throws java.security.NoSuchAlgorithmException {
    var digest=MessageDigest.getInstance("SHA-256");var b=ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN);
    java.util.function.IntConsumer integer=value->{b.clear();b.putInt(value);digest.update(b.array());};
    integer.accept(tables.length);
    for(var table:tables) {
      integer.accept(table.n_primitive_14);integer.accept(table.n_vert_04);integer.accept(table.n_normal_0c);integer.accept(table.scale_18);
      for(var vectors:new org.joml.Vector3f[][]{table.vert_top_00,table.normal_top_08})for(var v:vectors) {
        integer.accept(Float.floatToIntBits(v.x));integer.accept(Float.floatToIntBits(v.y));integer.accept(Float.floatToIntBits(v.z));
      }
    }
    return HexFormat.of().formatHex(digest.digest());
  }
  public static boolean sameTables(Model124 model,TmdObjTable1c[] tables) {
    if(model.modelParts_00.length!=tables.length)return false;
    for(int i=0;i<tables.length;i++)if(model.modelParts_00[i].tmd_08!=tables[i])return false;
    return true;
  }
  @EventListener public void loaded(SubmapLoadEvent event) {
    clear();targets.clear();failed.clear();smap=null;
    if(!(event.getSubmap() instanceof RetailSubmap retail)||(retail.cut!=725&&retail.cut!=12))return;
    try {
      var files=DevelopmentAssetSource.fieldPath("SECT/DRGN21.BIN/725");
      String[] names={"99","198"};String[] hashes={"ddc09e178c39add18bac53ce04b066088aa6b459b58062c4592f5134b3013c84","8b10b09677ed27b9ed65a0d92989ac0b40496ecb1bace57b372b82fbe4e1866e"};
      var expected=new HashMap<String,Boolean>();
      for(int i=0;i<2;i++) {
        var path=files.resolve(names[i]);if(!PlosFieldModel.hash(path).equals(hashes[i]))throw new IllegalStateException("Native source changed");
        var canonical=new CContainer("Verified Plos identity",new FileData(Files.readAllBytes(path)));
        expected.put(fingerprint(canonical.tmdPtr_00.tmd.objTable),i==1);
      }
      for(var object:event.submapObjects) {
        if(object.model==null)continue;var tables=object.model.tmdPtr_00.tmd.objTable;
        var wounded=expected.get(fingerprint(tables));
        if(wounded!=null)targets.add(new Target(tables,wounded));
      }
      smap=event.getEngineState();
    } catch(Exception e){org.apache.logging.log4j.LogManager.getLogger(PlosFieldMod.class).error("Plos identity setup failed; retaining native models",e);}
  }
  @EventListener public void lifecycle(ScriptLifecycleEvent event) {
    int index=event.scriptIndex;
    if(event.getLifecycle()==ScriptLifecycleEvent.Lifecycle.PRE_DEALLOCATE){remove(index);return;}
    var entry=entries.get(index);
    if(event.getLifecycle()==ScriptLifecycleEvent.Lifecycle.POST_RENDER_CALLBACK) {
      if(entry!=null&&entry.replacing) {
        entry.owner.model_00.partInvisible_f4=entry.visibility;entry.replacing=false;
        entry.mesh.queue(entry.owner.model_00);
        if(legend.game.npc.UserNpcReplacement.hasActiveRules()) legend.game.npc.UserNpcReplacement.submitHd(entry.owner.model_00);
        if(legend.game.devbridge.NativeActorDiscovery.enabled()) legend.game.devbridge.NativeActorDiscovery.submitHd(entry.owner.model_00);
        if(entry.target.wounded)woundedFrames++;else fullFrames++;
        lastSkinNanos=entry.mesh.lastSkinNanos;lastUploadNanos=entry.mesh.lastUploadNanos;
      }
      return;
    }
    if(event.getLifecycle()!=ScriptLifecycleEvent.Lifecycle.PRE_RENDER_CALLBACK||smap==null)return;
    var state=SCRIPTS.getState(index);
    if(state==null||!(state.innerStruct_00 instanceof SubmapObject210 owner))return;
    if(currentEngineState_8004dd04!=smap){clear();smap=null;return;}
    Target target=null;
    for(var candidate:targets)if(sameTables(owner.model_00,candidate.tables)){target=candidate;break;}
    if(entry!=null&&(entry.owner!=owner||entry.target!=target)){remove(index);entry=null;}
    if(target==null){identityRejections++;return;}
    if(!enabled||owner.hidden_128||state.hasAnyFlag(FLAG_RENDERER_NOT_SET|FLAG_CHILD_SCRIPT))return;
    // Preserve scripted part hiding through native fallback until mixed-triangle
    // visibility mapping has its own validation. Keep the normal native shadow.
    if(owner.model_00.partInvisible_f4!=0){visibilityFallbacks++;return;}
    if(entry==null&&!failed.contains(target)) {
      try {
        var mesh=new PlosFieldModel(Path.of(System.getProperty("plos.assetDir")),Path.of(System.getProperty("plos.master")),target.wounded);
        entry=new Entry(owner,target,mesh);entries.put(index,entry);created++;
      } catch(Exception e){failed.add(target);org.apache.logging.log4j.LogManager.getLogger(PlosFieldMod.class).error("Plos mesh failed; retaining native model",e);}
    }
    if(entry==null)return;
    try {
      entry.mesh.update(owner.model_00);entry.visibility=owner.model_00.partInvisible_f4;
      owner.model_00.partInvisible_f4=-1L;entry.replacing=true;
    } catch(Exception e) {failed.add(target);remove(index);org.apache.logging.log4j.LogManager.getLogger(PlosFieldMod.class).error("Plos pose failed; retaining native model",e);}
  }
  private void remove(int index) {
    var entry=entries.remove(index);
    if(entry!=null){if(entry.replacing)entry.owner.model_00.partInvisible_f4=entry.visibility;entry.mesh.delete();deleted++;}
  }
  private void clear(){for(int index:entries.keySet().toArray(Integer[]::new))remove(index);}
}
