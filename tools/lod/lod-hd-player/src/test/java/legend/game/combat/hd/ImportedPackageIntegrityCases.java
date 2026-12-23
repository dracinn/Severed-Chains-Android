package legend.game.combat.hd;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Assumptions;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/** The same disposable on-disk cases exercise the Studio and engine public entry points. */
public final class ImportedPackageIntegrityCases {
  private static final String CORRECTION = "corrections/harpoon.animcorr.json";

  @FunctionalInterface
  public interface Check { void verify(Path packageDir) throws IOException; }

  private ImportedPackageIntegrityCases() { }

  private static Path historical(final Path workspace, final boolean corrections) throws IOException {
    final Path dir = workspace.resolve("pose-studio/outputs/phase12c-evidence/packages");
    Assumptions.assumeTrue(Files.isDirectory(dir), "Historical package fixtures are unavailable");
    try(var entries = Files.list(dir)) {
      final Path result = entries.filter(p -> p.getFileName().toString().startsWith("imported-character-albert-rigged-it1-"))
        .filter(p -> Files.isDirectory(p.resolve("corrections")) == corrections).sorted().findFirst().orElse(null);
      Assumptions.assumeTrue(result != null, "Historical Albert package fixture is unavailable");
      return result;
    }
  }

  public static Path copyBase(final Path workspace, final Path target) throws IOException {
    final Path original = historical(workspace, false);
    Files.createDirectories(target.resolve("payload"));
    Files.copy(original.resolve("package.json"), target.resolve("package.json"));
    Files.copy(original.resolve("README-PACKAGE.txt"), target.resolve("README-PACKAGE.txt"));
    try(var entries = Files.list(original.resolve("payload"))) {
      for(final Path p : entries.toList()) {
        Files.copy(p, target.resolve("payload").resolve(p.getFileName()));
      }
    }
    return target;
  }

  private static JsonObject json(final Path file) throws IOException {
    return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
  }

  private static void writeCorrection(final Path dir, final JsonObject pkg, final JsonObject correction) throws IOException {
    final Path file = dir.resolve(CORRECTION);
    Files.createDirectories(file.getParent());
    Files.writeString(file, correction.toString());
    final String sha = HdBattleFiles.hash(file);
    pkg.getAsJsonObject("files").addProperty(CORRECTION, sha);
    final JsonObject entry = new JsonObject();
    entry.addProperty("file", CORRECTION);
    entry.addProperty("sha256", sha);
    entry.add("keyframe_fingerprint", correction.get("keyframe_fingerprint"));
    pkg.getAsJsonArray("corrections").add(entry);
    Files.writeString(dir.resolve("package.json"), pkg.toString());
  }

