package legend.game.combat.trellis;

import legend.game.combat.bent.PlayerBattleEntity;
import legend.game.modding.events.battle.CombatantModelLoadedEvent;
import legend.game.modding.events.battle.BattleEndedEvent;
import legend.game.scripting.ScriptLifecycleEvent;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import static legend.core.GameEngine.EVENTS;
import static legend.core.GameEngine.SCRIPTS;
import static legend.game.combat.bent.BattleEntity27c.*;

/** Uses the baseline's existing mod events; no combat renderer modification.
 * Attachment pattern verified against the officially linked Legend of Tides mod.
 */
@Mod(id = "dart_trellis_probe", version = "^3.0.0")
public final class TrellisDartMod {
  private static final class Entry {
    final PlayerBattleEntity player;
    final TrellisBattleModel mesh;
    long savedVisibility;
    boolean replacing;
    Entry(PlayerBattleEntity player, TrellisBattleModel mesh) { this.player=player;this.mesh=mesh; }
  }
  private final Map<Integer, Entry> entries = new HashMap<>();
  public static volatile long eventRenderedFrames;
  public TrellisDartMod() {
    if(legacyActive()) EVENTS.register(this);
  }

  /** BB-1B ownership: production Battle HD owns Dart whenever -Ddart.battle.hdAssets is present (an invalid payload then leaves the native model). Decided from properties only, so independent of registration order. */
  public static boolean legacyActive() {
    if(System.getProperty("dart.trellis.assetDir") == null) return false;
    if(System.getProperty("dart.battle.hdAssets") != null) {
      org.apache.logging.log4j.LogManager.getLogger(TrellisDartMod.class).warn("Legacy TRELLIS Dart probe suppressed: production Battle HD configuration owns Dart");
      return false;
    }
    return true;
  }

  @EventListener public void loaded(CombatantModelLoadedEvent event) {
    if(event.combatant.charSlot_19c < 0) return;
    final int index=6+event.combatant.charSlot_19c;
    remove(index);
    final var player=SCRIPTS.getObject(index, PlayerBattleEntity.class);
    if(player==null || player.charId_272!=0 || event.combatant.isDragoon()) return;
    try {
      entries.put(index,new Entry(player,new TrellisBattleModel(Path.of(System.getProperty("dart.trellis.assetDir")))));
    } catch(Exception e) {
      org.apache.logging.log4j.LogManager.getLogger(TrellisDartMod.class).error("TRELLIS load failed; retaining original Dart",e);
    }
  }

  @EventListener public void lifecycle(ScriptLifecycleEvent event) {
    final Entry entry=entries.get(event.scriptIndex);
    if(entry==null) return;
    final var model=entry.player.model_148;
    switch(event.getLifecycle()) {
      case PRE_RENDER_CALLBACK -> {
        final var state=SCRIPTS.getState(event.scriptIndex);
        // Preserve scripted visibility effects until a per-part/skin mapping exists.
        entry.replacing=state!=null && !state.hasAnyFlag(FLAG_MONSTER_SUB_PART|FLAG_HIDE|FLAG_1)
          && !entry.player.combatant_144.isDragoon() && model.partInvisible_f4==0;
        if(entry.replacing) {
          entry.savedVisibility=model.partInvisible_f4;
          model.partInvisible_f4=Boolean.getBoolean("dart.trellis.skin")?~(1L<<14):-1L; // Retain original sword for skinned derivative.
        }
      }
      case POST_RENDER_CALLBACK -> {
        if(entry.replacing) {
          model.partInvisible_f4=entry.savedVisibility;
          entry.replacing=false;
          entry.mesh.queue(model,entry.player.useScissor,entry.player.scissor);
          eventRenderedFrames++;
        }
      }
      case PRE_DEALLOCATE -> remove(event.scriptIndex);
      default -> { }
    }
  }
  private void remove(int index) {
    Entry old=entries.remove(index);
    if(old!=null) {
      if(old.replacing) old.player.model_148.partInvisible_f4=old.savedVisibility;
      old.mesh.delete();
    }
  }
  @EventListener public void ended(BattleEndedEvent event) {
    for(int index:entries.keySet().toArray(Integer[]::new)) remove(index);
  }
}
