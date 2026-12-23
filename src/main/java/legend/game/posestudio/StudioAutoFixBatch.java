package legend.game.posestudio;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Stage 3: batch multi-clip dry-run of the Stage 2 safe auto-fix.
 *
 * <p>This only combines {@link StudioAutoFix#plan} results. Every clip is planned independently with the
 * unchanged Stage 2 recipes and safety gates, so a refused, failed or cancelled clip never blocks, alters
 * or relaxes another. Planning never mutates a clip, layer, rig or weapon. Applying is a separate, explicit
 * step: nothing is applied unless the caller names the clip labels, and each named clip is applied through
 * {@link StudioAutoFix#applyPlan}, which refuses a layer that changed since the plan was made.
 * Optimization, activation and deployment are out of scope here.
 */
final class StudioAutoFixBatch {
  private StudioAutoFixBatch() { }

  /** One clip with its authored correction layer. {@code weapon} may be null. */
  record Item(String label, StudioClip clip, StudioCorrectionLayer layer, StudioWeapon weapon) { }

  enum Status { FIXES, NO_FIXES, REFUSED, ERROR, CANCELLED }

  record ItemPlan(String label, Status status, StudioAutoFix.AutoFixPlan plan, String message) {
    int edits() {
      return this.plan == null ? 0 : this.plan.edits().size();
    }

    String describe() {
      return this.label + ": " + switch(this.status) {
        case FIXES -> this.edits() + " safe key edit" + (this.edits() == 1 ? "" : "s") + " proposed";
        case NO_FIXES -> "no eligible safe fixes";
        case REFUSED -> "refused - " + this.message;
        case ERROR -> "could not be planned - " + this.message;
        case CANCELLED -> "not planned (cancelled)";
      };
    }
  }

  record BatchPlan(String batchHash, List<ItemPlan> items) {
    int fixableClips() {
      return (int)this.items.stream().filter(i -> i.status() == Status.FIXES).count();
    }

    int totalEdits() {
      return this.items.stream().mapToInt(ItemPlan::edits).sum();
    }

    boolean hasFixes() {
      return this.fixableClips() > 0;
    }

    ItemPlan item(final String label) {
      for(final ItemPlan i : this.items) {
        if(i.label().equals(label)) {
          return i;
        }
      }
      return null;
    }

    /** Clip labels with verified fixes, in batch order. These are the only labels a caller can usefully select. */
    List<String> fixableLabels() {
      final List<String> out = new ArrayList<>();
      for(final ItemPlan i : this.items) {
        if(i.status() == Status.FIXES) {
          out.add(i.label());
        }
      }
      return out;
    }

    String summaryText() {
      final StringBuilder sb = new StringBuilder();
      sb.append("Batch safe-fix preview: ").append(this.items.size()).append(" clip").append(this.items.size() == 1 ? "" : "s")
        .append(" · ").append(this.fixableClips()).append(" with fixes · ").append(this.totalEdits()).append(" key edits in total\n");
      sb.append("Batch hash: ").append(this.batchHash, 0, Math.min(16, this.batchHash.length())).append('\n');
      sb.append("Nothing is changed until you select clips and confirm. Each clip is verified and applied on its own.\n\n");
      for(final ItemPlan i : this.items) {
        sb.append("- ").append(i.describe()).append('\n');
        if(i.plan() != null && i.status() == Status.FIXES) {
          for(final StudioAutoFix.KeyEdit e : i.plan().edits()) {
            sb.append("    ").append(e.describe()).append('\n');
          }
        }
        if(i.plan() != null && !i.plan().skipped().isEmpty()) {
          sb.append("    skipped / out of scope: ").append(i.plan().skipped().size()).append('\n');
        }
      }
      return sb.toString().trim();
    }
  }

  record ApplyResult(String label, boolean applied, String reason) { }

  /**
   * Plans every item independently. Labels must be unique and non-blank. A clip that throws is recorded as
   * {@link Status#ERROR} and the others continue. If {@code progress} reports cancellation, the remaining
   * clips are recorded as {@link Status#CANCELLED}.
   */
  static BatchPlan plan(
    final StudioAnimDiagnostics.Prepared prep,
    final List<Item> items,
    final StudioAnimDiagnostics.Config config,
    final StudioAnimDiagnostics.Context ctx,
    final String profileIdentity,
    final StudioAnimDiagnostics.Progress progress
  ) {
    final StudioAnimDiagnostics.Progress prog = progress == null ? StudioAnimDiagnostics.Progress.NONE : progress;
    final Set<String> seen = new HashSet<>();
    for(final Item item : items) {
      if(item == null || item.label() == null || item.label().isBlank() || !seen.add(item.label())) {
        throw new IllegalArgumentException("Batch clip labels must be unique and non-blank.");
      }
    }
    final List<ItemPlan> out = new ArrayList<>();
    for(int i = 0; i < items.size(); i++) {
      final Item item = items.get(i);
      if(prog.cancelled()) {
        out.add(new ItemPlan(item.label(), Status.CANCELLED, null, "cancelled"));
        continue;
      }
      final int index = i;
      final StudioAnimDiagnostics.Progress inner = new StudioAnimDiagnostics.Progress() {
        @Override
        public void update(final double fraction, final String text) {
          prog.update((index + fraction) / items.size(), item.label() + ": " + text);
        }

        @Override
        public boolean cancelled() {
          return prog.cancelled();
        }
      };
      out.add(planOne(prep, item, config, ctx, profileIdentity, inner));
    }
    prog.update(1.0, "Done");
    return new BatchPlan(hash(out), List.copyOf(out));
  }

  private static ItemPlan planOne(
    final StudioAnimDiagnostics.Prepared prep,
    final Item item,
    final StudioAnimDiagnostics.Config config,
    final StudioAnimDiagnostics.Context ctx,
    final String profileIdentity,
    final StudioAnimDiagnostics.Progress inner
  ) {
    try {
      if(item.clip() == null || item.layer() == null) {
        return new ItemPlan(item.label(), Status.ERROR, null, "clip or correction layer missing");
      }
      // The Stage 2 planner works on private snapshots and copies; nothing here is shared with the caller's live objects.
      final StudioAutoFix.AutoFixPlan plan = StudioAutoFix.plan(prep, StudioAnimDiagnostics.snapshot(item.clip()),
        item.layer().copy(), item.weapon(), item.label(), config, ctx, profileIdentity, null, inner);
      if(!plan.eligible()) {
        return new ItemPlan(item.label(), Status.REFUSED, plan, plan.eligibilityProblem());
      }
      return new ItemPlan(item.label(), plan.hasFixes() ? Status.FIXES : Status.NO_FIXES, plan, null);
    } catch(final RuntimeException e) {
      return new ItemPlan(item.label(), Status.ERROR, null, String.valueOf(e.getMessage()));
    }
  }

  /**
   * Applies the verified plans for exactly the named clips and nothing else. A clip with no verified
   * fixes, an unknown label, or a live layer that no longer matches its plan is refused individually and
   * left untouched; the remaining named clips are still processed. {@code liveLayers} maps clip label to the
   * live layer to change.
   */
  static List<ApplyResult> apply(final BatchPlan batch, final Map<String, StudioCorrectionLayer> liveLayers, final Set<String> selected) {
    final List<ApplyResult> out = new ArrayList<>();
    for(final ItemPlan i : batch.items()) {
      if(!selected.contains(i.label())) {
        continue;
      }
      if(i.status() != Status.FIXES || i.plan() == null || !i.plan().hasFixes()) {
        out.add(new ApplyResult(i.label(), false, "no verified fixes to apply"));
        continue;
      }
      final StudioCorrectionLayer live = liveLayers.get(i.label());
      if(live == null) {
        out.add(new ApplyResult(i.label(), false, "no live correction layer for this clip"));
        continue;
      }
      if(StudioAutoFix.applyPlan(live, i.plan())) {
        out.add(new ApplyResult(i.label(), true, null));
      } else {
        out.add(new ApplyResult(i.label(), false, "the correction layer changed since the preview; re-run the preview"));
      }
    }
    for(final String label : selected) {
      if(batch.item(label) == null) {
        out.add(new ApplyResult(label, false, "not part of this batch"));
      }
    }
    return out;
  }

  private static String hash(final List<ItemPlan> items) {
    try {
      final MessageDigest md = MessageDigest.getInstance("SHA-256");
      final List<ItemPlan> sorted = new ArrayList<>(items);
      sorted.sort((a, b) -> a.label().compareTo(b.label()));
      for(final ItemPlan i : sorted) {
        put(md, i.label());
        put(md, i.status().name());
        put(md, i.plan() == null ? "" : i.plan().planHash());
        put(md, i.message() == null ? "" : i.message());
      }
      final StringBuilder sb = new StringBuilder();
      for(final byte b : md.digest()) {
        sb.append(String.format("%02x", b));
      }
      return sb.toString();
    } catch(final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void put(final MessageDigest md, final String value) {
    final byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    md.update(Integer.toString(bytes.length).getBytes(StandardCharsets.UTF_8));
    md.update((byte)':');
    md.update(bytes);
    md.update((byte)';');
  }
}