  public static void membershipAndIdentity(final Path workspace, final Path cases, final Check check) throws IOException {
    final Path good = copyBase(workspace, cases.resolve("valid"));
    check.verify(good);
    Files.delete(good.resolve("README-PACKAGE.txt"));
    check.verify(good);

    final Path missing = copyBase(workspace, cases.resolve("missing"));
    Files.delete(missing.resolve("payload/native-weights.bin"));
    rejected(check, missing, "Missing");

    final Path unlisted = copyBase(workspace, cases.resolve("unlisted"));
    Files.writeString(unlisted.resolve("payload/unlisted.txt"), "disposable");
    rejected(check, unlisted, "Unlisted");

    final Path modified = copyBase(workspace, cases.resolve("modified"));
    Files.writeString(modified.resolve("payload/weight-derivative.json"), "{}");
    rejected(check, modified, "Changed or corrupted");

    final Path inner = copyBase(workspace, cases.resolve("inner-missing"));
    final JsonObject innerManifest = json(inner.resolve("payload/manifest.json"));
    innerManifest.getAsJsonObject("files").remove("bind.json");
    Files.writeString(inner.resolve("payload/manifest.json"), innerManifest.toString());
    final JsonObject outerManifest = json(inner.resolve("package.json"));
    outerManifest.getAsJsonObject("files").addProperty("payload/manifest.json", HdBattleFiles.hash(inner.resolve("payload/manifest.json")));
    Files.writeString(inner.resolve("package.json"), outerManifest.toString());
    rejected(check, inner, "payload/bind.json");

    final Path declared = copyBase(workspace, cases.resolve("outer-missing"));
    final JsonObject pkg = json(declared.resolve("package.json"));
    pkg.getAsJsonObject("files").remove("payload/basecolor.png");
    Files.writeString(declared.resolve("package.json"), pkg.toString());
    rejected(check, declared, "payload/basecolor.png");

    final Path weightMetadata = copyBase(workspace, cases.resolve("weight-metadata"));
    final JsonObject weightPackage = json(weightMetadata.resolve("package.json"));
    weightPackage.getAsJsonObject("calibration").addProperty("weight_derivative_sha256", "0".repeat(64));
    Files.writeString(weightMetadata.resolve("package.json"), weightPackage.toString());
    rejected(check, weightMetadata, "Weight derivative hash");

    final Path correctedSource = historical(workspace, true);
    final JsonObject sourceCorrection;
    try(var entries = Files.list(correctedSource.resolve("corrections"))) {
      sourceCorrection = json(entries.findFirst().orElseThrow());
    }
    // A normal Studio regression can regenerate the historical output with an
    // exact fingerprint. Construct the legacy input explicitly in scratch.
    final Path legacy = copyBase(workspace, cases.resolve("legacy"));
    final JsonObject legacyCorrection = sourceCorrection.deepCopy();
    legacyCorrection.remove(BattleCalibrationFingerprint.KEY);
    writeCorrection(legacy, json(legacy.resolve("package.json")), legacyCorrection);
    rejected(check, legacy, "calibration fingerprint");

    for(final String kind : List.of("exact", "mismatch", "missing-calibration", "native-clip", "duplicate-correction", "loose-correction", "correction-hash")) {
      final Path target = copyBase(workspace, cases.resolve(kind));
      final JsonObject targetManifest = json(target.resolve("package.json"));
      final JsonObject correction = legacyCorrection.deepCopy(); // Disposable, explicitly tagged fixture from the same body.
      correction.addProperty(BattleCalibrationFingerprint.KEY, BattleCalibrationFingerprint.of(target.resolve("payload")));
      if(kind.equals("mismatch")) {
        correction.addProperty(BattleCalibrationFingerprint.KEY, "0".repeat(64));
      } else if(kind.equals("missing-calibration")) {
        correction.remove(BattleCalibrationFingerprint.KEY);
      } else if(kind.equals("native-clip")) {
        correction.getAsJsonObject("activation").addProperty("keyframe_fingerprint", "0".repeat(64));
      }
      writeCorrection(target, targetManifest, correction);
      switch(kind) {
        case "exact" -> check.verify(target);
        case "mismatch", "missing-calibration" -> rejected(check, target, "calibration fingerprint");
        case "native-clip" -> rejected(check, target, "native animation identity");
        case "duplicate-correction" -> {
          targetManifest.getAsJsonArray("corrections").add(targetManifest.getAsJsonArray("corrections").get(0).deepCopy());
          Files.writeString(target.resolve("package.json"), targetManifest.toString());
          rejected(check, target, "Duplicate correction path");
        }
        case "loose-correction", "correction-hash" -> {
          if(kind.equals("loose-correction")) {
            targetManifest.getAsJsonArray("corrections").remove(0);
          } else {
            targetManifest.getAsJsonArray("corrections").get(0).getAsJsonObject().addProperty("sha256", "0".repeat(64));
          }
          Files.writeString(target.resolve("package.json"), targetManifest.toString());
          rejected(check, target, kind.equals("loose-correction") ? "Unlisted" : "Correction hash declarations");
        }
      }
    }
  }

  public static void ambiguousManifestPaths(final Path workspace, final Path root, final Check check) throws IOException {
    final Path dir = copyBase(workspace, root.resolve("package"));
    final Path pkgFile = dir.resolve("package.json");
    final String original = Files.readString(pkgFile);
    final Path outside = root.resolve("outside.txt");
    Files.writeString(outside, "disposable outside marker");
    final String outsideSha = HdBattleFiles.hash(outside);
    for(final String alias : List.of("../outside.txt", outside.toAbsolutePath().toString(), "payload/../payload/mesh.trls",
      "payload/./mesh.trls", "payload\\mesh.trls", "Payload/mesh.trls", "payload/mesh.trls.", "payload/mesh.trls:alternate")) {
      final JsonObject pkg = JsonParser.parseString(original).getAsJsonObject();
      pkg.getAsJsonObject("files").addProperty(alias, outsideSha);
      Files.writeString(pkgFile, pkg.toString());
      rejected(check, dir, "Unlisted");
    }

    final JsonObject displaced = JsonParser.parseString(original).getAsJsonObject();
    displaced.addProperty("payload_dir", "./payload");
    Files.writeString(pkgFile, displaced.toString());
    rejected(check, dir, "directory must be named payload");

    final String mesh = "\"payload/mesh.trls\"";
    for(final String name : List.of(mesh, "\"payload/" + "\\" + "u006desh.trls\"")) {
      final int at = original.indexOf(mesh);
      assertTrue(at >= 0);
      Files.writeString(pkgFile, original.substring(0, at) + name + ":\"" + outsideSha + "\"," + original.substring(at));
      rejected(check, dir, "Duplicate JSON member");
    }
    assertEquals(outsideSha, HdBattleFiles.hash(outside));
  }

