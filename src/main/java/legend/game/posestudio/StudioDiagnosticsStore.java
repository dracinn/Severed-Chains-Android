package legend.game.posestudio;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Phase 12B.2: where diagnostic reports live and how a whole battle clip inventory is analysed. Reports are saved next to the imported character's project data, in
 * {@code <intake>/diagnostics/}, one file per clip and variant (the original clip, or the clip with the user's corrections). They carry the calibration fingerprint, so a report made for an earlier
 * calibration is recognised and never compared with a later one.
 */
public final class StudioDiagnosticsStore {
  public static final String DIR = "diagnostics";

  private StudioDiagnosticsStore() { }

  /** The intake folder of an imported rig ({@code <intake>/calibrated/battle/rig}); null for any other rig. */
  public static Path intakeDirOf(final StudioRig rig) {
    if(!rig.imported) {
      return null;
    }
    final Path rd = rig.rigDir;
    final Path battle = rd.getParent();
    final Path calibrated = battle == null ? null : battle.getParent();
    final Path intake = calibrated == null ? null : calibrated.getParent();
    if(intake == null || !rd.getFileName().toString().equals("rig") || !(battle.getFileName().toString().equals("battle") || battle.getFileName().toString().equals("field")) || !calibrated.getFileName().toString().equals("calibrated")
      || !StudioCharacterIntake.isIntakeDir(intake)) {
      return null;
    }
    return intake;
  }

  public static Path dirOf(final Path intakeDir) {
    return intakeDir.resolve(DIR);
  }

  /** File-name stem of a clip label. */
  public static String stem(final String label) {
    final String s = label.toLowerCase(Locale.ROOT).replaceAll("\\.anim\\.json$|\\.json$", "").replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
    return s.isEmpty() ? "clip" : s;
  }

  public static Path fileOf(final Path intakeDir, final String label, final String variant) {
    return dirOf(intakeDir).resolve(stem(label) + "." + variant + ".diagnostics.json");
  }

  /** Saves a complete result (a cancelled one is refused). Written to a temporary file and moved; an earlier report of the same clip and variant is replaced. */
  public static Path save(final Path intakeDir, final StudioAnimDiagnostics.Result r) throws IOException {
    if(!r.complete) {
      throw new IOException("An analysis that was cancelled is incomplete and is not saved.");
    }
    StudioCharacterIntake.checkOutputRoot(intakeDir);
    final Path dir = dirOf(intakeDir);
    Files.createDirectories(dir);
    final Path target = fileOf(intakeDir, r.clipLabel, r.variant);
    final Path tmp = dir.resolve(target.getFileName() + ".tmp");
    Files.writeString(tmp, r.toJsonText(), StandardCharsets.UTF_8);
    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    return target;
  }

  /** Loads a saved report, or null when there is none. */
  public static StudioAnimDiagnostics.Result load(final Path intakeDir, final String label, final String variant) throws IOException {
    final Path f = fileOf(intakeDir, label, variant);
    if(!Files.isRegularFile(f)) {
      return null;
    }
    try {
      return StudioAnimDiagnostics.Result.fromJson(JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonObject());
    } catch(final RuntimeException e) {
      throw new IOException("The saved report " + f.getFileName() + " cannot be read: " + e.getMessage(), e);
    }
  }

  /** Names of the saved report files, sorted. */
  public static List<String> list(final Path intakeDir) {
    final List<String> out = new ArrayList<>();
    final Path dir = dirOf(intakeDir);
    if(Files.isDirectory(dir)) {
      try(Stream<Path> s = Files.list(dir)) {
        s.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".diagnostics.json")).sorted().forEach(out::add);
      } catch(final IOException e) {
        // lists nothing
      }
    }
    return out;
  }

  /** Joints that the skeleton mapping did not match to any original part (index = rig joint), or null when the saved mapping does not describe this rig. */
  public static boolean[] unmappedJoints(final StudioRig rig, final Path intakeDir) {
    try {
      final StudioCharacterIntake.Intake in = StudioCharacterIntake.open(intakeDir);
      if(in.joints.size() != rig.jointCount) {
        return null;
      }
      final boolean[] out = new boolean[rig.jointCount];
      for(final StudioCharacterIntake.JointRow row : in.joints) {
        if(row.index() < 0 || row.index() >= rig.jointCount || !row.normalized().equals(rig.names[row.index()])) {
          return null;
        }
        out[row.index()] = row.role() < 0;
      }
      return out;
    } catch(final IOException | RuntimeException e) {
      return null;
    }
  }

  /** One clip of the inventory with its outcome. */
  public record ClipOutcome(StudioNativeClips.ClipSpec spec, StudioAnimDiagnostics.Result result, String error) {
    public boolean ok() {
      return this.result != null;
    }
  }

  /**
   * Analyses the original battle clips of the character (idle, standard clips and retail Additions available in the game files), one after another, each as a private snapshot: nothing but the current
   * clip's poses is kept in memory. A clip that cannot be generated or read is recorded with its error and does not stop the others. Cancellation ends the run after the current sample.
   */
  public static List<ClipOutcome> analyzeInventory(final StudioRig rig, final StudioNativeProfiles.Profile profile, final Path files, final Path clipsDir, final StudioAnimDiagnostics.Config cfg,
                                                   final StudioAnimDiagnostics.Context ctx, final String profileIdentity, final StudioAnimDiagnostics.Progress prog) {
    final List<StudioNativeClips.ClipSpec> specs = StudioNativeClips.available(profile, files);
    final StudioAnimDiagnostics.Prepared prep = new StudioAnimDiagnostics.Prepared(rig);
    final List<ClipOutcome> out = new ArrayList<>();
    for(int i = 0; i < specs.size(); i++) {
      if(prog.cancelled()) {
        break;
      }
      final StudioNativeClips.ClipSpec spec = specs.get(i);
      final int index = i;
      final StudioAnimDiagnostics.Progress inner = new StudioAnimDiagnostics.Progress() {
        @Override
        public void update(final double fraction, final String text) {
          prog.update((index + fraction) / specs.size(), spec.label() + ": " + text);
        }

        @Override
        public boolean cancelled() {
          return prog.cancelled();
        }
      };
      try {
        final Path file = StudioNativeClips.generate(rig.rigDir, rig, spec, profile, files, clipsDir, rig.importedId);
        final StudioClip clip = StudioClip.parse(rig, Files.readString(file));
        final String label = file.getFileName().toString().replaceAll("\\.anim\\.json$", "");
        final StudioAnimDiagnostics.Result r = StudioAnimDiagnostics.analyzeClip(prep, clip, StudioAnimDiagnostics.of(clip), label, "native", cfg, ctx, profileIdentity, inner);
        out.add(new ClipOutcome(spec, r.complete ? r : null, r.complete ? null : "cancelled"));
      } catch(final IOException | RuntimeException e) {
        out.add(new ClipOutcome(spec, null, String.valueOf(e.getMessage())));
      }
    }
    prog.update(1.0, "Done");
    return out;
  }

  /** A short plain-text table of the inventory (for the status line and the exported summary). */
  public static String summarize(final List<ClipOutcome> outcomes) {
    final StringBuilder sb = new StringBuilder();
    for(final ClipOutcome o : outcomes) {
      sb.append(o.spec().label()).append(": ");
      if(!o.ok()) {
        sb.append("not analysed (").append(o.error()).append(")\n");
      } else {
        sb.append(o.result().count(StudioAnimDiagnostics.Kind.DEFINITE)).append(" defects, ").append(o.result().count(StudioAnimDiagnostics.Kind.HEURISTIC)).append(" warnings\n");
      }
    }
    return sb.toString();
  }

  /** The inventory as one JSON report: the per-clip fingerprints and counts (the full findings stay in the per-clip files). */
  public static JsonObject inventoryJson(final List<ClipOutcome> outcomes, final String rigFingerprint, final String profileIdentity) {
    final JsonObject o = new JsonObject();
    o.addProperty("format", "hd-pose-studio-animation-diagnostics-inventory");
    o.addProperty("version", 1);
    o.addProperty("diagnostics_version", StudioAnimDiagnostics.VERSION);
    o.addProperty("rig_fingerprint", rigFingerprint);
    o.addProperty("profile_identity", profileIdentity);
    final com.google.gson.JsonArray a = new com.google.gson.JsonArray();
    for(final ClipOutcome c : outcomes) {
      final JsonObject e = new JsonObject();
      e.addProperty("clip", c.spec().label());
      if(c.ok()) {
        e.addProperty("label", c.result().clipLabel);
        e.addProperty("result_fingerprint", c.result().fingerprint);
        e.addProperty("definite", c.result().count(StudioAnimDiagnostics.Kind.DEFINITE));
        e.addProperty("heuristic", c.result().count(StudioAnimDiagnostics.Kind.HEURISTIC));
      } else {
        e.addProperty("error", c.error());
      }
      a.add(e);
    }
    o.add("clips", a);
    return o;
  }
}
