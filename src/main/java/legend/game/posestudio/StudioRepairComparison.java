package legend.game.posestudio;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * Weight Optimizer V3: computes the three skins of an imported character side by side (the model's own weights, the F.2C seam-aware repair, the optimizer) with the same measurements, without changing
 * the rig or any calibrated file, so the owner can compare them in the viewport before choosing. The comparison is cached in the intake folder ({@code optimizer-candidate/}) under a key that covers
 * every input of the computation; the cache is published as a whole and is used only when its record and all three skins verify. Accepting is a separate step ({@link StudioSkinPromotion}).
 */
final class StudioRepairComparison {
  static final String DIR = "optimizer-candidate";
  static final int SCHEMA = 2;
  /** Change these whenever {@link StudioWeightOptimizer} or {@link StudioWeightRepair} changes what it computes; a test pins them to the sources. */
  static final String OPTIMIZER_ALGORITHM = "weight-optimizer-s0-1";
  static final String REPAIR_ALGORITHM = "seam-aware-f2c-1";

  private static final String RECORD = "candidate.json";
  private static final String RECORD_HASH = "candidate.sha256";
  private static final long MAX_RECORD_BYTES = 64L << 20;
  private static final Gson GSON = new GsonBuilder().serializeSpecialFloatingPointValues().disableHtmlEscaping().create();

  record Metrics(int worstKeyTorn, int tornEdges, double longest, int openSeams, int divergingSeams, int collapsedWorst, int editedVertices) { }

  record SkinSet(String label, int[] joints, float[] weights, Metrics metrics) { }

  record Comparison(String key, SkinSet source, SkinSet f2c, SkinSet optimizer, StudioWeightOptimizer.Report report, boolean cached,
                    StudioCharacterCalibration.RepairRecord f2cRepair, StudioCharacterCalibration.RepairRecord optimizerRepair) {
    boolean candidateUsable() {
      return this.report != null && "applied".equals(this.report.state());
    }
  }

  /** Everything a comparison is computed from, as it is on disk now. {@code off} is the calibration with the model's own weights. */
  record Inputs(StudioCharacterIntake.Intake intake, boolean strayCleanup, StudioCharacterGlb.Model model, StudioCharacterMapper.Mapping mapping, StudioNativeProfiles.Profile profile,
                StudioNativeReference ref, StudioCharacterCalibration.Result off, List<StudioCharacterCalibration.MeasuredClip> clips, String key) {
    StudioCharacterCalibration.Options options(final StudioCharacterCalibration.RepairMode mode) {
      return new StudioCharacterCalibration.Options(this.strayCleanup, mode, this.intake.normalizeWeights);
    }
  }

  private StudioRepairComparison() { }

  static Inputs inputs(final Path intakeDir, final Path gameFiles) throws IOException {
    if(gameFiles == null) {
      throw new IOException("The game's extracted files were not found, so the original animations cannot be measured. Set -Dposestudio.gameFiles to the extracted files folder.");
    }
    final StudioCharacterIntake.Intake in = StudioCharacterIntake.open(intakeDir);
    final StudioCharacterProfile.Data old = StudioCharacterProfile.read(in.dir);
    final boolean stray = old != null ? old.strayCleanup : in.strayCleanup;
    final StudioCharacterGlb.Result read = StudioCharacterGlb.read(in.sourceCopy());
    if(!read.ok()) {
      throw new IOException("The stored model no longer validates: " + read.errors().get(0).message());
    }
    final StudioCharacterMapper.Mapping mapping = StudioCharacterMapper.map(read.model, in.resolutions);
    final StudioNativeProfiles.Profile profile = StudioNativeProfiles.byId(in.profileId);
    if(profile == null) {
      throw new IOException("The original character " + in.profileId + " is not a supported calibration target.");
    }
    final StudioNativeReference ref = StudioNativeReference.load(profile, gameFiles);
    final StudioCharacterCalibration.Result off = StudioCharacterCalibration.calibrate(read.model, mapping, profile, ref,
      new StudioCharacterCalibration.Options(stray, StudioCharacterCalibration.RepairMode.OFF, in.normalizeWeights));
    if(!off.ok()) {
      throw new IOException("Calibration is not possible, so there is nothing to compare.");
    }
    final List<StudioCharacterCalibration.MeasuredClip> clips = StudioCharacterCalibration.measuredClips(profile, ref);
    StudioOptimizerEligibility.requireStructure(read.model, mapping, profile, off, clips);
    final String key = key(read.model, mapping, profile, ref, stray, in.normalizeWeights, off, clips, StudioWeightOptimizer.DEFAULT);
    return new Inputs(in, stray, read.model, mapping, profile, ref, off, clips, key);
  }

  /**
   * Cache key (version 2): SHA-256 over a tagged, length-prefixed record of every input of the three skins and their measurements. Nothing depends on file times, map iteration order or
   * {@code toString()} output.
   */
  static String key(final StudioCharacterGlb.Model m, final StudioCharacterMapper.Mapping map, final StudioNativeProfiles.Profile profile, final StudioNativeReference ref,
                    final boolean strayCleanup, final boolean normalizeWeights, final StudioCharacterCalibration.Result off, final List<StudioCharacterCalibration.MeasuredClip> clips,
                    final StudioWeightOptimizer.Params prm) {
    final Canon c = new Canon();
    c.text("schema", "key_v2");
    c.text("calibration_version", StudioCharacterCalibration.VERSION);
    c.text("optimizer_algorithm", OPTIMIZER_ALGORITHM);
    c.text("repair_algorithm", REPAIR_ALGORITHM);
    // the imported model
    c.text("source_sha256", m.sha256);
    c.ints("counts", m.vertexCount, m.triangleCount, m.jointCount);
    c.floats("positions", m.positions);
    c.ints("indices", m.indices);
    c.doubles("pivots", m.pivots);
    c.ints("source_joints", m.joints);
    c.floats("source_weights", m.weights);
    // the joint mapping
    c.ints("parents", map.parents);
    c.ints("roles", map.role);
    c.ints("anchors", map.anchors);
    for(final String name : map.normalized) {
      c.text("joint_name", name);
    }
    // the original character
    c.text("profile", profile.id());
    c.text("profile_identity", profile.identityHash());
    c.ints("role_parts", profile.roleParts());
    c.ints("native_parts", profile.nativeParts(), profile.hipsPart());
    c.text("native_model", ref.modelSha256);
    c.text("native_fingerprint", ref.fingerprint);
    c.text("axes_mode", ref.spec.axesMode());
    c.ints("height_parts", ref.spec.heightParts());
    // calibration and the skin the repairs start from
    c.ints("flags", strayCleanup ? 1 : 0, normalizeWeights ? 1 : 0);
    c.doubles("calibration", off.scale, off.nativeBodyHeight, off.meshHeight, StudioCharacterGlb.WEIGHT_SUM_WARN, StudioCharacterGlb.WEIGHT_SUM_ERROR);
    c.doubles("axes", off.axes);
    c.doubles("bases", off.bases);
    c.doubles("root_target", off.rootTarget);
    c.doubles("hips_reference", off.hipsReference);
    c.ints("effective_joints", off.joints);
    c.floats("effective_weights", off.weights);
    // every optimizer parameter
    c.doubles("parameters", prm.alpha(), prm.beta(), prm.gamma(), prm.lo(), prm.hi(), prm.relTol());
    c.ints("parameter_limits", prm.supportK(), prm.poses(), prm.rounds(), prm.hopCap(), prm.rings(), prm.maxSweeps(), prm.capException() ? 1 : 0);
    // the animations, in the meter's order, including the catalogued ones it leaves out
    c.ints("clip_count", clips.size());
    for(final StudioCharacterCalibration.MeasuredClip clip : clips) {
      c.text("clip", clip.id());
      c.text("clip_sha256", clip.sha256() == null ? "" : clip.sha256());
      c.text("clip_problem", clip.problem());
      if(clip.clip() != null) {
        c.ints("clip_shape", clip.clip().partCount, clip.clip().totalFrames, clip.clip().bpe ? 1 : 0, clip.clip().poses.length);
        c.poses("poses", clip.clip().poses);
      }
    }
    return c.hex();
  }

  /** Canonical binary writer: every field is its tag, a type, an element count and the elements. */
  private static final class Canon {
    private final MessageDigest digest = digest();

    private void field(final String tag, final char type, final int count) {
      final byte[] name = tag.getBytes(StandardCharsets.UTF_8);
      this.digest.update(ByteBuffer.allocate(9 + name.length).putInt(name.length).put(name).put((byte)type).putInt(count).array());
    }

    void text(final String tag, final String value) {
      final byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
      this.field(tag, 'T', bytes.length);
      this.digest.update(bytes);
    }

    void ints(final String tag, final int... values) {
      this.field(tag, 'I', values.length);
      final ByteBuffer b = ByteBuffer.allocate(values.length * 4);
      b.asIntBuffer().put(values);
      this.digest.update(b);
    }

    void floats(final String tag, final float... values) {
      this.field(tag, 'F', values.length);
      final ByteBuffer b = ByteBuffer.allocate(values.length * 4);
      b.asFloatBuffer().put(values);
      this.digest.update(b);
    }

    void doubles(final String tag, final double... values) {
      this.field(tag, 'D', values.length);
      final ByteBuffer b = ByteBuffer.allocate(values.length * 8);
      b.asDoubleBuffer().put(values);
      this.digest.update(b);
    }

    void doubles(final String tag, final double[][] values) {
      this.field(tag, 'M', values.length);
      for(final double[] row : values) {
        this.doubles(tag, row);
      }
    }

    void poses(final String tag, final short[][][] values) {
      this.field(tag, 'P', values.length);
      for(final short[][] key : values) {
        this.field(tag, 'K', key.length);
        for(final short[] part : key) {
          this.field(tag, 'S', part.length);
          final ByteBuffer b = ByteBuffer.allocate(part.length * 2);
          b.asShortBuffer().put(part);
          this.digest.update(b);
        }
      }
    }

    String hex() {
      return HexFormat.of().formatHex(this.digest.digest());
    }

    private static MessageDigest digest() {
      try {
        return MessageDigest.getInstance("SHA-256");
      } catch(final NoSuchAlgorithmException e) {
        throw new IllegalStateException(e);
      }
    }
  }

  /**
   * Computes the comparison for a calibrated intake. Runs on the calling thread (call it off the JavaFX thread), reports progress as a fraction of the whole, and throws
   * {@link CancellationException} when {@code cancel} turns true (nothing is written in that case).
   */
  static Comparison compute(final Path intakeDir, final Path gameFiles, final StudioWeightOptimizer.Progress progress, final BooleanSupplier cancel) throws IOException {
    final Inputs in = inputs(intakeDir, gameFiles);
    final var m = in.model();
    final var cal = in.off();
    final Comparison cached = load(in.intake().dir, in.key(), m.vertexCount, m.jointCount);
    if(cached != null && same(cached.source().joints(), cached.source().weights(), cal.joints, cal.weights)) {
      note(progress, "Using the saved comparison", 1.0);
      return cached;
    }
    check(cancel);
    note(progress, "Measuring the original skin", 0.0);
    final StudioTearMeter meter = StudioCharacterCalibration.repairMeter(m, in.mapping(), in.profile(), in.ref(), cal);
    final SkinSet source = new SkinSet("Original Weights", cal.joints, cal.weights, metrics(meter, cal.joints, cal.weights, 0));
    check(cancel);
    // The repaired skins come from the same calibration code that Accept publishes, so what is previewed is exactly what Accept produces.
    note(progress, "Computing Conservative Repair for comparison", 0.06);
    final StudioCharacterCalibration.Result f2c = StudioCharacterCalibration.calibrate(m, in.mapping(), in.profile(), in.ref(), in.options(StudioCharacterCalibration.RepairMode.ON));
    final SkinSet f2cSet = new SkinSet("Conservative Repair", f2c.joints, f2c.weights, metrics(meter, f2c.joints, f2c.weights, f2c.repairEdits.size()));
    check(cancel);
    final StudioCharacterCalibration.Result o = StudioCharacterCalibration.calibrate(m, in.mapping(), in.profile(), in.ref(), in.options(StudioCharacterCalibration.RepairMode.OPTIMIZER),
      (phase, f) -> note(progress, phase, 0.12 + 0.82 * f), cancel);
    if(o.optimizerReport != null && o.optimizerReport.cancelled()) {
      throw new CancellationException("Cancelled; nothing was changed.");
    }
    note(progress, "Measuring Advanced Optimization", 0.96);
    final SkinSet opt = new SkinSet("Advanced Optimization", o.joints, o.weights, metrics(meter, o.joints, o.weights, o.repairEdits.size()));
    final Comparison c = new Comparison(in.key(), source, f2cSet, opt, o.optimizerReport, false, StudioCharacterCalibration.RepairRecord.of(f2c), StudioCharacterCalibration.RepairRecord.of(o));
    note(progress, "Done", 1.0);
    return c;
  }

  private static void check(final BooleanSupplier cancel) {
    if(cancel != null && cancel.getAsBoolean()) {
      throw new CancellationException("Cancelled; nothing was changed.");
    }
  }

  private static void note(final StudioWeightOptimizer.Progress p, final String phase, final double f) {
    if(p != null) {
      p.update(phase, Math.max(0, Math.min(1, f)));
    }
  }

  static Metrics metrics(final StudioTearMeter meter, final int[] joints, final float[] weights, final int edited) {
    final var tm = meter.measure(joints, weights).tearing();
    final var seam = meter.measureSeams(joints, weights);
    return new Metrics(tm.worstKeyEdges(), tm.tornEdges(), tm.longest(), seam.openGroups(), seam.divergingGroups(), StudioWeightOptimizer.collapsedWorst(meter, joints, weights), edited);
  }

  // ---------------------------------------------------------------- cache in the intake folder
  static Path cacheDir(final Path intakeDir) {
    return intakeDir.resolve(DIR);
  }

  /**
   * Saves the comparison (three skins in the runtime weights format plus a verified record). The folder is built aside, checked and renamed into place, so an interrupted save leaves either the
   * previous cache or none. Nothing outside {@code optimizer-candidate/} and its publication siblings is written.
   */
  static void store(final Path intakeDir, final Comparison c, final int vertexCount, final int jointCount) throws IOException {
    store(intakeDir, c, vertexCount, jointCount, null);
  }

  /** With {@code abandoned} a job whose result nobody wants any more writes nothing: it is asked just before the finished folder would replace the cache. */
  static void store(final Path intakeDir, final Comparison c, final int vertexCount, final int jointCount, final BooleanSupplier abandoned) throws IOException {
    AssetPublication.locked(cacheDir(intakeDir.toRealPath()), target -> {
      // A cache is derived data: after an interrupted save the newer folder stays and load() judges it.
      AssetPublication.recover(target, dir -> { }, dir -> { });
      AssetPublication.publish(target, AssetPublication.revision(target), stage -> write(stage, c, vertexCount, jointCount), stage -> {
        if(read(stage, c.key(), vertexCount, jointCount) == null) {
          throw new IOException("The comparison could not be saved: the written copy does not verify.");
        }
        check(abandoned);
      }, dir -> { });
      return null;
    });
  }

  private static void write(final Path dir, final Comparison c, final int vertexCount, final int jointCount) throws IOException {
    final JsonObject j = new JsonObject();
    j.addProperty("schema", SCHEMA);
    j.addProperty("key", c.key());
    j.addProperty("calibration_version", StudioCharacterCalibration.VERSION);
    j.addProperty("vertex_count", vertexCount);
    j.addProperty("joint_count", jointCount);
    j.add("source", writeSkin(dir, "source.bin", c.source(), null, vertexCount, jointCount));
    j.add("f2c", writeSkin(dir, "f2c.bin", c.f2c(), c.f2cRepair(), vertexCount, jointCount));
    j.add("optimizer", writeSkin(dir, "optimizer.bin", c.optimizer(), c.optimizerRepair(), vertexCount, jointCount));
    final byte[] record = j.toString().getBytes(StandardCharsets.UTF_8);
    Files.write(dir.resolve(RECORD), record);
    Files.writeString(dir.resolve(RECORD_HASH), StudioCharacterGlb.sha256(record), StandardCharsets.UTF_8);
  }

  private static JsonObject writeSkin(final Path dir, final String file, final SkinSet skin, final StudioCharacterCalibration.RepairRecord repair, final int vertexCount, final int jointCount) throws IOException {
    final byte[] bin = StudioCharacterCalibration.weightsBin(vertexCount, jointCount, skin.joints(), skin.weights());
    Files.write(dir.resolve(file), bin);
    final JsonObject o = new JsonObject();
    o.addProperty("bytes", bin.length);
    o.addProperty("sha256", StudioCharacterGlb.sha256(bin));
    o.add("metrics", GSON.toJsonTree(skin.metrics()));
    if(repair != null) {
      o.add("repair", GSON.toJsonTree(repair));
    }
    return o;
  }

  /** The cached comparison if it exists, verifies in full and has the given key and dimensions; null otherwise (a stale, incomplete, redirected or damaged cache is ignored, never used). */
  static Comparison load(final Path intakeDir, final String key, final int vertexCount, final int jointCount) {
    try {
      return read(cacheDir(intakeDir.toRealPath()), key, vertexCount, jointCount);
    } catch(final IOException e) {
      return null;
    }
  }

  private static Comparison read(final Path dir, final String key, final int vertexCount, final int jointCount) {
    try {
      AssetPublication.requirePlain(dir);
      final byte[] record = bytes(dir.resolve(RECORD), -1);
      if(!StudioCharacterGlb.sha256(record).equals(new String(bytes(dir.resolve(RECORD_HASH), 64), StandardCharsets.UTF_8))) {
        return null;
      }
      final JsonObject j = JsonParser.parseString(new String(record, StandardCharsets.UTF_8)).getAsJsonObject();
      if(j.get("schema").getAsInt() != SCHEMA || !key.equals(j.get("key").getAsString()) || !StudioCharacterCalibration.VERSION.equals(j.get("calibration_version").getAsString())
        || j.get("vertex_count").getAsInt() != vertexCount || j.get("joint_count").getAsInt() != jointCount) {
        return null;
      }
      final SkinSet s = skin(dir.resolve("source.bin"), "Original Weights", j.getAsJsonObject("source"), vertexCount, jointCount);
      final SkinSet f = skin(dir.resolve("f2c.bin"), "Conservative Repair", j.getAsJsonObject("f2c"), vertexCount, jointCount);
      final SkinSet o = skin(dir.resolve("optimizer.bin"), "Advanced Optimization", j.getAsJsonObject("optimizer"), vertexCount, jointCount);
      final StudioCharacterCalibration.RepairRecord fr = repair(j.getAsJsonObject("f2c"), "seam-aware");
      final StudioCharacterCalibration.RepairRecord or = repair(j.getAsJsonObject("optimizer"), "optimizer");
      if(s == null || f == null || o == null || fr == null || or == null || or.report() == null || or.report().state() == null || or.report().params() == null) {
        return null;
      }
      return new Comparison(key, s, f, o, or.report(), true, fr, or);
    } catch(final IOException | RuntimeException e) {
      return null;
    }
  }

  /** The bytes of a plain regular file; {@code expected} is the exact size, or -1 for the record. */
  private static byte[] bytes(final Path file, final long expected) throws IOException {
    AssetPublication.requirePlain(file);
    if(!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Not a regular file: " + file);
    }
    final long size = Files.size(file);
    if(expected >= 0 ? size != expected : size > MAX_RECORD_BYTES) {
      throw new IOException("Unexpected size: " + file);
    }
    return Files.readAllBytes(file);
  }

  private static StudioCharacterCalibration.RepairRecord repair(final JsonObject entry, final String method) {
    final StudioCharacterCalibration.RepairRecord r = GSON.fromJson(entry.get("repair"), StudioCharacterCalibration.RepairRecord.class);
    if(r == null || !method.equals(r.method()) || r.reason() == null || r.tearBefore() == null || r.tearAfter() == null || r.edits() == null) {
      return null;
    }
    for(final StudioCharacterCalibration.WeightEdit e : r.edits()) {
      if(e == null || e.oldJoints() == null || e.oldWeights() == null || e.newJoints() == null || e.newWeights() == null
        || e.oldJoints().length != 4 || e.oldWeights().length != 4 || e.newJoints().length != 4 || e.newWeights().length != 4) {
        return null;
      }
    }
    return r;
  }

  /** One skin file, checked against its recorded length and hash and then for header, dimensions, joint indices and weights. */
  private static SkinSet skin(final Path file, final String label, final JsonObject entry, final int vertices, final int jointCount) throws IOException {
    final long length = 20L + vertices * 32L;
    if(entry.get("bytes").getAsLong() != length) {
      return null;
    }
    final byte[] bin = bytes(file, length);
    if(!StudioCharacterGlb.sha256(bin).equals(entry.get("sha256").getAsString())) {
      return null;
    }
    final ByteBuffer b = ByteBuffer.wrap(bin).order(ByteOrder.LITTLE_ENDIAN);
    if(b.getInt(0) != 0x52574754 || b.getInt(4) != 1 || b.getInt(8) != vertices || b.getInt(12) != 4 || b.getInt(16) != jointCount) {
      return null;
    }
    final int[] j = new int[vertices * 4];
    final float[] w = new float[vertices * 4];
    for(int v = 0; v < vertices; v++) {
      double sum = 0;
      for(int k = 0; k < 4; k++) {
        final int i = v * 4 + k;
        j[i] = b.getInt(20 + i * 4);
        w[i] = b.getFloat(20 + vertices * 16 + i * 4);
        if(j[i] < 0 || j[i] >= jointCount || !Float.isFinite(w[i]) || w[i] < 0) {
          return null;
        }
        sum += w[i];
      }
      if(Math.abs(sum - 1) > StudioCharacterGlb.WEIGHT_SUM_ERROR) {
        return null;
      }
    }
    final Metrics m = GSON.fromJson(entry.get("metrics"), Metrics.class);
    return m == null ? null : new SkinSet(label, j, w, m);
  }

  /** True when two skins are bit-identical. */
  static boolean same(final int[] j1, final float[] w1, final int[] j2, final float[] w2) {
    return Arrays.equals(j1, j2) && Arrays.equals(w1, w2);
  }
}
