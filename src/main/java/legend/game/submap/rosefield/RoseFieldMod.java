package legend.game.submap.rosefield;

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
import legend.game.types.Model124;
import legend.game.unpacker.FileData;
import org.apache.logging.log4j.LogManager;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;
import org.joml.Vector3f;

import java.nio.file.Files;
import java.nio.file.Path;

import static legend.core.GameEngine.EVENTS;
import static legend.core.GameEngine.SCRIPTS;
import static legend.game.EngineStates.currentEngineState_8004dd04;
import static legend.game.Graphics.vsyncMode_8007a3b8;
import static legend.game.scripting.ScriptState.FLAG_CHILD_SCRIPT;
import static legend.game.scripting.ScriptState.FLAG_RENDERER_NOT_SET;

/** Opt-in modern clip playback for the verified opening forest Rose actor. */
@Mod(id = "rose_field_hd", version = "^3.0.0")
public final class RoseFieldMod {
  public static final int CUT = 704, OBJECT = 1;
  private static final int STONE_OBJECT = 5;
  private static final String STONE_SHA = "0dd54997563a72cd47dd685f8f008f28c1b290cf2131c95cf88dadf793d2b1e1";
  private static final String NATIVE_SHA = "70a79c1ec042f7f735f05e375bc10c89251596ebd364ebcaabb8fd4ec4880818";
  private static final String SOURCE_SHA = "ef3224cada5f242dd35002b7df9e0b283c3d8fad8b4f202fd4b9a19ae9b5d1e9";
  private static RoseFieldMod active;
  public static volatile boolean enabled = true;
  public static volatile long waitingFrames, runningFrames, fallbacks, created, deleted;
  public static volatile int authoredFrame = -1, authoredSlot = -1;
  public static volatile long landFrames, holdFrames, riseFrames;
  public static volatile long rescueFrames, turnFrames, leanFrames, releaseFrames;
  public static volatile long stoneViewFrames, stoneReactFrames;
  public static volatile long anchoredStoneDraws;
  public static volatile long stationaryWaitDraws, unsupportedAfterRescue;
  private final boolean model6 = Boolean.getBoolean("roseField.model6");
  private final boolean model5 = Boolean.getBoolean("roseField.model5");
  private final boolean crouch = Boolean.getBoolean("roseField.crouch");

  private SMap map;
  private TmdObjTable1c[] tables;
  private TmdObjTable1c[] stoneTables;
  private final Vector3f stoneNativePosition = new Vector3f();
  private Model124 positionedStone;
  private SubmapObject210 owner;
  private RoseFieldModel mesh;
  private boolean replacing, wasHd, failed, reachedDialogue, rescueArcSeen;
  private long nativeMask;
  private int lastSlot = -1;

  public RoseFieldMod() {
    if(active != null) active.leave();
    active = this;
    if(System.getProperty("roseField.assets") != null) EVENTS.register(this);
  }

