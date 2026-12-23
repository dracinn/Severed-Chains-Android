package legend.game.npc;

import java.util.List;

public final class NpcResolver {
  private NpcResolver() { }

  public enum Outcome { INELIGIBLE, NO_MATCH, CONFLICT, USE_DEFAULT, DRY_RUN_MATCH, HD_SUBMITTED }
  public record Decision(Outcome outcome, List<String> matching, String winner, String packageId) {
    public Decision { matching = List.copyOf(matching); }
  }

  public static Decision resolve(final NpcTargetSnapshot target, final List<NpcRule> rules) {
    if(!target.eligible()) return new Decision(Outcome.INELIGIBLE, List.of(), null, null);
    final var matching = rules.stream().filter(rule -> rule.matches(target)).toList();
    if(matching.isEmpty()) return new Decision(Outcome.NO_MATCH, List.of(), null, null);
    final var highest = matching.stream().map(NpcRule::scope).max(Enum::compareTo).orElseThrow();
    final var peers = matching.stream().filter(rule -> rule.scope() == highest).toList();
    final var candidates = peers.stream().filter(rule -> peers.stream().noneMatch(other ->
      other.qualifiers().size() > rule.qualifiers().size() && other.qualifiers().entrySet().containsAll(rule.qualifiers().entrySet()))).toList();
    final var ids = matching.stream().map(NpcRule::id).sorted().toList();
    if(candidates.size() != 1) return new Decision(Outcome.CONFLICT, ids, null, null);
    final var winner = candidates.getFirst();
    return new Decision(winner.packageId() == null ? Outcome.USE_DEFAULT : Outcome.DRY_RUN_MATCH, ids, winner.id(), winner.packageId());
  }
}
