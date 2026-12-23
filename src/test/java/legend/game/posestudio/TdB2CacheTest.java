package legend.game.posestudio;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** TD-B2 WP1, hermetic: the comparison cache verifies everything it serves, publishes as a whole and preserves every recorded field. */
class TdB2CacheTest {
  private static final int VERTICES = 3;
  private static final int JOINTS = 2;
  private static final String KEY = "k".repeat(64);
  private static final List<String> FILES = List.of("source.bin", "f2c.bin", "optimizer.bin", "candidate.json", "candidate.sha256");

  private static StudioRepairComparison.SkinSet skin(final String label, final float first, final int seed) {
    final int[] joints = new int[VERTICES * 4];
    final float[] weights = new float[VERTICES * 4];
    for(int v = 0; v < VERTICES; v++) {
      joints[v * 4 + 1] = 1;
      weights[v * 4] = first;
      weights[v * 4 + 1] = 1 - first;
    }
    return new StudioRepairComparison.SkinSet(label, joints, weights, new StudioRepairComparison.Metrics(seed, seed + 1, seed + 2.5, seed + 3, seed + 4, seed + 5, seed + 6));
  }

  private static StudioCharacterCalibration.RepairRecord record(final String method, final StudioWeightOptimizer.Report report) {
    return new StudioCharacterCalibration.RepairRecord(true, method, "Applied for " + method, report == null ? new StudioWeightRepair.Params(2, 0.5, 8) : null,
      new StudioCharacterCalibration.Tearing(11, 12, 13.25, 14), new StudioCharacterCalibration.Tearing(1, 2, 3.5, 14),
      new StudioCharacterCalibration.SeamStats(1, 2, 3, 4, 5.5, 6), new StudioCharacterCalibration.SeamStats(7, 8, 9, 10, 11.5, 12),
      List.of(new StudioCharacterCalibration.WeightEdit(1, -1, new int[] {0, 1, 0, 0}, new float[] {0.9F, 0.1F, 0, 0}, new int[] {0, 1, 0, 0}, new float[] {0.7F, 0.3F, 0, 0})), report);
  }

  private static StudioRepairComparison.Comparison comparison() {
    final var report = new StudioWeightOptimizer.Report("applied", "Applied.", StudioWeightOptimizer.DEFAULT, 101, 102, 103, 104, 105, 106, 0.125, 7.5, 9.25, 123_456_789L, false);
    return new StudioRepairComparison.Comparison(KEY, skin("Original Weights", 0.9F, 10), skin("Conservative Repair", 0.8F, 20), skin("Advanced Optimization", 0.7F, 30),
      report, false, record("seam-aware", null), record("optimizer", report));
  }

  private static Path stored(final Path intake) throws IOException {
    Files.createDirectories(intake);
    StudioRepairComparison.store(intake, comparison(), VERTICES, JOINTS);
    return StudioRepairComparison.cacheDir(intake);
  }

  private static StudioRepairComparison.Comparison load(final Path intake) {
    return StudioRepairComparison.load(intake, KEY, VERTICES, JOINTS);
  }

  @Test
  void everyRecordedFieldSurvivesTheRoundTrip(@TempDir final Path tmp) throws IOException {
    stored(tmp);
    final var expected = comparison();
    final var actual = load(tmp);
    assertNotNull(actual);
    assertTrue(actual.cached());
    assertEquals(expected.report(), actual.report(), "all report fields, including objective values, time and parameters");
    assertTrue(actual.candidateUsable());
    for(final var pair : List.of(List.of(expected.source(), actual.source()), List.of(expected.f2c(), actual.f2c()), List.of(expected.optimizer(), actual.optimizer()))) {
      assertEquals(pair.get(0).label(), pair.get(1).label());
      assertEquals(pair.get(0).metrics(), pair.get(1).metrics());
      assertArrayEquals(pair.get(0).joints(), pair.get(1).joints());
      assertArrayEquals(pair.get(0).weights(), pair.get(1).weights());
    }
    for(final var pair : List.of(List.of(expected.f2cRepair(), actual.f2cRepair()), List.of(expected.optimizerRepair(), actual.optimizerRepair()))) {
      final var e = pair.get(0);
      final var a = pair.get(1);
      assertEquals(e.applied(), a.applied());
      assertEquals(e.method(), a.method());
      assertEquals(e.reason(), a.reason());
      assertEquals(e.params(), a.params());
      assertEquals(e.tearBefore(), a.tearBefore());
      assertEquals(e.tearAfter(), a.tearAfter());
      assertEquals(e.seamBefore(), a.seamBefore());
      assertEquals(e.seamAfter(), a.seamAfter());
      assertEquals(e.report(), a.report());
      assertEquals(1, a.edits().size());
      assertEquals(e.edits().get(0).vertex(), a.edits().get(0).vertex());
      assertEquals(e.edits().get(0).copiedFrom(), a.edits().get(0).copiedFrom());
      assertArrayEquals(e.edits().get(0).oldWeights(), a.edits().get(0).oldWeights());
      assertArrayEquals(e.edits().get(0).newWeights(), a.edits().get(0).newWeights());
      assertArrayEquals(e.edits().get(0).newJoints(), a.edits().get(0).newJoints());
    }
    assertNull(StudioRepairComparison.load(tmp, "x".repeat(64), VERTICES, JOINTS), "another key");
    assertNull(StudioRepairComparison.load(tmp, KEY, VERTICES + 1, JOINTS), "another vertex count");
    assertNull(StudioRepairComparison.load(tmp, KEY, VERTICES, JOINTS + 1), "another joint count");
  }

