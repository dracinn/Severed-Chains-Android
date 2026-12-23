package legend.game.release;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import legend.game.submap.fieldparty.FieldPartyModel;
import legend.game.submap.fieldparty.FruegelMod;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Release-catalog and fallback checks for Fruegel field HD (p220). */
final class FruegelReleaseTest {
  private static final String CATALOG = "/legend/game/release/release-catalog-v1.json";
  private static final String PREFIX = "assets/p220/native-field-runtime-v2/";
  private static final String BODY_SHA = "34ca13baf42db31cfbf9eda589f06bbcd6a9002eb3329b0dec085f7af9c172aa";
  private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

  private static final FieldPartyModel.Spec ARMED = new FieldPartyModel.Spec(
    "fruegelFieldArmed", BODY_SHA, FruegelMod.ARMED_NATIVE_SHA, 231, 60794, 52344, 50, -1, "DRGN21.BIN");

  private static JsonObject loadCatalog() throws IOException {
    try(InputStream in = FruegelReleaseTest.class.getResourceAsStream(CATALOG)) {
      assertNotNull(in, "Missing " + CATALOG);
      return JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
    }
  }

  private static List<String> stringList(final JsonArray array) {
    final List<String> values = new ArrayList<>(array.size());
    array.forEach(item -> values.add(item.getAsString()));
    return values;
  }

  private static String sha256(final Path file) throws Exception {
    final MessageDigest digest = MessageDigest.getInstance("SHA-256");
    digest.update(Files.readAllBytes(file));
    return HexFormat.of().formatHex(digest.digest());
  }

  @Test
  void catalogDeclaresFruegelSelectorsLineageAndAssets() throws Exception {
    final JsonObject catalog = loadCatalog();
    final JsonObject properties = catalog.getAsJsonObject("properties");
    assertEquals(180, properties.size());

    final JsonObject fieldProp = properties.getAsJsonObject("fruegel.field");
    assertNotNull(fieldProp);
    assertEquals("scalar", fieldProp.get("kind").getAsString());
    assertEquals("true", fieldProp.get("value").getAsString());

    final JsonObject assetsProp = properties.getAsJsonObject("fruegel.assets");
    assertNotNull(assetsProp);
    assertEquals("path", assetsProp.get("kind").getAsString());
    assertEquals("assets/p220/native-field-runtime-v2", assetsProp.get("value").getAsString());

    // Existing cloaked Lloyd and Feyrbrand selectors stay intact.
    assertEquals("assets/p212/runtime-rig-v3", properties.getAsJsonObject("fieldparty.lloydCloakedAssets").get("value").getAsString());
    assertEquals("assets/p215/feyrbrand-assets-v1", properties.getAsJsonObject("feyrbrand.assetDir").get("value").getAsString());

    final List<String> removed = stringList(catalog.getAsJsonArray("removed_masters"));
    assertTrue(removed.contains("fruegel.source"));
    assertTrue(removed.contains("fieldparty.lloydCloakedSource"));
    assertTrue(removed.contains("feyrbrand.master"));

    final JsonObject lineage = catalog.getAsJsonObject("lineage");
    assertEquals(57, lineage.size());
    assertEquals(BODY_SHA, lineage.get("assets/p220/native-field-runtime-v2/fruegelFieldArmed").getAsString());
    assertEquals(BODY_SHA, lineage.get("assets/p220/native-field-runtime-v2/fruegelFieldUnarmed").getAsString());
    assertTrue(lineage.has("assets/p212/runtime-rig-v3"));
    assertTrue(lineage.has("assets/p215/feyrbrand-assets-v1"));

    final JsonObject assets = catalog.getAsJsonObject("assets");
    final List<String> fruegelAssets = assets.keySet().stream().filter(k -> k.startsWith(PREFIX)).sorted().toList();
    assertEquals(14, fruegelAssets.size());
    for(final String key : fruegelAssets) {
      assertTrue(SHA256.matcher(assets.get(key).getAsString()).matches(), "Invalid SHA-256 for " + key);
    }
    assertTrue(fruegelAssets.contains(PREFIX + "fruegelFieldArmed/club/attach.json"));
    assertTrue(fruegelAssets.contains(PREFIX + "fruegelFieldArmed/club/manifest.json"));
    assertTrue(fruegelAssets.contains(PREFIX + "fruegelFieldUnarmed/manifest.json"));

    final Path runtime = StagedPackageInput.decode(System.getProperty("m32b.package"));
    if(runtime != null) {
      for(final String key : fruegelAssets) {
        final Path file = runtime.resolve(key);
        assertTrue(Files.isRegularFile(file), "Missing staged package asset: " + key);
        assertEquals(assets.get(key).getAsString(), sha256(file), "Staged asset hash mismatch: " + key);
      }
    }
  }

