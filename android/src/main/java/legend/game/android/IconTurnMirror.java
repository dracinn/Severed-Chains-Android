package legend.game.android;

import legend.game.combat.bent.BattleEntity27c;
import legend.game.combat.bent.MonsterBattleEntity;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;

/** Owned by the staged Icon Turn Order instance. Never retains combatants or GL resources. */
public final class IconTurnMirror {
  private final HashMap<Integer, String> icons = new HashMap<>();
  private final HashMap<Integer, PartyDashboard.Turn> entries = new HashMap<>();
  private final ArrayList<PartyDashboard.Turn> turns = new ArrayList<>();
  private boolean collecting;
  private boolean drawPrimary;

  public void art(final int index, final Path path) {
    this.entries.remove(index);
    this.icons.put(index, path.getParent().getFileName() + "/" + path.getFileName());
  }

  public void begin() {
    this.turns.clear();
    this.collecting = PartyFeed.connected();
    this.drawPrimary = !PartyFeed.showingTurns();
  }

  public boolean drawPrimary() {
    return this.drawPrimary;
  }

  public void add(final int index, final BattleEntity27c entity) {
    if(!this.collecting) return;
    PartyDashboard.Turn entry = this.entries.get(index);
    if(entry == null) {
      final boolean enemy = entity instanceof MonsterBattleEntity;
      String name = null;
      try {
        name = entity.getName();
      } catch(final RuntimeException ignored) {
        // Enemy names may not be initialized when the mod first draws its texture.
      }
      if(name == null || name.isEmpty()) name = enemy ? "Enemy" : "Ally";
      entry = new PartyDashboard.Turn(name, enemy, this.icons.get(index), false, false);
      this.entries.put(index, entry);
    }
    this.turns.add(entry);
  }

  public void forced() {
    this.mark(true);
  }

  public void targeted() {
    this.mark(false);
  }

  private void mark(final boolean forced) {
    if(!this.collecting) return;
    final int index = this.turns.size() - 1;
    final PartyDashboard.Turn turn = this.turns.get(index);
    this.turns.set(index, new PartyDashboard.Turn(turn.name(), turn.enemy(), turn.icon(),
      forced || turn.forced(), !forced || turn.targeted()));
  }

  public void finish() {
    if(this.collecting) PartyFeed.iconTurns(this.turns.toArray(new PartyDashboard.Turn[0]));
  }
}