  @Test
  void aDamagedMissingOrResizedFileIsNeverServed(@TempDir final Path tmp) throws IOException {
    int run = 0;
    for(final String name : FILES) {
      final Path changed = tmp.resolve("changed" + run);
      final Path file = stored(changed).resolve(name);
      final byte[] bytes = Files.readAllBytes(file);
      bytes[bytes.length - 1] ^= 1;
      Files.write(file, bytes);
      assertNull(load(changed), name + " changed by one bit");

      final Path shorter = tmp.resolve("short" + run);
      final Path cut = stored(shorter).resolve(name);
      Files.write(cut, java.util.Arrays.copyOf(bytes, bytes.length - 1));
      assertNull(load(shorter), name + " truncated");

      final Path missing = tmp.resolve("missing" + run++);
      Files.delete(stored(missing).resolve(name));
      assertNull(load(missing), name + " missing");
    }
  }

  /** Rewrites the record with a correct record hash, as a tool (not an accident) could. */
  private static void rewrite(final Path cache, final Consumer<JsonObject> change) throws IOException {
    final JsonObject record = JsonParser.parseString(Files.readString(cache.resolve("candidate.json"))).getAsJsonObject();
    change.accept(record);
    final byte[] bytes = record.toString().getBytes(StandardCharsets.UTF_8);
    Files.write(cache.resolve("candidate.json"), bytes);
    Files.writeString(cache.resolve("candidate.sha256"), StudioCharacterGlb.sha256(bytes));
  }

  private static void rewriteSkin(final Path cache, final String entry, final Consumer<ByteBuffer> change) throws IOException {
    final byte[] bin = Files.readAllBytes(cache.resolve(entry + ".bin"));
    change.accept(ByteBuffer.wrap(bin).order(ByteOrder.LITTLE_ENDIAN));
    Files.write(cache.resolve(entry + ".bin"), bin);
    rewrite(cache, r -> r.getAsJsonObject(entry).addProperty("sha256", StudioCharacterGlb.sha256(bin)));
  }

  @Test
  void invalidContentIsRefusedEvenWithMatchingHashes(@TempDir final Path tmp) throws IOException {
    int run = 0;
    for(final String entry : List.of("source", "f2c", "optimizer")) {
      final List<Consumer<ByteBuffer>> changes = List.of(
        b -> b.putInt(0, 0),
        b -> b.putInt(4, 2),
        b -> b.putInt(8, VERTICES + 1),
        b -> b.putInt(12, 8),
        b -> b.putInt(16, JOINTS + 1),
        b -> b.putInt(20, JOINTS),
        b -> b.putInt(20, -1),
        b -> b.putFloat(20 + VERTICES * 16, Float.NaN),
        b -> b.putFloat(20 + VERTICES * 16, -0.5F),
        b -> b.putFloat(20 + VERTICES * 16, 0.25F));
      for(final Consumer<ByteBuffer> change : changes) {
        final Path intake = tmp.resolve("skin" + run++);
        rewriteSkin(stored(intake), entry, change);
        assertNull(load(intake), entry + " change " + run);
      }
    }
    final List<Consumer<JsonObject>> records = List.of(
      r -> r.addProperty("schema", 1),
      r -> r.remove("schema"),
      r -> r.addProperty("calibration_version", "12B.1-3"),
      r -> r.remove("optimizer"),
      r -> r.getAsJsonObject("source").remove("metrics"),
      r -> r.getAsJsonObject("f2c").remove("repair"),
      r -> r.getAsJsonObject("optimizer").getAsJsonObject("repair").remove("report"),
      r -> r.getAsJsonObject("optimizer").getAsJsonObject("repair").addProperty("method", "seam-aware"),
      r -> r.getAsJsonObject("optimizer").getAsJsonObject("repair").remove("edits"));
    for(final Consumer<JsonObject> change : records) {
      final Path intake = tmp.resolve("record" + run++);
      rewrite(stored(intake), change);
      assertNull(load(intake), "record change " + run);
    }
    final Path garbage = tmp.resolve("garbage");
    final Path cache = stored(garbage);
    Files.writeString(cache.resolve("candidate.json"), "{not json");
    Files.writeString(cache.resolve("candidate.sha256"), StudioCharacterGlb.sha256("{not json".getBytes(StandardCharsets.UTF_8)));
    assertNull(load(garbage), "malformed metadata");
  }

