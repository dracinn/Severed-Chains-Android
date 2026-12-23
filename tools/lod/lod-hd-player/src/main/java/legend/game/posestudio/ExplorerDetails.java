package legend.game.posestudio;

import legend.game.posestudio.ExplorerIndex.Entry;
import legend.game.posestudio.ExplorerIndex.Kind;
import legend.game.posestudio.ExplorerIndex.Label;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Phase 13: what the detail panel says about one entry, per experience mode. One inventory, three levels of words: Beginner gets names, availability and plain explanations; Intermediate adds the
 * identifiers (disc, cut, scene, model, animation); Advanced adds exact paths, archive and file ids, fingerprints and the provenance of every source. No data is hidden in a way that changes the
 * entry itself; only the wording and the amount differ.
 */
public final class ExplorerDetails {
  public record Details(String title, String kindLine, List<String> chips, String summary, List<String[]> facts, String technical) { }

  private record Fact(String key, String label, ExperienceMode min) { }

  private static final ExperienceMode B = ExperienceMode.BEGINNER, I = ExperienceMode.INTERMEDIATE;

  private static final List<Fact> FACTS = List.of(
    new Fact("location_community", "Location (community name)", B), new Fact("disc", "Disc", I), new Fact("cut", "Cut number", I), new Fact("model_count", "Models in this scene", B),
    new Fact("unavailable_reason", "Why it cannot be opened or played", B), new Fact("rigSpec", "HD rig in the workspace", B), new Fact("form", "Form", B), new Fact("animation_name", "Animation name (community)", B),
    new Fact("original_character", "Replaces (battle)", B), new Fact("calibrated", "Calibrated", I), new Fact("host_cut_count", "Used in this many cuts", B), new Fact("host_cuts", "Cut numbers", I),
    new Fact("discs", "Discs", I), new Fact("character_key", "Character key", I), new Fact("fingerprint8", "Model fingerprint (first 8)", I), new Fact("model_index", "Model index in its bank", I),
    new Fact("loaded_as", "Loaded as", I), new Fact("identity_source", "How the name is known", I), new Fact("community_object_name", "Community object name", I),
    new Fact("animation_files", "Original animation files", I), new Fact("drgn0_file", "Animation file (DRGN0)", I), new Fact("slots", "Animation slots in that file", I), new Fact("slot", "Slot", I),
    new Fact("battle_clip_type", "Clip type", I), new Fact("addition_id", "Addition id", I), new Fact("total_frames", "Frames", I), new Fact("stage_id", "Battle stage number", I),
    new Fact("model_id", "Model file id", I), new Fact("scene_files", "Scene variants and file availability", B),
    new Fact("bank", "Scene model bank", B), new Fact("asset_id", "Imported id", I), new Fact("replaces", "Replaces (battle)", I));

  private ExplorerDetails() { }

  public static String labelText(final Label l) {
    return l.text;
  }

  public static Details describe(final Entry e, final ExplorerIndex idx, final ExperienceMode mode) {
    final List<String> chips = new ArrayList<>();
    for(final Label l : e.labels()) {
      chips.add(l.text);
    }
    final List<String[]> facts = new ArrayList<>();
    final java.util.Set<String> shown = new java.util.HashSet<>();
    for(final Fact f : FACTS) {
      final String v = e.attr(f.key());
      if(!v.isEmpty() && mode.atLeast(f.min()) && !(f.key().equals("replaces") && !e.attr("original_character").isEmpty())) {
        facts.add(new String[]{f.label(), v});
        shown.add(f.key());
      }
    }
    return new Details(e.title(), e.kind().label + (e.disc() > 0 ? " · disc " + e.disc() : ""), chips, summary(e, idx), facts, mode == ExperienceMode.ADVANCED ? technical(e, idx, shown) : "");
  }

