package legend.game.combat.hd;

import legend.game.combat.bent.PlayerBattleEntity;
import legend.game.modding.events.battle.BattleEndedEvent;
import legend.game.modding.events.battle.CombatantModelLoadedEvent;
import legend.game.scripting.ScriptLifecycleEvent;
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
import static legend.game.combat.bent.BattleEntity27c.FLAG_1;
import static legend.game.combat.bent.BattleEntity27c.FLAG_HIDE;
import static legend.game.combat.bent.BattleEntity27c.FLAG_MONSTER_SUB_PART;

/**
 * Opt-in battle replacement of Dart (char 0), Lavitz (1), Shana (2), Haschel (4, fists), Albert (5) and Kongol (7, axe), Meru (6, hammer), Miranda (8, bow) with the ACCEPTED field models and their HD weapons (Claude, 2026-11-23).
 * <p>Enable per character with {@code -Ddart.battle.hdAssets=<payload dir>} (+ optional {@code -Ddart.battle.hdSword=<dir>}) and/or
 * {@code -Dshana.battle.hdAssets=<payload dir>} (+ optional {@code -Dshana.battle.hdBow=<dir>}), {@code -Dlavitz.battle.hdAssets} / {@code -Dalbert.battle.hdAssets} (+ {@code hdSpear}), {@code -Dhaschel.battle.hdAssets}, {@code -Dkongol.battle.hdAssets} (+ {@code hdAxe}), {@code -Dmiranda.battle.hdAssets} (+ {@code hdBow}), {@code -Dmeru.battle.hdAssets} (+ {@code hdHammer}). Any load, identity or draw failure leaves (or restores) the native model.
 * Same lifecycle pattern as the older per-character probes: native parts are hidden only during the render callback; native animation, root motion, timing and
 * effects are untouched. Normal forms only; Dragoon forms, scripted part-visibility effects and hidden/sub-part states stay native.</p>
 */
@Mod(id = "hd_battle", version = "^3.0.0")
public final class HdBattleMod {
  private static final Logger LOGGER = LogManager.getLogger(HdBattleMod.class);

  private static final class Entry {
    final PlayerBattleEntity player;
    final HdBattleBody body;
    final int charId;
    long savedVisibility;
    boolean replacing, propVisible, checked, valid;

    Entry(final PlayerBattleEntity player, final HdBattleBody body, final int charId) {
      this.player = player;
      this.body = body;
      this.charId = charId;
    }
  }

  private final Map<Integer, Entry> entries = new HashMap<>();
  /** Per character id (0 Dart, 2 Shana): frames the HD body was drawn, and frames the native model was kept. */
  public static final long[] QUEUED = new long[9], NATIVE_FALLBACK = new long[9];
  /** Why the native model was kept (diagnostics): hidden part bits other than the prop's, and counts [state mismatch, sub-part, hide, flag 1, dragoon] per character id. */
  public static final long[] FALLBACK_PART_BITS = new long[9];
  public static final long[][] FALLBACK_STATE = new long[9][5];
  /** Per character id: HD bodies created and released (must be equal after a battle ends). */
  public static final long[] CREATED = new long[9], DELETED = new long[9];
  /** CPU time of skinning + upload + queueing per frame (ns): ring of the latest 4096 samples per character id, for performance tests. */
  public static final long[][] QUEUE_NANOS = new long[9][4096];
  public static final long[] QUEUE_SAMPLES = new long[9];

  /** Bowstring telemetry (Shana): current and maximum string displacement in native units, and the current gate weight (1 = hand on the string). */
  public static float stringPull() {
    return HdBattleProp.lastPull;
  }

  public static float stringMaxPull() {
    return HdBattleProp.maxPull;
  }

  public static float stringDistance() {
    return HdBattleProp.lastDist;
  }

  public static String stringDisplacement() {
    return HdBattleProp.lastDx + "," + HdBattleProp.lastDy + "," + HdBattleProp.lastDz + "," + HdBattleProp.lastHx + "," + HdBattleProp.lastHy + "," + HdBattleProp.lastHz;
  }

  /** Latest Shana bow frame (columns belly, axis, third; translation = grip), or null. */
  public static org.joml.Matrix4f bowFrame() {
    return HdBattleProp.lastFrame;
  }

  public static float stringGate() {
    return HdBattleProp.lastGate;
  }

