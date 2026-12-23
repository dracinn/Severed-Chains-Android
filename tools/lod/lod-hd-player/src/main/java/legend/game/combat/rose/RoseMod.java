package legend.game.combat.rose;

import legend.game.combat.bent.PlayerBattleEntity;
import legend.game.modding.events.battle.*;
import legend.game.scripting.ScriptLifecycleEvent;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;
import java.nio.file.Path;
import java.util.*;
import static legend.core.GameEngine.*;
import static legend.game.combat.bent.BattleEntity27c.*;

/** Opt-in Rose replacement through existing lifecycle events; native sword preserved. */
@Mod(id="rose_hd_probe",version="^3.0.0")
public final class RoseMod {
  public static final long EQUIPMENT_MASK=1L<<18;
  private static final class Entry {
    final PlayerBattleEntity player;final RoseBattleModel mesh;long savedVisibility;boolean replacing;
    Entry(PlayerBattleEntity p,RoseBattleModel m){player=p;mesh=m;}
  }
  private final Map<Integer,Entry> entries=new HashMap<>();
  public static volatile long queuedFrames,modelsCreated,modelsDeleted;
  public static volatile long loadEvents;
  public static volatile String renderStatus="No Rose render callback";
  public RoseMod(){if(legacyActive())EVENTS.register(this);}
  /** BB-1B ownership: production Battle HD owns Rose whenever -Drose.battle.hdAssets is present, or when -Dimported.battle.package verifies (same integrity check as Battle HD) and replaces Rose. */
  public static boolean legacyActive() {
    if(System.getProperty("rose.assetDir")==null)return false;
    boolean owned=System.getProperty("rose.battle.hdAssets")!=null
      ||legend.game.release.ReleaseRuntime.battleReplacements().stream().anyMatch(r->"rose".equals(r.character()));
    final String imported=System.getProperty("imported.battle.package");
    if(!owned&&imported!=null&&!imported.isBlank()) {
      try {owned="rose".equals(legend.game.combat.hd.ImportedBattlePackageIntegrity.verify(Path.of(imported)).character());}
      catch(java.io.IOException|java.nio.file.InvalidPathException rejected) { /* Battle HD never loads a rejected package, so it owns nothing */ }
    }
    if(owned)org.apache.logging.log4j.LogManager.getLogger(RoseMod.class).warn("Legacy Rose probe suppressed: Battle HD configuration owns Rose");
    return !owned;
  }
  @EventListener public void loaded(CombatantModelLoadedEvent event) {
    loadEvents++;
    if(event.combatant.charSlot_19c<0)return;int index=6+event.combatant.charSlot_19c;remove(index);
    var player=SCRIPTS.getObject(index,PlayerBattleEntity.class);
    // CombatantStruct.isDragoon tests the low bit of the legacy character index;
    // normal Rose has ID 3. The player's actual form is stored in script flags.
    if(player==null||player.charId_272!=3||player.isDragoon())return;
    try {entries.put(index,new Entry(player,new RoseBattleModel(Path.of(System.getProperty("rose.assetDir")))));modelsCreated++;}
    catch(Exception e){org.apache.logging.log4j.LogManager.getLogger(RoseMod.class).error("HD Rose load failed; retaining native model",e);}
  }
  @EventListener public void lifecycle(ScriptLifecycleEvent event) {
    var entry=entries.get(event.scriptIndex);if(entry==null)return;var model=entry.player.model_148;
    switch(event.getLifecycle()) {
      case PRE_RENDER_CALLBACK -> {
        var state=SCRIPTS.getState(event.scriptIndex);
        renderStatus="parts="+model.modelParts_00.length+", mask="+Long.toHexString(model.partInvisible_f4)+", dragoon="+entry.player.isDragoon()+", hidden="+(state!=null&&state.hasAnyFlag(FLAG_MONSTER_SUB_PART|FLAG_HIDE|FLAG_1));
        entry.replacing=state!=null&&state.innerStruct_00==entry.player&&!state.hasAnyFlag(FLAG_MONSTER_SUB_PART|FLAG_HIDE|FLAG_1)
          &&!entry.player.isDragoon()&&model.modelParts_00.length==19&&(model.partInvisible_f4&~EQUIPMENT_MASK)==0;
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
