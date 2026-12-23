package legend.game.posestudio;

import legend.game.posestudio.CoverageModel.Row;
import legend.game.posestudio.CoverageStore.Status;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

final class CoverageReport {
  private static final String LIMITS = "Counts describe the selected records. Static references and runtime appearances have separate denominators. "
    + "Appearance counts include controlled, temporary and live contexts where listed. "
    + "Historical approval applies to its documented scope and checkpoint. A blank identity or date means unknown. "
    + "A compatible correction alone does not establish playback. Live submaps are outside coverage.";

  private CoverageReport() { }

  static String details(final Row row, final ExplorerIndex index, final ExperienceMode mode) {
    final var t = row.target();
    final StringBuilder out = new StringBuilder(t.title()).append('\n')
      .append(labels(row)).append('\n')
      .append(context(t.context())).append(" · ").append(t.scope().name().toLowerCase(Locale.ROOT)).append('\n');
    if(!row.gap().isBlank()) {
      out.append(row.gap()).append('\n');
    }
    if(t.disc() > 0) {
      out.append("Disc ").append(t.disc()).append(" · cut ").append(t.cut()).append('\n');
    }
    if(t.disc() > 0 || !t.scene().isBlank() || !t.actor().isBlank()) {
      out.append("Scene ").append(unknown(t.scene())).append(" · actor/model ").append(unknown(t.actor())).append('\n');
    }
    if(mode.atLeast(ExperienceMode.INTERMEDIATE) || !t.animation().isBlank()) {
      out.append("Variant: ").append(unknown(t.asset())).append(" · animation: ").append(unknown(t.animation())).append('\n');
    }
    if(mode.atLeast(ExperienceMode.ADVANCED)) {
      out.append("Target: ").append(t.id()).append("\nExplorer: ").append(unknown(t.entryId()))
        .append("\nNative identity: ").append(unknown(t.model())).append("\nCurrent local review fingerprint: ")
        .append(row.version().isBlank() && CoverageModel.eligible(row) ? "computed when recording a review" : unknown(row.version())).append('\n');
      if(row.entry() != null) {
        for(final var entry : new java.util.TreeMap<>(row.entry().attrs()).entrySet()) {
          if(!entry.getValue().isBlank()) {
            out.append(entry.getKey()).append(" = ").append(entry.getValue()).append('\n');
          }
        }
        discoverySources(row, index).forEach(s -> out.append("Discovery source: ").append(s.path())
          .append(" · SHA-256 ").append(unknown(s.sha256())).append('\n'));
      }
    }
    for(final var issue : row.issues()) {
      out.append("\n").append(issue).append('\n');
    }
    for(final var f : row.facts()) {
      out.append("\n").append(f.statuses().stream().map(Status::toString).collect(Collectors.joining(", ")))
        .append("\n").append(f.notes()).append("\nSource: ").append(f.source()).append('\n');
      if(mode.atLeast(ExperienceMode.INTERMEDIATE)) {
        out.append("Recorded date: ").append(unknown(f.date())).append('\n');
      }
      if(mode.atLeast(ExperienceMode.ADVANCED)) {
        out.append("Evidence ID: ").append(f.id()).append(" · checkpoint: ").append(unknown(f.checkpoint())).append('\n');
      }
    }
    for(final var r : row.reviews()) {
      final String identity = row.version().equals(r.version()) ? "matches current local payload" : "historical payload";
      final String recency = r.equals(row.reviews().getLast()) ? "" : " · superseded decision";
      out.append("\nHuman review: ").append(r.decision()).append(" · ").append(identity).append(recency)
        .append(" · ").append(r.date()).append('\n')
        .append(r.note()).append('\n');
      if(mode.atLeast(ExperienceMode.ADVANCED)) {
        out.append("Reviewed fingerprint: ").append(r.version()).append('\n');
      }
    }
    if(row.facts().isEmpty() && row.reviews().isEmpty()) {
      out.append("\nThe inventory is the only evidence recorded for this entry.");
    }
    return out.toString();
  }

