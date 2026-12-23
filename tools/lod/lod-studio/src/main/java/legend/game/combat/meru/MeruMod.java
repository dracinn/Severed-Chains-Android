package legend.game.combat.meru;

import legend.game.combat.bent.PlayerBattleEntity;
import legend.game.modding.events.battle.*;
import legend.game.scripting.ScriptLifecycleEvent;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;
import java.nio.file.Path;
import java.util.*;
import static legend.core.GameEngine.*;
import static legend.game.combat.bent.BattleEntity27c.*;

/** Opt-in Meru replacement through existing lifecycle events; native hammer preserved. */
@Mod(id="meru_hd_probe",version="^3.0.0")
public final class MeruMod {
  public static final long EQUIPMENT_MASK=1L<<21;
  private static final class Entry {
    final PlayerBattleEntity player;final MeruBattleModel mesh;long savedVisibility;boolean replacing;
    Entry(PlayerBattleEntity p,MeruBattleModel m){player=p;mesh=m;}
  }
  private final Map<Integer,Entry> entries=new HashMap<>();
  public static volatile long queuedFrames,modelsCreated,modelsDeleted;
  public static volatile long loadEvents;
  public static volatile String renderStatus="No Meru render callback";
  public MeruMod(){if(System.getProperty("meru.assetDir")!=null)EVENTS.register(this);}
  @EventListener public void loaded(CombatantModelLoadedEvent event) {
    loadEvents++;
    if(event.combatant.charSlot_19c<0)return;int index=6+event.combatant.charSlot_19c;remove(index);
    var player=SCRIPTS.getObject(index,PlayerBattleEntity.class);
    // Use the actual player form flags when selecting normal Meru;
    // normal Meru has character ID 6.
    if(player==null||player.charId_272!=6||player.isDragoon())return;
    try {entries.put(index,new Entry(player,new MeruBattleModel(Path.of(System.getProperty("meru.assetDir")))));modelsCreated++;}
    catch(Exception e){org.apache.logging.log4j.LogManager.getLogger(MeruMod.class).error("HD Meru load failed; retaining native model",e);}
  }
  @EventListener public void lifecycle(ScriptLifecycleEvent event) {
    var entry=entries.get(event.scriptIndex);if(entry==null)return;var model=entry.player.model_148;
    switch(event.getLifecycle()) {
      case PRE_RENDER_CALLBACK -> {
        var state=SCRIPTS.getState(event.scriptIndex);
        renderStatus="parts="+model.modelParts_00.length+", mask="+Long.toHexString(model.partInvisible_f4)+", dragoon="+entry.player.isDragoon()+", hidden="+(state!=null&&state.hasAnyFlag(FLAG_MONSTER_SUB_PART|FLAG_HIDE|FLAG_1));
        entry.replacing=state!=null&&state.innerStruct_00==entry.player&&!state.hasAnyFlag(FLAG_MONSTER_SUB_PART|FLAG_HIDE|FLAG_1)
          &&!entry.player.isDragoon()&&model.modelParts_00.length==22&&(model.partInvisible_f4&~EQUIPMENT_MASK)==0;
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
