package legend.game.combat.hd;

import legend.game.combat.bent.BattleEntity27c;
import legend.game.combat.bent.PlayerBattleEntity;
import legend.game.modding.events.battle.BattleEndedEvent;
import legend.game.modding.events.battle.CombatantModelLoadedEvent;
import legend.game.scripting.ScriptLifecycleEvent;
import legend.game.unpacker.DevelopmentAssetSource;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static legend.core.GameEngine.EVENTS;
import static legend.core.GameEngine.SCRIPTS;
import static legend.game.Scus94491BpeSegment_8006.battleState_8006e398;
import static legend.game.combat.bent.BattleEntity27c.FLAG_1;
import static legend.game.combat.bent.BattleEntity27c.FLAG_HIDE;
import static legend.game.combat.bent.BattleEntity27c.FLAG_MONSTER_SUB_PART;
import static legend.game.scripting.ScriptState.FLAG_CHILD_SCRIPT;
import static legend.game.scripting.ScriptState.FLAG_RENDERER_NOT_SET;

/**
 * Opt-in battle replacement of Dart (char 0), Lavitz (1), Shana (2), Haschel (4, fists), Albert (5) and Kongol (7, axe), Rose (3, rapier), Meru (6, hammer), Miranda (8, bow) with the ACCEPTED field models and their HD weapons (Claude, 2026-11-23).
 * <p>Enable per character with {@code -Ddart.battle.hdAssets=<payload dir>} (+ optional {@code -Ddart.battle.hdSword=<dir>}) and/or
 * {@code -Dshana.battle.hdAssets=<payload dir>} (+ optional {@code -Dshana.battle.hdBow=<dir>}), {@code -Dlavitz.battle.hdAssets} / {@code -Dalbert.battle.hdAssets} (+ {@code hdSpear}), {@code -Dhaschel.battle.hdAssets}, {@code -Dkongol.battle.hdAssets} (+ {@code hdAxe}), {@code -Dmiranda.battle.hdAssets} (+ {@code hdBow}), {@code -Dmeru.battle.hdAssets} (+ {@code hdHammer}), {@code -Drose.battle.hdAssets} (+ {@code hdRapier}). Any load, identity or draw failure leaves (or restores) the native model.
 * Same lifecycle pattern as the older per-character probes: native parts are hidden only during the render callback; native animation, root motion, timing and
 * effects are untouched. Normal forms only; Dragoon forms, scripted part-visibility effects and hidden/sub-part states stay native.</p>
 */
@Mod(id = "hd_battle", version = "^3.0.0")
public final class HdBattleMod {
  private static final Logger LOGGER = LogManager.getLogger(HdBattleMod.class);
  /** Creates an enemy body from its configured payload, or returns null when the payload is not configured or incomplete (native model kept). */
  @FunctionalInterface
  interface EnemyBodyFactory {
    HdBattleBody create() throws Exception;
  }

  /**
   * One built-in HD enemy: the monster id from the encounter, the canonical archive member of its native battle model with its
   * SHA-256, the catalog property that activates it, and its body. Each enemy is activated, verified and falls back on its own.
   */
  record EnemyHd(int monsterId, String label, String archive, String nativeSha, String activation, EnemyBodyFactory factory) {
    boolean configured() {
      final String value = System.getProperty(this.activation);
      return value != null && !value.isBlank() && !"false".equalsIgnoreCase(value);
    }
  }

