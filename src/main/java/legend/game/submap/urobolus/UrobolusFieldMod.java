package legend.game.submap.urobolus;

import legend.game.combat.hd.UrobolusFieldHdModel;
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
import legend.game.unpacker.DevelopmentAssetSource;
import legend.game.unpacker.FileData;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static legend.core.GameEngine.EVENTS;
import static legend.core.GameEngine.SCRIPTS;
import static legend.game.EngineStates.currentEngineState_8004dd04;
import static legend.game.scripting.ScriptState.FLAG_CHILD_SCRIPT;
import static legend.game.scripting.ScriptState.FLAG_RENDERER_NOT_SET;

/**
 * Built-in HD Urobolus in its one native field appearance: Limestone Cave cut 53 ({@code DRGN21/163}), submap object model
 * {@code DRGN21/164/99} (Claude, 2026-12-10). Same lifecycle as {@link FeyrbrandFieldMod}: the native object, scripts, animation
 * and visibility stay authoritative; hidden objects, scripted part hiding and any failure keep the native model.
 */
@Mod(id = "urobolus_field_hd", version = "^3.0.0")
public final class UrobolusFieldMod {
  private static final Logger LOGGER = LogManager.getLogger(UrobolusFieldMod.class);
  /** Release selector; the field reuses the verified battle payload. */
  public static final String PROPERTY = "urobolus.field.hdAssets";
  public static final int CUT = 53;
  public static volatile long created, deleted, frames, visibilityFallbacks;

  private static final class Entry {
    final SubmapObject210 owner;
    final UrobolusFieldHdModel body;
    long visibility;
    boolean replacing, wasHd;

    Entry(final SubmapObject210 owner, final UrobolusFieldHdModel body) {
      this.owner = owner;
      this.body = body;
    }
  }

  private final Map<Integer, Entry> entries = new HashMap<>();
  private TmdObjTable1c[] target;
  private boolean failed;
  private SMap smap;
  private static UrobolusFieldMod active;

  public UrobolusFieldMod() {
    // Return-to-title reboots mods without script deallocation events.
    if(active != null) {
      active.clear();
    }
    active = this;
    if(System.getProperty(PROPERTY) != null) {
      EVENTS.register(this);
    }
  }

  @EventListener
  public void rendering(final RenderEvent event) {
    if(this.smap == null) {
      return;
    }
    final boolean leaving = currentEngineState_8004dd04 != this.smap || switch(this.smap.smapLoadingStage_800cb430) {
      case TRANSITION_TO_ENGINE_STATE_18, TRANSITION_TO_COMBAT_19, TRANSITION_TO_TITLE_20, TRANSITION_TO_FMV_21 -> true;
      default -> false;
    };
    if(leaving) {
      this.reset();
    }
  }

  @EventListener
  public void stateChanged(final EngineStateChangeEvent event) {
    if(this.smap != null && event.engineState != this.smap) {
      this.reset();
    }
  }

  @EventListener
  public void loaded(final SubmapLoadEvent event) {
    this.reset();
    this.failed = false;
    if(!(event.getSubmap() instanceof RetailSubmap retail) || retail.cut != CUT) {
      return;
    }
    try {
      final Path file = DevelopmentAssetSource.fieldPath("SECT/DRGN21.BIN/164").resolve("99");
      if(!UrobolusFieldHdModel.FIELD_NATIVE_SHA.equals(FeyrbrandFieldModel.hash(file))) {
        throw new IllegalStateException("Native field Urobolus changed");
      }
      final String expected = FeyrbrandFieldMod.fingerprint(new CContainer("Verified field Urobolus identity", new FileData(Files.readAllBytes(file))).tmdPtr_00.tmd.objTable);
      for(final var object : event.submapObjects) {
        if(object.model == null) {
          continue;
        }
        final var tables = object.model.tmdPtr_00.tmd.objTable;
        if(tables.length == UrobolusFieldHdModel.FIELD_PARTS && expected.equals(FeyrbrandFieldMod.fingerprint(tables))) {
          this.target = tables;
        }
      }
      this.smap = event.getEngineState();
    } catch(final Exception e) {
      LOGGER.error("Urobolus field identity setup failed; retaining the native model", e);
    }
  }

  @EventListener
  public void lifecycle(final ScriptLifecycleEvent event) {
    final int index = event.scriptIndex;
    if(event.getLifecycle() == ScriptLifecycleEvent.Lifecycle.PRE_DEALLOCATE) {
      this.remove(index);
      return;
    }
    Entry entry = this.entries.get(index);
    if(event.getLifecycle() == ScriptLifecycleEvent.Lifecycle.POST_RENDER_CALLBACK) {
      if(entry != null && entry.replacing) {
        entry.owner.model_00.partInvisible_f4 = entry.visibility;
        entry.replacing = false;
        entry.body.queue(entry.owner.model_00);
        if(legend.game.npc.UserNpcReplacement.hasActiveRules()) legend.game.npc.UserNpcReplacement.submitHd(entry.owner.model_00);
        if(legend.game.devbridge.NativeActorDiscovery.enabled()) legend.game.devbridge.NativeActorDiscovery.submitHd(entry.owner.model_00);
        entry.wasHd = true;
        frames++;
      }
      return;
    }
    if(event.getLifecycle() != ScriptLifecycleEvent.Lifecycle.PRE_RENDER_CALLBACK || this.smap == null || this.target == null) {
      return;
    }
    final var state = SCRIPTS.getState(index);
    if(state == null || !(state.innerStruct_00 instanceof SubmapObject210 owner)) {
      return;
    }
    if(currentEngineState_8004dd04 != this.smap) {
      this.reset();
      return;
    }
    if(!FeyrbrandFieldMod.sameTables(owner.model_00, this.target)) {
      if(entry != null) {
        this.remove(index);
      }
      return;
    }
    if(entry != null && entry.owner != owner) {
      this.remove(index);
      entry = null;
    }
    if(owner.hidden_128 || state.hasAnyFlag(FLAG_RENDERER_NOT_SET | FLAG_CHILD_SCRIPT) || owner.model_00.partInvisible_f4 != 0) {
      if(owner.model_00.partInvisible_f4 != 0) {
        visibilityFallbacks++;
      }
      if(entry != null && entry.wasHd) {
        FeyrbrandFieldMod.invalidateNativeCoordinates(owner.model_00);
        entry.wasHd = false;
      }
      return;
    }
    if(entry == null && !this.failed) {
      try {
        entry = new Entry(owner, new UrobolusFieldHdModel(Path.of(System.getProperty(PROPERTY))));
        this.entries.put(index, entry);
        created++;
      } catch(final Exception e) {
        this.failed = true;
        LOGGER.error("Urobolus field HD load failed; retaining the native model", e);
      }
    }
    if(entry == null) {
      return;
    }
    try {
      entry.body.update(owner.model_00);
      entry.visibility = owner.model_00.partInvisible_f4;
      owner.model_00.partInvisible_f4 = -1L;
      entry.replacing = true;
    } catch(final RuntimeException e) {
      this.failed = true;
      this.remove(index);
      LOGGER.error("Urobolus field pose failed; retaining the native model", e);
    }
  }

  private void remove(final int index) {
    final Entry entry = this.entries.remove(index);
    if(entry != null) {
      if(entry.replacing) {
        entry.owner.model_00.partInvisible_f4 = entry.visibility;
      }
      entry.body.delete();
      deleted++;
    }
  }

  private void clear() {
    for(final int index : this.entries.keySet().toArray(Integer[]::new)) {
      this.remove(index);
    }
  }

  private void reset() {
    this.clear();
    this.target = null;
    this.smap = null;
  }
}