  @Test
  void aVersionOneCacheIsStaleAndIsReplaced(@TempDir final Path tmp) throws IOException {
    final Path cache = StudioRepairComparison.cacheDir(tmp);
    Files.createDirectories(cache);
    Files.writeString(cache.resolve("candidate.json"), "{\"key\":\"" + KEY + "\",\"calibration_version\":\"" + StudioCharacterCalibration.VERSION + "\",\"vertex_count\":3,\"joint_count\":2}");
    assertNull(load(tmp));
    StudioRepairComparison.store(tmp, comparison(), VERTICES, JOINTS);
    assertNotNull(load(tmp));
  }

  @Test
  void anInterruptedOrFailedSaveNeverServesAPartialCache(@TempDir final Path tmp) throws IOException {
    // A crash while building the folder aside leaves only a stage directory.
    final Path stageOnly = tmp.resolve("stage");
    final Path made = stored(stageOnly);
    Files.move(made, made.resolveSibling("." + StudioRepairComparison.DIR + ".publish-stage-crash"));
    assertNull(load(stageOnly));

    // A crash between the two renames leaves only the previous folder; the next save recovers and replaces it.
    final Path between = tmp.resolve("between");
    final Path cache = stored(between);
    Files.move(cache, AssetPublication.previous(cache));
    assertNull(load(between));
    StudioRepairComparison.store(between, comparison(), VERTICES, JOINTS);
    assertNotNull(load(between));
    assertFalse(AssetPublication.exists(AssetPublication.previous(cache)));

    // A save whose content does not verify changes nothing.
    final Path failed = tmp.resolve("failed");
    final Path kept = stored(failed);
    final String before = AssetPublication.revision(kept);
    final var good = comparison();
    final var bad = skin("Advanced Optimization", 0.7F, 30);
    bad.weights()[0] = Float.NaN;
    assertThrows(IOException.class, () -> StudioRepairComparison.store(failed,
      new StudioRepairComparison.Comparison(KEY, good.source(), good.f2c(), bad, good.report(), false, good.f2cRepair(), good.optimizerRepair()), VERTICES, JOINTS));
    assertEquals(before, AssetPublication.revision(kept));
    assertNotNull(load(failed));
  }

  @Test
  @Tag("filesystem-junction")
  void aRedirectedCacheFolderIsNeitherReadNorWritten(@TempDir final Path tmp) throws Exception {
    final Path elsewhere = tmp.resolve("elsewhere");
    final Path real = stored(elsewhere);
    final String before = AssetPublication.revision(real);
    final Path intake = Files.createDirectories(tmp.resolve("intake"));
    final Path link = StudioRepairComparison.cacheDir(intake);
    junction(link, real);
    try {
      assertNull(load(intake), "a junction must not be followed");
      assertThrows(IOException.class, () -> StudioRepairComparison.store(intake, comparison(), VERTICES, JOINTS));
      assertEquals(before, AssetPublication.revision(real), "the junction target is untouched");
    } finally {
      Files.delete(link);
    }
  }

  private static void junction(final Path link, final Path target) throws Exception {
    final Process p = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString()).redirectErrorStream(true).start();
    final String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertEquals(0, p.waitFor(), "could not create a junction: " + out);
  }

  /** The cache key names the solvers by version; a change to either solver must change its version. */
  @Test
  void theSolverSourcesMatchTheirAlgorithmVersions() throws IOException {
    assertEquals("weight-optimizer-s0-1", StudioRepairComparison.OPTIMIZER_ALGORITHM);
    assertEquals("seam-aware-f2c-1", StudioRepairComparison.REPAIR_ALGORITHM);
    assertEquals("9e6c24dbc6b621ac65578e6ecda2109a27d9e0cb26b61e9191f4983c1efb35ef", source("StudioWeightOptimizer"));
    assertEquals("bbdd7b87c0b1e1033fd1c267ece03d7d75295fbe0fb5712a986c1927603df1a6", source("StudioWeightRepair"));
  }

  private static String source(final String name) throws IOException {
    final String text = Files.readString(Path.of("src", "main", "java", "legend", "game", "posestudio", name + ".java")).replace("\r", "");
    return StudioCharacterGlb.sha256(text.getBytes(StandardCharsets.UTF_8));
  }
}