  static final List<EnemyHd> ENEMIES = List.of(
    new EnemyHd(265, "Hoax Kongol", "3402", "5d026bac697d122e648fff6ce6c234ef686696dcabf324c1830661adb3e4a8e9", "kongol.hoax.hd", () -> {
      final var assets = dirOrNull("kongol.battle.hdAssets");
      final var axe = dirOrNull("kongol.battle.hdAxe");
      return assets == null || axe == null ? null : new RigBattleHdModel(assets, axe, "Hoax Kongol", RigBattleHdModel.KONGOL_SHA, 18, -1, 9, 6, 5, false);
    }),
    new EnemyHd(267, "Emperor Doel", "3404", "ed54b14298fbaf8481265383aaa9e59bd3e02adcbe6f8b54304e4a7963871cf0", "doel.battle.hdAssets", () -> {
      final var assets = dirOrNull("doel.battle.hdAssets");
      return assets == null ? null : new DoelBattleHdModel(assets);
    }),
    new EnemyHd(332, "Urobolus", "3469", UrobolusBattleHdModel.NATIVE_SHA, "urobolus.battle.hdAssets", () -> {
      final var assets = dirOrNull("urobolus.battle.hdAssets");
      return assets == null ? null : new UrobolusBattleHdModel(assets);
    })
  );

  static EnemyHd enemy(final int monsterId) {
    for(final EnemyHd enemy : ENEMIES) {
      if(enemy.monsterId() == monsterId) {
        return enemy;
      }
    }
    return null;
  }

  private static final class Entry {
    final BattleEntity27c owner;
    final HdBattleBody body;
    final int charId;
    final String label;
    long savedVisibility;
    long enemyBodyDraws, enemyPropDraws;
    boolean replacing, propVisible, checked, valid;

    Entry(final BattleEntity27c owner, final HdBattleBody body, final int charId, final String label) {
      this.owner = owner;
      this.body = body;
      this.charId = charId;
      this.label = label;
    }

    String enemyName() {
      return this.label;
    }
  }

  /** Per enemy label: HD bodies created and released, and frames drawn (diagnostics and tests). */
  public static final Map<String, long[]> ENEMY_STATS = new java.util.concurrent.ConcurrentHashMap<>();