  /** Spear carry telemetry (test aid): [frames, mean shift, max shift, min fist position along the shaft, max, frames outside the shaft, frames the LEFT hand held, frames the prop was slid along its axis to keep the fist on the shaft] since the last reset. */
  public static double[] carryStats() {
    synchronized(HdBattleProp.CARRY) {
      final double[] c = HdBattleProp.CARRY;
      return new double[] {c[0], c[0] == 0 ? 0 : c[1] / c[0], c[2], c[3], c[4], c[5], c[6], c[8]};
    }
  }

  /** HD mesh telemetry (needs -Dhdbattle.telemetry=true): [frames, max edge stretch, frames beyond 3x, frames with a non-finite vertex] for a character id. */
  public static double[] meshStats(final int charId) {
    return RigBattleHdModel.MESH[charId].clone();
  }

  public static void resetTelemetry() {
    synchronized(HdBattleProp.CARRY) {
      HdBattleProp.resetCarry();
    }
    RigBattleHdModel.resetMesh();
  }

  public HdBattleMod() {
    if(System.getProperty("dart.battle.hdAssets") != null || System.getProperty("shana.battle.hdAssets") != null
      || System.getProperty("lavitz.battle.hdAssets") != null || System.getProperty("albert.battle.hdAssets") != null
      || System.getProperty("haschel.battle.hdAssets") != null || System.getProperty("kongol.battle.hdAssets") != null || System.getProperty("miranda.battle.hdAssets") != null
      || System.getProperty("meru.battle.hdAssets") != null) {
      EVENTS.register(this);
    }
  }

  private static Path dirOrNull(final String property) {
    final String value = System.getProperty(property);
    return value == null || !Files.isDirectory(Path.of(value)) ? null : Path.of(value);
  }

  @EventListener public void loaded(final CombatantModelLoadedEvent event) {
    if(event.combatant.charSlot_19c < 0) {
      return;
    }
    final int index = 6 + event.combatant.charSlot_19c;
    this.remove(index);
    final var player = SCRIPTS.getObject(index, PlayerBattleEntity.class);
    // CombatantStruct1a8.isDragoon tests the low bit of the legacy character index, which is set for every odd character id (Lavitz 1, Albert 5): ask the script state instead.
    if(player == null || player.isDragoon()) {
      return;
    }
    final int charId = player.charId_272;
    LOGGER.info("Battle HD: model loaded for character {} ({} parts)", charId, event.model.modelParts_00 == null ? -1 : event.model.modelParts_00.length);
    try {
      final HdBattleBody body;
      if(charId == 0 && System.getProperty("dart.battle.hdAssets") != null) {
        body = new DartBattleHdModel(Path.of(System.getProperty("dart.battle.hdAssets")), dirOrNull("dart.battle.hdSword"));
      } else if(charId == 2 && System.getProperty("shana.battle.hdAssets") != null) {
        body = new RigBowBattleHdModel(Path.of(System.getProperty("shana.battle.hdAssets")), dirOrNull("shana.battle.hdBow"), "Shana", RigBowBattleHdModel.SHANA_SHA, 20);
      } else if(charId == 1 && System.getProperty("lavitz.battle.hdAssets") != null) {
        body = new RigBattleHdModel(Path.of(System.getProperty("lavitz.battle.hdAssets")), dirOrNull("lavitz.battle.hdSpear"), "Lavitz", RigBattleHdModel.LAVITZ_SHA, 16, 1, 3, 7, 6, false);
      } else if(charId == 5 && System.getProperty("albert.battle.hdAssets") != null) {
        body = new RigBattleHdModel(Path.of(System.getProperty("albert.battle.hdAssets")), dirOrNull("albert.battle.hdSpear"), "Albert", RigBattleHdModel.ALBERT_SHA, 21, 5, 3, 7, 6, false);
      } else if(charId == 4 && System.getProperty("haschel.battle.hdAssets") != null) {
        // Haschel fights bare-handed: no prop, both HD hands curled into fists.
        body = new RigBattleHdModel(Path.of(System.getProperty("haschel.battle.hdAssets")), null, "Haschel", RigBattleHdModel.HASCHEL_SHA, 17, 4, -1, 6, 5, true);
      } else if(charId == 6 && System.getProperty("meru.battle.hdAssets") != null) {
        body = new RigBattleHdModel(Path.of(System.getProperty("meru.battle.hdAssets")), dirOrNull("meru.battle.hdHammer"), "Meru", RigBattleHdModel.MERU_SHA, 22, 6, 21, 7, 6, false);
      } else if(charId == 8 && System.getProperty("miranda.battle.hdAssets") != null) {
        body = new RigBowBattleHdModel(Path.of(System.getProperty("miranda.battle.hdAssets")), dirOrNull("miranda.battle.hdBow"), "Miranda", RigBowBattleHdModel.MIRANDA_SHA, 19);
      } else if(charId == 7 && System.getProperty("kongol.battle.hdAssets") != null) {
        body = new RigBattleHdModel(Path.of(System.getProperty("kongol.battle.hdAssets")), dirOrNull("kongol.battle.hdAxe"), "Kongol", RigBattleHdModel.KONGOL_SHA, 18, 7, 9, 6, 5, false);
      } else {
        return;
      }
      this.entries.put(index, new Entry(player, body, charId));
      CREATED[charId]++;
    } catch(final Throwable e) {
      LOGGER.error("Battle HD load failed for character {}; retaining the native model", charId, e);
    }
  }

