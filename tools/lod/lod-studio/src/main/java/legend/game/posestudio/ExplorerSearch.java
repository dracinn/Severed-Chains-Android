package legend.game.posestudio;

import legend.game.posestudio.ExplorerIndex.Entry;
import legend.game.posestudio.ExplorerIndex.Kind;
import legend.game.posestudio.ExplorerIndex.Label;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Phase 13: search and filters over the index. Plain words match anywhere in the visible names and the technical identifiers (case-insensitive); a number matches a whole number (a cut number, a
 * file id, a slot) so "581" finds cut 581 and not cut 1581. Every word must match. The result also carries the ancestors of the matches so the tree can show them.
 */
public final class ExplorerSearch {
  /** {@code disc} 0 = any; {@code domain} "" = any, "field" or "battle"; {@code character} "" = any (a character key). */
  public record Filters(int disc, String domain, String character, boolean supportedOnly) {
    public static final Filters NONE = new Filters(0, "", "", false);

    public boolean none() {
      return this.disc == 0 && this.domain.isEmpty() && this.character.isEmpty() && !this.supportedOnly;
    }
  }

  public record Result(List<Entry> matches, Set<String> visible, String query, Filters filters) { }

  /** Null means unset. A negative value represents invalid input and matches nothing. */
  public record Identifiers(Integer cut, Integer animationFile, Integer slot) {
    public static final Identifiers NONE = new Identifiers(null, null, null);

    boolean invalid() {
      return negative(this.cut) || negative(this.animationFile) || negative(this.slot);
    }

    private static boolean negative(final Integer value) {
      return value != null && value < 0;
    }

    boolean matches(final Entry entry) {
      return (this.cut == null || this.cut == entry.cut())
        && (this.animationFile == null || containsNumber(entry.attr("drgn0_file"), this.animationFile)
        || containsNumber(entry.attr("drgn_dir"), this.animationFile))
        && (this.slot == null || containsNumber(entry.attr("slot"), this.slot) || containsNumber(entry.attr("slots"), this.slot));
    }
  }

  private static final String[] SEARCH_ATTRS = {"fingerprint8", "native_sha256", "animation_name", "drgn0_file", "drgn_dir", "slots", "addition_id", "location_community", "community_object_name",
    "community_location", "model_file", "source_files", "rigSpec", "asset_id", "package_id", "model_id", "stage_id", "slot", "model_index", "archive", "bank"};

  private ExplorerSearch() { }

  public static Result search(final ExplorerIndex idx, final String query, final Filters f) {
    return search(idx, query, f, Identifiers.NONE);
  }

  public static Result search(final ExplorerIndex idx, final String query, final Filters f, final Identifiers ids) {
    final String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
    final List<String> tokens = new ArrayList<>();
    for(final String t : q.split("\\s+")) {
      if(!t.isEmpty()) {
        tokens.add(t);
      }
    }
    final List<Entry> matches = new ArrayList<>();
    if(tokens.isEmpty() && f.none() && ids.equals(Identifiers.NONE)) {
      return new Result(matches, null, q, f);   // null visible = everything (no filtering)
    }
    for(final Entry e : idx.entries) {
      if(e.kind() == Kind.GROUP || e.kind() == Kind.DISC) {
        continue;
      }
      if(ids.invalid() || !ids.matches(e) || !passes(e, f)) {
        continue;
      }
      if(tokens.isEmpty() || matches(e, tokens)) {
        matches.add(e);
      }
    }
    final Set<String> visible = new HashSet<>();
    for(final Entry e : matches) {
      Entry cur = e;
      while(cur != null && visible.add(cur.id())) {
        cur = cur.parent() == null ? null : idx.get(cur.parent());
      }
    }
    return new Result(matches, visible, q, f);
  }

  static boolean passes(final Entry e, final Filters f) {
    if(f.disc() != 0 && e.disc() != f.disc()) {
      return false;
    }
    if(!f.domain().isEmpty() && !f.domain().equals(e.domain())) {
      return false;
    }
    if(!f.character().isEmpty() && !f.character().equalsIgnoreCase(e.character())) {
      return false;
    }
    return !f.supportedOnly() || e.has(Label.SUPPORTED);
  }

  static String haystack(final Entry e) {
    final StringBuilder b = new StringBuilder();
    b.append(e.title()).append(' ').append(e.subtitle()).append(' ').append(e.character()).append(' ').append(e.kind().label).append(' ').append(e.domain());
    if(e.cut() >= 0) {
      b.append(" cut ").append(e.cut());
    }
    if(e.disc() > 0) {
      b.append(" disc ").append(e.disc());
    }
    for(final String k : SEARCH_ATTRS) {
      final String v = e.attrs().get(k);
      if(v != null) {
        b.append(' ').append(v);
      }
    }
    return b.toString().toLowerCase(Locale.ROOT);
  }

  static boolean matches(final Entry e, final List<String> tokens) {
    final String h = haystack(e);
    final Set<String> words = new HashSet<>(List.of(h.split("[^a-z0-9]+")));
    for(final String t : tokens) {
      final boolean numeric = t.chars().allMatch(Character::isDigit);
      final boolean ok = numeric ? words.contains(t) || e.cut() == parse(t) : h.contains(t);
      if(!ok) {
        return false;
      }
    }
    return true;
  }

  private static int parse(final String s) {
    try {
      return Integer.parseInt(s);
    } catch(final NumberFormatException ex) {
      return Integer.MIN_VALUE;
    }
  }

  private static boolean containsNumber(final String text, final int number) {
    for(final String token : text.split("[^a-zA-Z0-9]+")) {
      if(parse(token) == number) {
        return true;
      }
    }
    return false;
  }
}