  @EventListener
  public void loaded(SubmapLoadEvent event) {
    leave();
    if(!(event.getSubmap() instanceof RetailSubmap retail) || retail.cut != CUT) return;
    try {
      var path = Path.of(System.getProperty("dart.dev.readOnlyFiles", "files"), "SECT/DRGN21.BIN/719/33");
      if(!NATIVE_SHA.equals(FeyrbrandFieldModel.hash(path))) throw new IllegalStateException("Rose native hash mismatch");
      var canonical = new CContainer("Verified opening Rose", new FileData(Files.readAllBytes(path)));
      var candidate = event.submapObjects.get(OBJECT).model.tmdPtr_00.tmd.objTable;
      if(!FeyrbrandFieldMod.fingerprint(canonical.tmdPtr_00.tmd.objTable)
        .equals(FeyrbrandFieldMod.fingerprint(candidate))) throw new IllegalStateException("Rose field identity mismatch");
      tables = candidate;
      map = event.getEngineState();
    } catch(Exception error) {
      LogManager.getLogger(RoseFieldMod.class).error("Opening Rose identity unavailable", error);
    }
    if(model6 && map != null) {
      try {
        var path = Path.of(System.getProperty("dart.dev.readOnlyFiles", "files"), "SECT/DRGN21.BIN/719/165");
        if(!STONE_SHA.equals(FeyrbrandFieldModel.hash(path))) throw new IllegalStateException("Rose stone hash mismatch");
        var canonical = new CContainer("Verified opening Rose stone", new FileData(Files.readAllBytes(path)));
        var candidate = event.submapObjects.get(STONE_OBJECT).model.tmdPtr_00.tmd.objTable;
        if(!FeyrbrandFieldMod.fingerprint(canonical.tmdPtr_00.tmd.objTable)
          .equals(FeyrbrandFieldMod.fingerprint(candidate))) throw new IllegalStateException("Rose stone identity mismatch");
        stoneTables = candidate;
      } catch(Exception error) {
        LogManager.getLogger(RoseFieldMod.class).error("Opening Rose stone identity unavailable", error);
      }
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
    if(stoneTables != null && state == map.sobjs_800c6880[STONE_OBJECT]) {
      var stone = actor.model_00;
      if(stone == positionedStone && event.getLifecycle() == ScriptLifecycleEvent.Lifecycle.POST_RENDER_CALLBACK) {
        restoreStone();
        anchoredStoneDraws++;
      } else if(event.getLifecycle() == ScriptLifecycleEvent.Lifecycle.PRE_RENDER_CALLBACK &&
        enabled && wasHd && (lastSlot == 12 || lastSlot == 13) && !actor.hidden_128 &&
        !state.hasAnyFlag(FLAG_RENDERER_NOT_SET | FLAG_CHILD_SCRIPT) &&
        FeyrbrandFieldMod.sameTables(stone, stoneTables)) {
        stoneNativePosition.set(stone.coord2_14.coord.transfer);
        mesh.stonePosition(stone.coord2_14.coord.transfer);
        positionedStone = stone;
        FeyrbrandFieldMod.invalidateNativeCoordinates(stone);
      }
      return;
    }
    if(actor.sobjIndex_12e != OBJECT) return;
    if(event.getLifecycle() == ScriptLifecycleEvent.Lifecycle.PRE_DEALLOCATE) {
      if(actor == owner) release();
      return;
    }
    var model = actor.model_00;
    if(event.getLifecycle() == ScriptLifecycleEvent.Lifecycle.POST_RENDER_CALLBACK) {
      if(actor == owner && replacing) {
        model.partInvisible_f4 = nativeMask;
        replacing = false;
        mesh.queue(model);
        wasHd = true;
        authoredFrame = mesh.frame();
        authoredSlot = lastSlot;
        switch(lastSlot) {
          case 0 -> {
            waitingFrames++;
            if(actor.animIndex_132 == 1) stationaryWaitDraws++;
          }
          case 1 -> runningFrames++;
          case 4 -> riseFrames++;
          case 5 -> landFrames++;
          case 8 -> holdFrames++;
          case 3 -> rescueFrames++;
          case 9 -> turnFrames++;
          case 10 -> leanFrames++;
          case 11 -> releaseFrames++;
          case 12 -> stoneViewFrames++;
          case 13 -> stoneReactFrames++;
        }
      }
      return;
    }
    if(event.getLifecycle() != ScriptLifecycleEvent.Lifecycle.PRE_RENDER_CALLBACK) return;
    if(!FeyrbrandFieldMod.sameTables(model, tables)) {
      if(owner != null) release();
      return;
    }
    if(owner != null && owner != actor) release();
    int slot = actor.animIndex_132;
    // Slot 4 is the post-rescue turn from the crouch. Earlier slot 0 is the cliff perch.
    if(slot == 4) reachedDialogue = true;
    if(slot == 6) rescueArcSeen = true;
    boolean dialogue = reachedDialogue && (slot == 0 || slot == 1 && actor.movementTicks_144 > 0);
    // The first slot 5 is before the slot 6 arcs and must stay native.
    boolean rescue = crouch && rescueArcSeen && (slot == 5 || slot == 8 || slot == 4);
    int authored = dialogue || rescue ? slot : -1;
    if(model5) {
      if(slot == 3 || slot == 6 || slot == 5 && !rescueArcSeen) authored = 3;
      if(reachedDialogue && slot == 1 && actor.movementTicks_144 == 0 && actor.rotationFrames_188 > 0) authored = 9;
      // Keep the turn pose through the native slot's stationary tail.
      if(slot == 1 && authored == -1 && lastSlot == 9) authored = 9;
      if(reachedDialogue && (slot == 10 || slot == 11)) authored = slot;
      if(model6 && reachedDialogue && (slot == 12 || slot == 13)) authored = slot;
      // Native slot 1 can remain active after travel stops and between turns.
      if(model6 && reachedDialogue && slot == 1 && authored == -1) authored = 0;
    }
    if(model6 && reachedDialogue && enabled && authored == -1 && !actor.hidden_128 &&
      model.partInvisible_f4 == 0 && !state.hasAnyFlag(FLAG_RENDERER_NOT_SET | FLAG_CHILD_SCRIPT)) {
      unsupportedAfterRescue++;
    }
    if(failed || !enabled || actor.hidden_128 || model.partInvisible_f4 != 0 ||
      state.hasAnyFlag(FLAG_RENDERER_NOT_SET | FLAG_CHILD_SCRIPT) || authored == -1) {
      if(wasHd) FeyrbrandFieldMod.invalidateNativeCoordinates(model);
      wasHd = false;
      lastSlot = -1;
      authoredSlot = -1;
      fallbacks++;
      return;
    }
    try {
      if(mesh == null) {
        var source = Path.of(System.getProperty("roseField.source"));
        if(!SOURCE_SHA.equals(FeyrbrandFieldModel.hash(source))) throw new IllegalStateException("Rose source hash mismatch");
        mesh = new RoseFieldModel(Path.of(System.getProperty("roseField.assets")), crouch, Boolean.getBoolean("roseField.multiStage"), model5, model6);
        owner = actor;
        created++;
      }
      mesh.update(authored, SCRIPTS.isPaused() ? 0 : vsyncMode_8007a3b8, lastSlot != authored);
      lastSlot = authored;
      nativeMask = model.partInvisible_f4;
      model.partInvisible_f4 = -1L;
      replacing = true;
    } catch(Exception error) {
      failed = true;
      release();
      LogManager.getLogger(RoseFieldMod.class).error("Rose field playback failed; retaining native model", error);
    }
  }

  private void release() {
    restoreStone();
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
    lastSlot = -1;
    authoredFrame = -1;
    authoredSlot = -1;
  }

  private void restoreStone() {
    if(positionedStone != null) {
      positionedStone.coord2_14.coord.transfer.set(stoneNativePosition);
      FeyrbrandFieldMod.invalidateNativeCoordinates(positionedStone);
      positionedStone = null;
    }
  }

  private void leave() {
    release();
    map = null;
    tables = null;
    stoneTables = null;
    failed = false;
    reachedDialogue = false;
    rescueArcSeen = false;
  }
}