  private static String encodePackagePath(final Path path) {
    return Base64.getEncoder().encodeToString(path.toString().getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void decodesUtf8Base64PackagePath(@TempDir final Path root) throws IOException {
    final Path path = Files.createDirectory(root.resolve("staged \u8cc7\u683c"));
    assertEquals(path, StagedPackageInput.decode(encodePackagePath(path)));
  }

  @Test
  void blankOrAbsentPackagePathOmitsStagedChecks() {
    assertNull(StagedPackageInput.decode(null));
    assertNull(StagedPackageInput.decode(""));
    assertNull(StagedPackageInput.decode(" \t"));
  }

  @Test
  void rejectsInvalidBase64PackagePath() {
    final IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
      () -> StagedPackageInput.decode("not base64!"));
    assertTrue(error.getMessage().contains("m32b.package must be Base64-encoded"));
  }

  @Test
  void rejectsInvalidUtf8PackagePath() {
    final String invalidUtf8 = Base64.getEncoder().encodeToString(new byte[] {(byte)0xff});
    final IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
      () -> StagedPackageInput.decode(invalidUtf8));
    assertTrue(error.getMessage().contains("m32b.package must decode to valid UTF-8"));
  }

  @Test
  void rejectsPackagePathThatIsNotAnExistingDirectory(@TempDir final Path root) throws IOException {
    final Path missing = root.resolve("missing");
    final Path file = Files.createFile(root.resolve("file"));
    for(final Path path : List.of(missing, file)) {
      final IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
        () -> StagedPackageInput.decode(encodePackagePath(path)));
      assertTrue(error.getMessage().contains("m32b.package must resolve to an existing directory"));
    }
  }

  @Test
  void missingOrTamperedFruegelAssetRejected(@TempDir final Path root) throws Exception {
    final Path armedDir = root.resolve("fruegelFieldArmed");
    Files.createDirectories(armedDir);
    final Path source = root.resolve("source.glb");
    Files.writeString(source, "synthetic-not-fruegel", StandardCharsets.UTF_8);

    // Missing manifest fails closed so FruegelMod falls back to native.
    assertThrows(Exception.class, () -> FieldPartyModel.verifiedData(armedDir, source, ARMED));

    // Present manifest with mismatched source or missing payload files fails closed.
    final String manifest = """
      {"version":1,"character":"fruegelFieldArmed","source_sha256":"%s","native_sha256":"%s",
       "baseline_commit":"affcef0cba71819515fdf05521c1fedb1d7a92f0",
       "files":{"bind.json":"%s","mesh.trls":"%s","native-weights.bin":"%s","basecolor.png":"%s"}}
      """.formatted(BODY_SHA, FruegelMod.ARMED_NATIVE_SHA,
      "0".repeat(64), "0".repeat(64), "0".repeat(64), "0".repeat(64));
    Files.writeString(armedDir.resolve("manifest.json"), manifest, StandardCharsets.UTF_8);
    assertThrows(IllegalArgumentException.class, () -> FieldPartyModel.verifiedData(armedDir, source, ARMED));
  }

  @Test
  void missingFruegelAssetsFallsBackCleanly(@TempDir final Path emptyDir) throws Exception {
    assertThrows(Exception.class, () -> FieldPartyModel.verifiedData(emptyDir, null, ARMED));
    assertFalse(ReleaseRuntime.matchesLineage(emptyDir, BODY_SHA));
  }
}
