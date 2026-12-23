package legend.game.submap.feyrbrand;

import legend.game.unpacker.DevelopmentAssetSource;

import legend.game.modding.events.submap.SubmapLoadEvent;
import legend.game.modding.events.RenderEvent;
import legend.game.modding.events.engine.EngineStateChangeEvent;
import legend.game.release.ReleaseRuntime;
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
@Mod(id="feyrbrand_field_hd",version="^3.0.0")
public final class FeyrbrandFieldMod {
  public static volatile boolean enabled=true;
  public static volatile long created,deleted,fullFrames,visibilityFallbacks,identityRejections;
  public static volatile long lastSkinNanos,lastUploadNanos;
  private record Target(TmdObjTable1c[] tables) { }
  private static final class Entry {
    final SubmapObject210 owner;final Target target;final FeyrbrandFieldModel mesh;
    long visibility;boolean replacing,wasHd;
    Entry(SubmapObject210 owner,Target target,FeyrbrandFieldModel mesh){this.owner=owner;this.target=target;this.mesh=mesh;}
  }
  private final Map<Integer,Entry> entries=new HashMap<>();
  private final List<Target> targets=new ArrayList<>();
  private final Set<Target> failed=Collections.newSetFromMap(new IdentityHashMap<>());
  private SMap smap;
  private static FeyrbrandFieldMod active;
  public FeyrbrandFieldMod(){
    // Native return-to-title reboots mods without script deallocation events.
    // Dispose the previous manager before the event bus replaces its listeners.
    if(active!=null)active.clear();active=this;
    if(System.getProperty("feyrbrand.assetDir")!=null)EVENTS.register(this);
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
    if(!(event.getSubmap() instanceof RetailSubmap retail)||(retail.cut!=703&&retail.cut!=704))return;
    try {
      var files=DevelopmentAssetSource.fieldPath("SECT/DRGN21.BIN/719");
      String[] names={"66"};String[] hashes={FeyrbrandSkin.NATIVE_SHA};
      var expected=new HashSet<String>();
      for(int i=0;i<1;i++) {
        var path=files.resolve(names[i]);if(!FeyrbrandFieldModel.hash(path).equals(hashes[i]))throw new IllegalStateException("Native source changed");
        var canonical=new CContainer("Verified Feyrbrand identity",new FileData(Files.readAllBytes(path)));
        expected.add(fingerprint(canonical.tmdPtr_00.tmd.objTable));
      }
      for(var object:event.submapObjects) {
        if(object.model==null)continue;var tables=object.model.tmdPtr_00.tmd.objTable;
        if(expected.contains(fingerprint(tables)))targets.add(new Target(tables));
      }
      smap=event.getEngineState();
    } catch(Exception e){org.apache.logging.log4j.LogManager.getLogger(FeyrbrandFieldMod.class).error("Feyrbrand identity setup failed; retaining native models",e);}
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
        entry.wasHd=true;fullFrames++;
        lastSkinNanos=entry.mesh.skinNanos;lastUploadNanos=entry.mesh.uploadNanos;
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
    if(!enabled||owner.hidden_128||state.hasAnyFlag(FLAG_RENDERER_NOT_SET|FLAG_CHILD_SCRIPT)){if(entry!=null&&entry.wasHd){invalidateNativeCoordinates(owner.model_00);entry.wasHd=false;}return;}
    // Preserve scripted part hiding through native fallback until mixed-triangle
    // visibility mapping has its own validation. Keep the normal native shadow.
    if(owner.model_00.partInvisible_f4!=0){if(entry!=null&&entry.wasHd){invalidateNativeCoordinates(owner.model_00);entry.wasHd=false;}visibilityFallbacks++;return;}
    if(entry==null&&!failed.contains(target)) {
      try {
        final Path master = ReleaseRuntime.enabled() ? null : Path.of(System.getProperty("feyrbrand.master"));
        var mesh=new FeyrbrandFieldModel(Path.of(System.getProperty("feyrbrand.assetDir")),master);
        entry=new Entry(owner,target,mesh);entries.put(index,entry);created++;
      } catch(Exception e){failed.add(target);org.apache.logging.log4j.LogManager.getLogger(FeyrbrandFieldMod.class).error("Feyrbrand mesh failed; retaining native model",e);}
    }
    if(entry==null)return;
    try {
      entry.mesh.update(owner.model_00);entry.visibility=owner.model_00.partInvisible_f4;
      owner.model_00.partInvisible_f4=-1L;entry.replacing=true;
    } catch(Exception e) {failed.add(target);remove(index);org.apache.logging.log4j.LogManager.getLogger(FeyrbrandFieldMod.class).error("Feyrbrand pose failed; retaining native model",e);}
  }
  public static void invalidateNativeCoordinates(Model124 model){model.coord2_14.flg=0;for(var part:model.modelParts_00)part.coord2_04.flg=0;}
  private void remove(int index) {
    var entry=entries.remove(index);
    if(entry!=null){if(entry.replacing)entry.owner.model_00.partInvisible_f4=entry.visibility;entry.mesh.delete();deleted++;}
  }
  private void clear(){for(int index:entries.keySet().toArray(Integer[]::new))remove(index);}
}
