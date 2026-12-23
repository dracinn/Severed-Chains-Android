package legend.game.posestudio;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import legend.game.combat.hd.FieldFamilyCatalog;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The field coverage report of one calibrated character: for every native model of its field family, which animations of the user's game files are linked to this calibration, which were previewed or
 * corrected on it, and which slots cannot be used. It states what is linked; it never states that anything looks right.
 */
final class StudioFieldCoverage {
  static final String FILE = "field-coverage-report.json";
  static final String MEANING = "'associated' means the native animation is linked to this calibration. It does not mean it was looked at in Studio or in the game, and it is not visual acceptance. "
    + "Animations listed here are those the banks hold for a model; scripts may not play all of them.";

  private StudioFieldCoverage() { }

  static JsonObject report(final StudioRig rig, final FieldFamilyCatalog.Family family, final Path files, final List<StudioNativeClips.ClipSpec> clips) throws IOException {
    final var index = StudioFieldLibrary.of(family, files);
    // A motion can be offered by several list entries (slot numbers of the reference bank); its progress is the furthest of them.
    final Map<String, StudioClipAssociations.State> states = new HashMap<>();
    final Map<String, Boolean> review = new HashMap<>();
    final var progress = StudioClipAssociations.progress(rig, clips);
    for(int i = 0; i < clips.size(); i++) {
      final var spec = clips.get(i);
      final String key = spec.formId() + ':' + (spec.isLibraryMotion() ? spec.content() : StudioCharacterGlb.sha256(Files.readAllBytes(spec.file())));
      states.merge(key, progress.get(i).state(), (a, b) -> a.ordinal() >= b.ordinal() ? a : b);
      review.merge(key, progress.get(i).needsReview(), Boolean::logicalOr);
    }
    final JsonArray forms = new JsonArray();
    final int[] totals = new int[5];
    for(final var form : family.forms()) {
      final var motions = index.motions().stream().filter(m -> m.form().equals(form.id())).toList();
      final JsonArray list = new JsonArray();
      final int[] counts = new int[5];
      for(final var motion : motions) {
        final String key = form.id() + ':' + motion.sha256();
        final var state = states.getOrDefault(key, StudioClipAssociations.State.UNASSOCIATED);
        final boolean needsReview = review.getOrDefault(key, false);
        counts[0]++;
        counts[1] += state != StudioClipAssociations.State.UNASSOCIATED ? 1 : 0;
        counts[2] += state == StudioClipAssociations.State.PREVIEWED || state == StudioClipAssociations.State.CORRECTED ? 1 : 0;
        counts[3] += state == StudioClipAssociations.State.CORRECTED ? 1 : 0;
        counts[4] += needsReview ? 1 : 0;
        final JsonObject entry = new JsonObject();
        entry.addProperty("animation_sha256", motion.sha256());
        entry.addProperty("state", state.name().toLowerCase(java.util.Locale.ROOT));
        entry.addProperty("needs_review", needsReview);
        final JsonArray cuts = new JsonArray();
        motion.cuts().forEach(cuts::add);
        entry.add("cuts", cuts);
        entry.addProperty("uses", motion.uses().size());
        list.add(entry);
      }
      for(int i = 0; i < totals.length; i++) {
        totals[i] += counts[i];
      }
      final JsonObject out = counts(counts);
      out.addProperty("form", form.id());
      out.addProperty("name", StudioFieldLibrary.label(form.id()));
      out.addProperty("native_model_sha256", form.modelSha256());
      out.addProperty("host_cuts", index.formCuts().getOrDefault(form.id(), java.util.Set.of()).size());
      out.add("motions", list);
      forms.add(out);
    }
    final JsonArray problems = new JsonArray();
    for(final var problem : index.problems()) {
      final JsonObject entry = new JsonObject();
      entry.addProperty("form", problem.form());
      entry.addProperty("kind", problem.kind());
      entry.addProperty("bank", problem.bank());
      entry.addProperty("object", problem.object());
      entry.addProperty("slot", problem.slot());
      entry.addProperty("detail", problem.detail());
      problems.add(entry);
    }
    final JsonObject root = counts(totals);
    root.addProperty("format", "hd-pose-studio-field-coverage");
    root.addProperty("version", 1);
    root.addProperty("meaning", MEANING);
    root.addProperty("character", rig.importedId);
    root.addProperty("calibration_fingerprint", rig.calibrationFingerprint);
    root.addProperty("family", family.id());
    root.addProperty("unique_animations", index.motions().stream().map(StudioFieldLibrary.Motion::sha256).distinct().count());
    root.addProperty("host_cuts", index.formCuts().values().stream().flatMap(java.util.Set::stream).distinct().count());
    root.addProperty("ambiguous", ambiguous(family, index));
    root.addProperty("unsupported_slots", index.problems().stream().filter(p -> "unsupported".equals(p.kind())).count());
    root.addProperty("missing_slots", index.problems().stream().filter(p -> "missing".equals(p.kind())).count());
    root.addProperty("empty_slots", index.emptySlots());
    root.add("forms", forms);
    root.add("problems", problems);
    return root;
  }

  static void write(final Path target, final StudioRig rig, final FieldFamilyCatalog.Family family, final Path files, final List<StudioNativeClips.ClipSpec> clips) throws IOException {
    final byte[] bytes = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(report(rig, family, files, clips)).getBytes(StandardCharsets.UTF_8);
    final var existing = AuthoringFile.read(target);
    AuthoringFile.save(target, existing.revision(), bytes, saved -> com.google.gson.JsonParser.parseString(new String(saved, StandardCharsets.UTF_8)).getAsJsonObject());
  }

  /** Animations whose content is shared by forms that would read it through different part layouts. */
  private static long ambiguous(final FieldFamilyCatalog.Family family, final StudioFieldLibrary.Index index) {
    final Map<String, java.util.Set<List<Integer>>> layouts = new HashMap<>();
    for(final var motion : index.motions()) {
      layouts.computeIfAbsent(motion.sha256(), ignored -> new java.util.HashSet<>()).add(family.form(motion.form()).driverMap());
    }
    return layouts.values().stream().filter(set -> set.size() > 1).count();
  }

  private static JsonObject counts(final int[] counts) {
    final JsonObject out = new JsonObject();
    out.addProperty("animations", counts[0]);
    out.addProperty("associated", counts[1]);
    out.addProperty("previewed", counts[2]);
    out.addProperty("corrected", counts[3]);
    out.addProperty("needs_review", counts[4]);
    return out;
  }
}
