package legend.game.npc;

import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** All scopes pin both appearance hashes. Optional qualifiers narrow a scope without a scoring heuristic. */
public record NpcRule(String id, Scope scope, String modelSha, String timSha, Map<Key, String> qualifiers,
                      String packageId, String packageSha) {
  private static final Pattern SHA = Pattern.compile("[0-9a-f]{64}");
  private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");

  public enum Scope {
    GLOBAL_APPEARANCE("Global appearance"), SCENE("Scene"), PLACED_ACTOR("Placed actor");
    private final String label;
    Scope(final String label) { this.label = label; }
    @Override public String toString() { return this.label; }
  }

  public enum Key { DISC, ARCHIVE_BANK, CHAPTER_BRANCH, CUT, SCENE, PLACEMENT_SCRIPT, PLACED_INDEX, MODEL_INDEX }

  public NpcRule {
    Objects.requireNonNull(scope);
    qualifiers = java.util.Collections.unmodifiableMap(new TreeMap<>(Map.copyOf(qualifiers)));
    if(!id(id) || !sha(modelSha) || !sha(timSha) || (packageId == null ? packageSha != null : !id(packageId) || !sha(packageSha))) {
      throw new IllegalArgumentException("Invalid NPC rule identity or package pin");
    }
    final var required = switch(scope) {
      case GLOBAL_APPEARANCE -> java.util.Set.<Key>of();
      case SCENE -> java.util.Set.of(Key.DISC, Key.ARCHIVE_BANK, Key.CHAPTER_BRANCH, Key.CUT);
      case PLACED_ACTOR -> java.util.Set.of(Key.DISC, Key.ARCHIVE_BANK, Key.CHAPTER_BRANCH, Key.CUT, Key.SCENE,
        Key.PLACED_INDEX, Key.PLACEMENT_SCRIPT, Key.MODEL_INDEX);
    };
    if(!qualifiers.keySet().containsAll(required) || scope == Scope.GLOBAL_APPEARANCE && !qualifiers.isEmpty()
      || scope == Scope.SCENE && qualifiers.containsKey(Key.PLACED_INDEX)) {
      throw new IllegalArgumentException("Qualifiers do not describe the selected NPC scope");
    }
    qualifiers.forEach((key, value) -> {
      final boolean valid = switch(key) {
        case DISC -> number(value, 1, 4);
        case ARCHIVE_BANK -> number(value, 5, 24578);
        case CHAPTER_BRANCH -> number(value, 0, 1);
        case CUT -> number(value, 0, 1023);
        case MODEL_INDEX -> number(value, 0, 19) && !"16".equals(value);
        case PLACED_INDEX -> number(value, 1, 19);
        case SCENE -> number(value, 0, 65535);
        case PLACEMENT_SCRIPT -> sha(value);
      };
      if(!valid) throw new IllegalArgumentException("Invalid NPC qualifier: " + key);
    });
  }

  static boolean sha(final String value) { return value != null && SHA.matcher(value).matches(); }
  public static boolean id(final String value) { return value != null && ID.matcher(value).matches(); }

  private static boolean number(final String value, final int min, final int max) {
    if(!value.matches("0|[1-9][0-9]{0,4}")) return false;
    final int parsed = Integer.parseInt(value);
    return parsed >= min && parsed <= max;
  }

  public static NpcRule forTarget(final String id, final Scope scope, final NpcTargetSnapshot target,
                                  final String packageId, final String packageSha) {
    if(!target.eligible()) throw new IllegalArgumentException("This actor does not have eligible retail NPC provenance");
    final var conditions = new TreeMap<Key, String>();
    if(scope != Scope.GLOBAL_APPEARANCE) {
      for(final Key key : new Key[]{Key.DISC, Key.ARCHIVE_BANK, Key.CHAPTER_BRANCH, Key.CUT, Key.SCENE,
        Key.MODEL_INDEX, Key.PLACEMENT_SCRIPT, Key.PLACED_INDEX}) {
        if((key == Key.PLACED_INDEX || key == Key.PLACEMENT_SCRIPT || key == Key.MODEL_INDEX) && scope != Scope.PLACED_ACTOR) continue;
        final String value = value(target, key);
        if(value != null) conditions.put(key, value);
      }
    }
    return new NpcRule(id, scope, target.model_sha256(), target.tim_sha256(), conditions, packageId, packageSha);
  }

  public boolean sameSelector(final NpcRule other) {
    return this.scope == other.scope && this.modelSha.equals(other.modelSha) && this.timSha.equals(other.timSha)
      && this.qualifiers.equals(other.qualifiers);
  }

  boolean matches(final NpcTargetSnapshot target) {
    return this.modelSha.equals(target.model_sha256()) && this.timSha.equals(target.tim_sha256())
      && this.qualifiers.entrySet().stream().allMatch(e -> e.getValue().equals(value(target, e.getKey())));
  }

  boolean overlapsIncomparably(final NpcRule other) {
    if(this.scope != other.scope || !this.modelSha.equals(other.modelSha) || !this.timSha.equals(other.timSha)) return false;
    for(final var entry : this.qualifiers.entrySet()) {
      final String value = other.qualifiers.get(entry.getKey());
      if(value != null && !entry.getValue().equals(value)) return false;
    }
    return this.qualifiers.keySet().equals(other.qualifiers.keySet())
      || !this.qualifiers.keySet().containsAll(other.qualifiers.keySet()) && !other.qualifiers.keySet().containsAll(this.qualifiers.keySet());
  }

  private static String value(final NpcTargetSnapshot t, final Key key) {
    return switch(key) {
      case DISC -> Integer.toString(t.disc());
      case ARCHIVE_BANK -> Integer.toString(t.archive_bank());
      case CHAPTER_BRANCH -> Integer.toString(t.chapter_branch());
      case CUT -> Integer.toString(t.cut());
      case SCENE -> Objects.toString(t.scene(), null);
      case PLACEMENT_SCRIPT -> t.placement_script_sha256();
      case PLACED_INDEX -> Objects.toString(t.sobjIndex_130(), null);
      case MODEL_INDEX -> Integer.toString(t.sobjIndex_12e());
    };
  }
}