  private static Path syntheticPackage(final Path dir) throws IOException {
    final Path payload = Files.createDirectories(dir.resolve("payload"));
    final var target = BattleCharacters.byId("albert");
    final String baseline = ImportedBattlePackageIntegrity.BASELINE;
    final String source = "1".repeat(64);
    final String nativeSha = "2".repeat(64);
    final String fingerprint = "3".repeat(64);
    Files.writeString(payload.resolve("bind.json"), """
      {"version":3,"mode":"source_rig_preserve_lengths","native_parts":%d,
       "source_sha256":"%s","native_sha256":"%s","native_fingerprint":"%s"}
      """.formatted(target.nativeParts(), source, nativeSha, fingerprint));
    // Integrity verification hashes these files; it does not decode their contents.
    for(final String name : List.of("basecolor.png", "mesh.trls", "native-weights.bin", "weight-derivative.json")) {
      Files.writeString(payload.resolve(name), "synthetic " + name);
    }
    final JsonObject innerFiles = new JsonObject();
    final JsonObject outerFiles = new JsonObject();
    for(final String name : List.of("basecolor.png", "bind.json", "mesh.trls", "native-weights.bin", "weight-derivative.json")) {
      final String sha = HdBattleFiles.hash(payload.resolve(name));
      innerFiles.addProperty(name, sha);
      outerFiles.addProperty("payload/" + name, sha);
    }
    final Path manifest = payload.resolve("manifest.json");
    Files.writeString(manifest, """
      {"version":1,"baseline_commit":"%s","character":"%s","source_sha256":"%s","native_sha256":"%s",
       "studio_only_imported":true,"intake_id":"synthetic","files":%s}
      """.formatted(baseline, target.id(), source, nativeSha, innerFiles));
    outerFiles.addProperty("payload/manifest.json", HdBattleFiles.hash(manifest));
    Files.writeString(dir.resolve("package.json"), """
      {"format":"%s","version":1,"engine":{"baseline_commit":"%s"},"payload_dir":"payload",
       "replaces":{"character":"%s","char_id":%d,"native_parts":%d,"native_model_sha256":"%s","native_fingerprint":"%s"},
       "source":{"sha256":"%s"},"identity":{"imported_character_id":"synthetic","package_id":"synthetic"},
       "texture":{"packaged_file":"payload/basecolor.png","packaged_sha256":%s},
       "calibration":{"weight_derivative_sha256":%s},"files":%s,"corrections":[]}
      """.formatted(ImportedBattlePackageIntegrity.FORMAT, baseline, target.id(), target.charId(), target.nativeParts(),
      nativeSha, fingerprint, source, innerFiles.get("basecolor.png"), innerFiles.get("weight-derivative.json"), outerFiles));
    return dir;
  }

  public static void redirectedFile(final Path root, final Check check) throws IOException {
    final Path dir = syntheticPackage(root.resolve("package"));
    check.verify(dir);
    final Path link = dir.resolve("payload/mesh.trls");
    final Path outside = Files.move(link, root.resolve("outside.trls"));
    final String before = HdBattleFiles.hash(outside);
    try {
      Files.createSymbolicLink(link, outside);
    } catch(final UnsupportedOperationException | IOException e) {
      Assumptions.abort("File symbolic links unavailable: " + e.getMessage());
    }
    try {
      rejected(check, dir, "redirection");
      assertEquals(before, HdBattleFiles.hash(outside));
    } finally {
      Files.delete(link);
    }
  }

  public static void redirectedJunction(final Path root, final Check check) throws Exception {
    Assumptions.assumeTrue(System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows"), "Windows junction test");
    final Path dir = syntheticPackage(root.resolve("package"));
    check.verify(dir);
    final Path link = dir.resolve("payload");
    final Path outside = Files.move(link, root.resolve("outside"));
    final String before = HdBattleFiles.hash(outside.resolve("mesh.trls"));
    final Process mklink = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J", link.toString(), outside.toString()).redirectErrorStream(true).start();
    final String message = new String(mklink.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertEquals(0, mklink.waitFor(), "mklink /J failed: " + message);
    try {
      rejected(check, dir, "redirection");
      assertEquals(before, HdBattleFiles.hash(outside.resolve("mesh.trls")));
    } finally {
      Files.delete(link);
    }
  }

  private static void rejected(final Check check, final Path dir, final String expected) {
    final var failure = assertThrows(IOException.class, () -> check.verify(dir), dir.toString());
    assertTrue(failure.getMessage().contains(expected), failure.getMessage());
  }
}