  @EventListener public void lifecycle(final ScriptLifecycleEvent event) {
    final Entry entry = this.entries.get(event.scriptIndex);
    if(entry == null) {
      return;
    }
    final var model = entry.player.model_148;
    switch(event.getLifecycle()) {
      case PRE_RENDER_CALLBACK -> {
        final var state = SCRIPTS.getState(event.scriptIndex);
        if(!entry.checked && model.modelParts_00 != null) {
          entry.checked = true;
          try {
            entry.valid = entry.body.matches(model);
          } catch(final Exception e) {
            LOGGER.error("Battle HD identity check failed", e);
          }
          if(!entry.valid) {
            LOGGER.warn("Battle HD: the native model of character {} does not match the payload fingerprint; native model kept", entry.charId);
          }
        }
        final long propBits = entry.body.propMask();
        entry.replacing = entry.valid && state != null && state.innerStruct_00 == entry.player && !state.hasAnyFlag(FLAG_MONSTER_SUB_PART | FLAG_HIDE | FLAG_1)
          && !entry.player.isDragoon() && (model.partInvisible_f4 & ~propBits) == 0;
        if(entry.valid && !entry.replacing) {
          NATIVE_FALLBACK[entry.charId]++;
          FALLBACK_PART_BITS[entry.charId] |= model.partInvisible_f4 & ~propBits;
          if(state == null || state.innerStruct_00 != entry.player) {
            FALLBACK_STATE[entry.charId][0]++;
          } else {
            if(state.hasAnyFlag(FLAG_MONSTER_SUB_PART)) {
              FALLBACK_STATE[entry.charId][1]++;
            }
            if(state.hasAnyFlag(FLAG_HIDE)) {
              FALLBACK_STATE[entry.charId][2]++;
            }
            if(state.hasAnyFlag(FLAG_1)) {
              FALLBACK_STATE[entry.charId][3]++;
            }
            if(entry.player.isDragoon()) {
              FALLBACK_STATE[entry.charId][4]++;
            }
          }
        }
        if(entry.replacing) {
          entry.savedVisibility = model.partInvisible_f4;
          entry.propVisible = (entry.savedVisibility & propBits) == 0;
          // Hide every native part. Without an HD prop the native weapon stays drawn wherever the native scripts show it.
          model.partInvisible_f4 = entry.body.hasProp() ? -1L : ~(propBits & ~entry.savedVisibility);
        }
      }
      case POST_RENDER_CALLBACK -> {
        if(entry.replacing) {
          model.partInvisible_f4 = entry.savedVisibility;
          entry.replacing = false;
          try {
            final long t0 = System.nanoTime();
            entry.body.queue(model, entry.player.useScissor, entry.player.scissor, entry.propVisible);
            QUEUE_NANOS[entry.charId][(int)(QUEUE_SAMPLES[entry.charId]++ & 4095)] = System.nanoTime() - t0;
            QUEUED[entry.charId]++;
          } catch(final Throwable e) {
            // Fail safe: never take the battle down; the native model is drawn from the next frame.
            entry.valid = false;
            LOGGER.error("Battle HD draw failed for character {}; native model restored", entry.charId, e);
          }
        }
      }
      case PRE_DEALLOCATE -> this.remove(event.scriptIndex);
      default -> { }
    }
  }

  private void remove(final int index) {
    final Entry old = this.entries.remove(index);
    if(old != null) {
      if(old.replacing) {
        old.player.model_148.partInvisible_f4 = old.savedVisibility;
      }
      old.body.delete();
      DELETED[old.charId]++;
    }
  }

  @EventListener public void ended(final BattleEndedEvent event) {
    for(final int index : this.entries.keySet().toArray(Integer[]::new)) {
      this.remove(index);
    }
  }
}
