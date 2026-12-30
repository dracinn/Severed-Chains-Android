package legend.game.android;

import legend.game.combat.bent.MonsterBattleEntity;
import legend.turnorder.TurnOrder;

import java.util.List;
import java.util.function.Predicate;

/** Copies the built-in mod's ordered list on the game thread, including repeated and interrupt turns. */
public final class BuiltInTurnMirror {
  private BuiltInTurnMirror() {}

  public static void capture(final List<TurnOrder> forecast, final Predicate<TurnOrder> targeted) {
    final PartyDashboard.Turn[] turns = new PartyDashboard.Turn[forecast.size()];
    for(int i = 0; i < turns.length; i++) {
      final TurnOrder turn = forecast.get(i);
      final boolean enemy = turn.bent instanceof MonsterBattleEntity;
      final String name = turn.bent.getName();
      turns[i] = new PartyDashboard.Turn(name == null || name.isEmpty() ? (enemy ? "Enemy" : "Ally") : name,
        enemy, null, turn.interrupt, targeted.test(turn));
    }
    PartyFeed.builtInTurns(turns);
  }
}
