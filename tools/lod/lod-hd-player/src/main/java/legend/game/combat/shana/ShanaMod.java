package legend.game.combat.shana;

import legend.game.combat.bent.PlayerBattleEntity;
import legend.game.modding.events.battle.*;
import legend.game.scripting.ScriptLifecycleEvent;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;
import java.nio.file.Path;
import java.util.*;
import static legend.core.GameEngine.*;
import static legend.game.combat.bent.BattleEntity27c.*;

/** Opt-in Shana replacement through existing lifecycle events; native bow preserved. */
@Mod(id="shana_hd_probe",version="^3.0.0")
public final class ShanaMod {
  public static final long EQUIPMENT_MASK=(1L<<2)|(1L<<3)|(1L<<4);
  private static final class Entry {
    final PlayerBattleEntity player;final ShanaBattleModel mesh;long savedVisibility;boolean replacing;
    Entry(PlayerBattleEntity p,ShanaBattleModel m){player=p;mesh=m;}
  }
  private final Map<Integer,Entry> entries=new HashMap<>();
  public static volatile long queuedFrames,modelsCreated,modelsDeleted;
  public ShanaMod(){if(legacyActive())EVENTS.register(this);}
  /** BB-1B ownership: production Battle HD owns Shana whenever -Dshana.battle.hdAssets is present (an invalid payload then leaves the native model). */
  public static boolean legacyActive() {
    if(System.getProperty("shana.assetDir")==null)return false;
    if(System.getProperty("shana.battle.hdAssets")!=null) {
      org.apache.logging.log4j.LogManager.getLogger(ShanaMod.class).warn("Legacy Shana probe suppressed: production Battle HD configuration owns Shana");
      return false;
    }
    return true;
  }
  @EventListener public void loaded(CombatantModelLoadedEvent event) {
    if(event.combatant.charSlot_19c<0)return;int index=6+event.combatant.charSlot_19c;remove(index);
    var player=SCRIPTS.getObject(index,PlayerBattleEntity.class);
    if(player==null||player.charId_272!=2||event.combatant.isDragoon())return;
    try {entries.put(index,new Entry(player,new ShanaBattleModel(Path.of(System.getProperty("shana.assetDir")))));modelsCreated++;}
    catch(Exception e){org.apache.logging.log4j.LogManager.getLogger(ShanaMod.class).error("HD Shana load failed; retaining native model",e);}
  }
  @EventListener public void lifecycle(ScriptLifecycleEvent event) {
    var entry=entries.get(event.scriptIndex);if(entry==null)return;var model=entry.player.model_148;
    switch(event.getLifecycle()) {
      case PRE_RENDER_CALLBACK -> {
        var state=SCRIPTS.getState(event.scriptIndex);
        entry.replacing=state!=null&&state.innerStruct_00==entry.player&&!state.hasAnyFlag(FLAG_MONSTER_SUB_PART|FLAG_HIDE|FLAG_1)
          &&!entry.player.combatant_144.isDragoon()&&model.modelParts_00.length==20&&(model.partInvisible_f4&~EQUIPMENT_MASK)==0;
        if(entry.replacing){entry.savedVisibility=model.partInvisible_f4;model.partInvisible_f4|=~EQUIPMENT_MASK;}
      }
      case POST_RENDER_CALLBACK -> {
        if(entry.replacing){model.partInvisible_f4=entry.savedVisibility;entry.replacing=false;entry.mesh.queue(model,entry.player.useScissor,entry.player.scissor);queuedFrames++;}
      }
      case PRE_DEALLOCATE -> remove(event.scriptIndex);
      default -> { }
    }
  }
  private void remove(int index){var old=entries.remove(index);if(old!=null){if(old.replacing)old.player.model_148.partInvisible_f4=old.savedVisibility;old.mesh.delete();modelsDeleted++;}}
  @EventListener public void ended(BattleEndedEvent event){for(int i:entries.keySet().toArray(Integer[]::new))remove(i);}
}