  private static String unknown(final String value) {
    return value.isBlank() ? "unknown" : value;
  }

  private static String labels(final Row row) {
    return row.statuses().stream().map(Status::toString).collect(Collectors.joining(" · "));
  }

  private static String context(final CoverageStore.Context context) {
    return switch(context) {
      case PRODUCTION -> "Project asset";
      case CONTROLLED -> "Controlled game run";
      case TEMPORARY_PACKAGE -> "Temporary development package";
      case LIVE_UNKNOWN -> "Live battle, package unknown";
      case DISCOVERY -> "Discovery inventory";
      case UNRESOLVED -> "Unresolved project evidence";
    };
  }

  private record Group(String character, String domain, CoverageModel.Counts counts) { }

  private static List<Group> groups(final List<Row> rows) {
    final var groups = rows.stream().collect(Collectors.groupingBy(r ->
      r.target().domain() + "/" + (r.target().character().isBlank() ? "Unidentified" : r.target().character()),
      java.util.TreeMap::new, Collectors.toList()));
    return groups.entrySet().stream().map(e -> {
      final String[] key = e.getKey().split("/", 2);
      return new Group(key[1], key[0], CoverageModel.count(e.getValue()));
    }).toList();
  }

  private static List<Row> queue(final List<Row> rows) {
    return rows.stream().filter(r -> !r.gap().isBlank() || !r.issues().isEmpty())
      .sorted(Comparator.comparingInt(CoverageModel::priority).thenComparing(r -> r.target().id())).toList();
  }

  private static List<ExplorerIndex.Source> discoverySources(final Row row, final ExplorerIndex index) {
    if(index == null || row.entry() == null) {
      return List.of();
    }
    return index.sources.stream().filter(s -> row.entry().sources().contains(s.id())).toList();
  }

  static String markdown(final List<Row> rows, final ExplorerIndex index) {
    final StringBuilder out = new StringBuilder("# LOD Character Studio coverage\n\n").append(LIMITS).append("\n\n")
      .append(CoverageModel.count(rows)).append("\n\n## Character and domain\n\n");
    for(final Group group : groups(rows)) {
      out.append("- **").append(escape(group.character())).append(" / ").append(group.domain()).append("** · ")
        .append(group.counts().toString().replace("\n", " · ")).append('\n');
    }
    out.append("\n## Prioritized review queue\n\n");
    for(final Row row : queue(rows)) {
      out.append("- ").append(escape(row.target().title())).append(" `").append(escape(row.target().id()))
        .append("` · ").append(escape(row.gap().isBlank() ? String.join(" ", row.issues()) : row.gap())).append('\n');
    }
    out.append("\n## Records and provenance\n\n");
    for(final Row row : rows) {
      out.append("### ").append(escape(row.target().title())).append("\n\n")
        .append(escape(details(row, index, ExperienceMode.ADVANCED)).replace("\n", "  \n")).append("\n\n");
    }
    return out.toString();
  }

  private static String escape(final String text) {
    return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("`", "&#96;");
  }

  private record Export(String format, int version, String limitations, CoverageModel.Counts totals,
                        List<Group> groups, List<String> reviewQueue, List<Row> records,
                        List<ExplorerIndex.Source> discoverySources) { }

  static String json(final List<Row> rows, final ExplorerIndex index) {
    final var sourceIds = rows.stream().map(Row::entry).filter(Objects::nonNull)
      .flatMap(e -> e.sources().stream()).collect(Collectors.toSet());
    final var sources = index.sources.stream().filter(s -> sourceIds.contains(s.id())).toList();
    return CoverageStore.JSON.toJson(new Export("hd-pose-studio-coverage-report", 1, LIMITS,
      CoverageModel.count(rows), groups(rows), queue(rows).stream().map(r -> r.target().id()).toList(), rows, sources)) + "\n";
  }
}