  /** The plain-language paragraph, always shown. */
  static String summary(final Entry e, final ExplorerIndex idx) {
    final StringBuilder b = new StringBuilder();
    switch(e.kind()) {
      case FIELD_CUT -> {
        b.append("Static references for cut ").append(e.cut()).append(" on disc ").append(e.disc())
          .append(". Scene files and model banks describe available variants. Active story state, animation and model visibility depend on gameplay. ");
        if(e.attr("location_community").equals("unknown")) {
          b.append("Location name unknown. ");
        }
        if(e.has(Label.MISSING)) {
          b.append(e.attr("unavailable_reason"));
        }
      }
      case FIELD_ACTOR -> b.append(ExplorerOpen.STATIC_ACTOR_NOTE).append(' ').append(!e.attr("identity_source").isEmpty() ? "The name is " + nameBasis(e.attr("identity_source")) + ". " : "")
        .append(e.attr("rigDir").isEmpty() ? "LOD Character Studio has no HD rig for it: it is listed so you can see where the original is used." : "LOD Character Studio has an existing HD rig for it and can open it.");
      case FIELD_MODEL -> b.append("One variant of a field model. ")
        .append(e.attr("name_source").isEmpty() || e.attr("name_source").equals("none")
          ? e.title().endsWith("(community name)") ? "Community name, unverified. " : "Name unknown. "
          : "Name verified by this project. ")
        .append(e.attr("rigDir").isEmpty() ? "LOD Character Studio has no HD rig for this variant." : "LOD Character Studio has an HD rig for exactly this variant.");
      case CHARACTER -> b.append("A character with every model variant the inventory knows: field models (scenes), battle models (fights) and imported versions. They are separate files and are not interchangeable.");
      case BATTLE_MODEL -> b.append(e.has(Label.SUPPORTED) ? "The battle model of this character. LOD Character Studio has an HD battle rig for it." : "A battle model listed for completeness. " + e.attr("unsupported_reason"));
      case BATTLE_ANIM -> b.append("An animation of the battle model (the name comes from the community database and is unverified). ").append(e.attr("unavailable_reason"));
      case BATTLE_CLIP -> b.append("An animation already exported for LOD Character Studio from the original game files. Opening it shows the original motion on the HD rig, where you can use the usual pose and correction tools.");
      case IMPORTED -> b.append("A character you imported into the Studio. It is Studio-only: it is not part of the game. ").append(e.attr("unavailable_reason"));
      case PACKAGE -> b.append("A development package built from an imported character, for the development game only. ").append(e.attr("unavailable_reason"));
      case ENEMY, STAGE -> b.append("Listed for browsing only. ").append(e.attr("unavailable_reason"));
      case WEAPON -> b.append("A weapon prop with its hand attachment points; it is used together with a character.");
      default -> b.append(e.subtitle());
    }
    return b.toString().trim();
  }

  private static String nameBasis(final String idSource) {
    if(idSource.startsWith("verified")) {
      return "verified by this project";
    }
    if(idSource.startsWith("community")) {
      return "from the community database and not verified";
    }
    return "unknown";
  }

  private static String technical(final Entry e, final ExplorerIndex idx, final java.util.Set<String> shown) {
    final StringBuilder b = new StringBuilder();
    b.append("id: ").append(e.id()).append('\n');
    b.append("kind: ").append(e.kind()).append("   domain: ").append(e.domain().isEmpty() ? "-" : e.domain()).append("   disc: ").append(e.disc()).append("   cut: ").append(e.cut()).append('\n');
    b.append("labels: ").append(e.labels()).append('\n');
    final Map<String, String> rest = new TreeMap<>(e.attrs());
    rest.keySet().removeAll(shown);
    rest.remove("order");
    for(final Map.Entry<String, String> a : rest.entrySet()) {
      b.append(a.getKey()).append(": ").append(a.getValue()).append('\n');
    }
    b.append("provenance:\n");
    for(final String sid : e.sources()) {
      idx.sources.stream().filter(s -> s.id().equals(sid)).findFirst().ifPresentOrElse(
        s -> b.append("  ").append(s.id()).append("  ").append(s.path()).append("  [").append(s.kind()).append(", ").append(s.records()).append(" records, ").append(s.size()).append(" bytes").append(s.sha256().isEmpty() ? "" : ", sha256 " + s.sha256()).append("]\n"),
        () -> b.append("  ").append(sid).append("  (not recorded in this index)\n"));
    }
    return b.toString();
  }

  /** The text of a tree row: the name plus the smallest identifier that tells equally named rows apart (several variants and several copies of a model share a name). */
  public static String treeLabel(final Entry e) {
    return switch(e.kind()) {
      case FIELD_CUT -> e.title() + "  ·  disc " + e.disc();
      case FIELD_ACTOR -> e.title() + "  ·  bank " + e.attr("bank") + " · model " + e.attr("model_index");
      case FIELD_MODEL -> e.title() + "  ·  " + e.attr("fingerprint8") + "  ·  " + e.attr("host_cut_count") + " cuts";
      default -> e.title();
    };
  }

  /** One-line reading of the labels for lists ("Supported", "Discovery only", ...). */
  public static String badge(final Entry e) {
    if(e.has(Label.MISSING)) {
      return "unavailable";
    }
    if(e.has(Label.SUPPORTED)) {
      return "openable";
    }
    if(e.has(Label.DISCOVERY)) {
      return "discovery only";
    }
    return "";
  }

  static boolean isLeafKind(final Kind k) {
    return k == Kind.FIELD_ACTOR || k == Kind.BATTLE_CLIP;
  }
}