  private static long[] enemyStats(final String label) {
    return ENEMY_STATS.computeIfAbsent(label, k -> new long[3]);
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

  private final java.util.Map<Integer, ImportedBattlePackage> imported = ImportedBattlePackage.forLaunch();

  public HdBattleMod() {
    legend.game.devbridge.DevBridge.startIfEnabled();   // Phase 11A: opt-in read-only development bridge (no-op unless -Ddevbridge.enable=true)
    this.imported.forEach((charId, pkg) -> LOGGER.info("Battle HD: imported character package {} for character {} loaded and verified", pkg.packageId, charId));
    if(!this.imported.isEmpty() || BattleCharacters.ALL.stream().anyMatch(c -> System.getProperty(c.bodyProperty()) != null)
      || enemyHdConfigured()) {
      EVENTS.register(this);
    }
  }

  private static Path dirOrNull(final String property) {
    final String value = System.getProperty(property);
    return value == null || !Files.isDirectory(Path.of(value)) ? null : Path.of(value);
  }

  /** The user's imported model when one is active and loads; otherwise the built-in HD body; null leaves the original game model. */
  private HdBattleBody bodyFor(final int charId) throws Exception {
    final BattleCharacters.Entry character = BattleCharacters.byCharId(charId);
    if(character == null) {
      return null;
    }
    final ImportedBattlePackage pkg = this.imported.get(charId);
    if(pkg != null) {
      try {
        final HdBattleBody body = pkg.body(character.weaponProperty() == null ? null : dirOrNull(character.weaponProperty()));
        LOGGER.info("Battle HD: character {} replaced by imported package {}", charId, pkg.packageId);
        return body;
      } catch(final Exception e) {
        LOGGER.error("Battle HD: imported {} package load failed; using the built-in HD body", character.displayName(), e);
      }
    }
    return productionBody(charId);
  }

  private static HdBattleBody productionBody(final int charId) throws Exception {
    final BattleCharacters.Entry character = BattleCharacters.byCharId(charId);
    final String assets = System.getProperty(character.bodyProperty());
    if(assets == null) {
      return null;
    }
    final Path body = Path.of(assets);
    final Path weapon = character.weaponProperty() == null ? null : dirOrNull(character.weaponProperty());
    if(charId == 0) {
      // The built-in V3 Dart is a source-rig bind (version 3). A version 2 bind is the earlier V2 role skin, still honoured for development launches.
      if(!isSourceRigBind(body)) {
        return new DartBattleHdModel(body, weapon);
      }
      return new RigBattleHdModel(body, weapon, character.displayName(), legend.game.submap.dartfield.DartV3Field.SOURCE_SHA, character.nativeParts(), charId, character.propPart(),
        character.rightHandPart(), character.leftHandPart(), false);
    }
    if(character.isBow()) {
      return new RigBowBattleHdModel(body, weapon, character.displayName(), charId == 2 ? RigBowBattleHdModel.SHANA_SHA : RigBowBattleHdModel.MIRANDA_SHA, character.nativeParts(), charId);
    }
    final String source = switch(charId) {
      case 1 -> RigBattleHdModel.LAVITZ_SHA;
      case 3 -> RigBattleHdModel.ROSE_SHA;
      case 4 -> RigBattleHdModel.HASCHEL_SHA;
      case 5 -> RigBattleHdModel.ALBERT_SHA;
      case 6 -> RigBattleHdModel.MERU_SHA;
      case 7 -> RigBattleHdModel.KONGOL_SHA;
      default -> throw new IllegalStateException("No built-in battle body for character " + charId);
    };
    // Haschel fights bare-handed: no prop, both HD hands curled into fists.
    return new RigBattleHdModel(body, weapon, character.displayName(), source, character.nativeParts(), charId, character.propPart(),
      character.rightHandPart(), character.leftHandPart(), character.weapon() == BattleCharacters.Weapon.FISTS);
  }

  /** A source-rig bind (version 3) is drawn by {@link RigBattleHdModel}. An unreadable bind throws, leaving the native model. */
  static boolean isSourceRigBind(final Path body) throws java.io.IOException {
    final var bind = com.google.gson.JsonParser.parseString(Files.readString(body.resolve("bind.json"))).getAsJsonObject();
    return bind.has("version") && bind.get("version").getAsInt() == 3;
  }

  private static boolean enemyHdConfigured() {
    return ENEMIES.stream().anyMatch(EnemyHd::configured);
  }

  @EventListener public void loaded(final CombatantModelLoadedEvent event) {
    if(event.combatant.charSlot_19c < 0) {
      if(enemyHdConfigured()) {
        this.loadEnemy(event);
      }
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
      final HdBattleBody body = this.bodyFor(charId);
      if(body == null) {
        return;
      }
      this.entries.put(index, new Entry(player, body, charId, null));
      CREATED[charId]++;
    } catch(final Throwable e) {
      LOGGER.error("Battle HD load failed for character {}; retaining the native model", charId, e);
    }
  }

  private void loadEnemy(final CombatantModelLoadedEvent event) {
    for(int slot = 0; slot < battleState_8006e398.getMonsterCount(); slot++) {
      final var state = battleState_8006e398.monsterBents_e50[slot];
      final var owner = state.innerStruct_00;
      if(owner.model_148 != event.model || owner.combatant_144 != event.combatant) {
        continue;
      }
      this.remove(state.index);
      final EnemyHd enemy = enemy(owner.charId_272);
      if(enemy == null || !enemy.configured() || event.combatant._1a4 >= 0 || event.combatant.mrg_00 == null) {
        return;
      }
      final String label = enemy.label();
      try {
        final var nativeModel = DevelopmentAssetSource.fieldPath("SECT", "DRGN0.BIN", enemy.archive(), "32");
        // The native loader can rewrite packet metadata in memory. Verify the canonical archive bytes here
        // and verify the currently drawn vertex layout via the body's matches() check.
        if(!enemy.nativeSha().equals(HdBattleFiles.hash(nativeModel))) {
          LOGGER.warn("Battle HD: the {} archive model differs from the retail identity; native model kept", label);
          return;
        }
        final HdBattleBody body = enemy.factory().create();
        if(body == null) {
          LOGGER.warn("Battle HD: the {} payload is not configured completely; native model kept", label);
          return;
        }
        this.entries.put(state.index, new Entry(owner, body, -1, label));
        enemyStats(label)[0]++;
        LOGGER.info("Battle HD: matched {} native archive model, script {}", label, state.index);
      } catch(final Throwable error) {
        LOGGER.error("Battle HD load failed for {}; retaining the native model", label, error);
      }
      return;
    }
  }

  @EventListener public void lifecycle(final ScriptLifecycleEvent event) {
    final Entry entry = this.entries.get(event.scriptIndex);
    if(entry == null) {
      return;
    }
    final var model = entry.owner.model_148;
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
            LOGGER.warn("Battle HD: the native model of {} does not match the payload fingerprint; native model kept", entry.owner);
          }
        }
        final long propBits = entry.body.propMask();
        final boolean dragoon = entry.owner instanceof PlayerBattleEntity player && player.isDragoon();
        final int unavailable = FLAG_MONSTER_SUB_PART | FLAG_HIDE | FLAG_1 | (entry.charId < 0 ? FLAG_CHILD_SCRIPT | FLAG_RENDERER_NOT_SET : 0);
        entry.replacing = entry.valid && state != null && state.innerStruct_00 == entry.owner && !state.hasAnyFlag(unavailable)
          && !dragoon && ((model.partInvisible_f4 & ~propBits) == 0
            || entry.body instanceof UrobolusBattleHdModel uro && uro.supportsCove(model.partInvisible_f4));
        if(entry.charId >= 0 && entry.valid && !entry.replacing) {
          NATIVE_FALLBACK[entry.charId]++;
          FALLBACK_PART_BITS[entry.charId] |= model.partInvisible_f4 & ~propBits;
          if(state == null || state.innerStruct_00 != entry.owner) {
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
            if(dragoon) {
              FALLBACK_STATE[entry.charId][4]++;
            }
          }
        }
        if(entry.replacing) {
          try {
            entry.body.prepareNativeParts(entry.owner);
          } catch(final RuntimeException error) {
            entry.body.clearNativeParts(entry.owner);
            entry.valid = false;
            entry.replacing = false;
            LOGGER.error("Battle HD parts could not be prepared for {}; native model kept", entry.owner, error);
            return;
          }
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
          entry.body.clearNativeParts(entry.owner);
          try {
            final long t0 = System.nanoTime();
            entry.body.queue(model, entry.owner.useScissor, entry.owner.scissor, entry.propVisible);
            if(entry.charId >= 0) {
              QUEUE_NANOS[entry.charId][(int)(QUEUE_SAMPLES[entry.charId]++ & 4095)] = System.nanoTime() - t0;
              QUEUED[entry.charId]++;
            } else {
              entry.enemyBodyDraws++;
              enemyStats(entry.label)[2]++;
              entry.enemyPropDraws += entry.body.hasProp() ? (entry.propVisible ? 1 : 0)
                : Long.bitCount(entry.body.propMask() & ~entry.savedVisibility);
            }
          } catch(final Throwable e) {
            // Fail safe: never take the battle down; the native model is drawn from the next frame.
            entry.valid = false;
            LOGGER.error("Battle HD draw failed for {}; native model restored", entry.owner, e);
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
        old.owner.model_148.partInvisible_f4 = old.savedVisibility;
        old.body.clearNativeParts(old.owner);
      }
      old.body.delete();
      if(old.charId >= 0) {
        DELETED[old.charId]++;
      } else {
        enemyStats(old.label)[1]++;
        LOGGER.info("Battle HD: released {}, script {}, body draws {}, weapon draws {}", old.enemyName(), index, old.enemyBodyDraws, old.enemyPropDraws);
      }
    }
  }

  @EventListener public void ended(final BattleEndedEvent event) {
    for(final int index : this.entries.keySet().toArray(Integer[]::new)) {
      this.remove(index);
    }
  }
}
