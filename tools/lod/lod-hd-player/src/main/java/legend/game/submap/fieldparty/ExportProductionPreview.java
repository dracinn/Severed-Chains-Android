package legend.game.submap.fieldparty;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import legend.game.combat.hd.BattleCalibrationFingerprint;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.types.Keyframe0c;
import legend.game.types.TmdAnimationFile;
import legend.game.unpacker.FileData;
import legend.game.unpacker.Unpacker;
import org.joml.Matrix3f;
import org.joml.Vector3f;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Phase 8.1F.3C.2 offline tool (no game, no GL): turns a real battle capture of the PRODUCTION state (HdBattleCapture {@code capture.bin} + {@code capture.bin.draws.csv}, taken with Pose Studio runtime
 * corrections disabled) into a Pose Studio baseline clip. Uses the engine's own captured joint affines, never a re-implementation of a production stage. The output is the NATIVE clip file
 * ({@code ExportBattleAnimation} output) with the captured keys' poses replaced; every native identity field ({@code clip_sha256}, {@code keyframe_fingerprint}, {@code native_model_sha256}, ...) is kept
 * byte for byte, and a {@code production} block records how the baseline was made so Studio can detect stale or incompatible captures. Samples are never invented: a key without a whole-key draw is
 * {@code native_fallback}, a key whose repeated draws disagree is {@code ambiguous} (also native fallback), identical repeats are counted. Fractional (interpolated) and loop-wrap draws are counted, not used.
 *
 * <p>Usage: {@code --rig <dir> --character <c> --native-clip <native .anim.json> --anim <native clip file> --capture <capture.bin> --out <file> [--weapon <prop dir>] [--engine-head <sha>] [--tag <t>] [--strict]}.
 */
public final class ExportProductionPreview {
  public static final String FORMAT = "hd-pose-studio-production-baseline";
  private static final Matrix3f FLIP = new Matrix3f().scaling(1f, -1f, -1f);
  private static final float JOINT_TOLERANCE = 1e-3f;   // native units; repeats of the same key are produced by identical code on identical inputs

  private record Rec(int index, int hash, int keys, int counter, int sub, float[] joints) { }

  private record Meta(int index, int keys, int counter, int sub, float drawKeyPos, boolean propVisible, boolean propDrawn, int holder, float[] root, float[] weapon, String fingerprint) { }

  private ExportProductionPreview() { }

  public static void main(final String[] args) throws Exception {
    Path rigDir = null, nativeClip = null, anim = null, capture = null, out = null, weaponDir = null;
    String character = null, head = "unknown", tag = "";
    boolean strict = false;
    for(int i = 0; i < args.length; i++) {
      final String f = args[i];
      if(f.equals("--strict")) {
        strict = true;
        continue;
      }
      if(i + 1 >= args.length) {
        throw new IllegalArgumentException("Missing value for " + f);
      }
      final String v = args[++i];
      switch(f) {
        case "--rig" -> rigDir = Path.of(v);
        case "--character" -> character = v;
        case "--native-clip" -> nativeClip = Path.of(v);
        case "--anim" -> anim = Path.of(v);
        case "--capture" -> capture = Path.of(v);
        case "--out" -> out = Path.of(v);
        case "--weapon" -> weaponDir = v.isBlank() ? null : Path.of(v);
        case "--engine-head" -> head = v;
        case "--tag" -> tag = v;
        default -> throw new IllegalArgumentException("Unknown argument: " + f);
      }
    }
    if(rigDir == null || character == null || nativeClip == null || anim == null || capture == null || out == null) {
      throw new IllegalArgumentException("Usage: --rig <dir> --character <c> --native-clip <file> --anim <file> --capture <capture.bin> --out <file> [--weapon <dir>] [--engine-head <sha>] [--tag <t>] [--strict]");
    }
    final Path destination = out.toAbsolutePath().normalize();
    rejectRetailDestination(destination);
    Path existing = destination;
    while(existing != null && !Files.exists(existing)) {
      existing = existing.getParent();
    }
    if(existing != null) {
      rejectRetailDestination(existing.toRealPath());
    }
    final int code = run(rigDir, character, nativeClip, anim, capture, out, weaponDir, head, tag, strict);
    System.exit(code);
  }

  private static void rejectRetailDestination(final Path destination) {
    for(Path folder = destination; folder != null; folder = folder.getParent()) {
      if(folder.getFileName() != null && "Severed_Chains_Windows".equalsIgnoreCase(folder.getFileName().toString())
        || Files.isRegularFile(folder.resolve("files/SCUS_944.91")) || Files.isRegularFile(folder.resolve("SCUS_944.91"))) {
        throw new IllegalArgumentException("Write the preview outside the game installation and extracted retail files.");
      }
    }
  }

  static int run(final Path rigDir, final String character, final Path nativeClipFile, final Path animFile, final Path captureFile, final Path outFile, final Path weaponDir, final String head, final String tag,
    final boolean strict) throws Exception {
    final byte[] bindBytes = Files.readAllBytes(rigDir.resolve("bind.json"));
    final JsonObject bind = JsonParser.parseString(new String(bindBytes, StandardCharsets.UTF_8)).getAsJsonObject();
    final String sourceSha = bind.get("source_sha256").getAsString();
    final JsonObject clip = JsonParser.parseString(Files.readString(nativeClipFile)).getAsJsonObject();
    if(clip.has("baseline") && !clip.get("baseline").getAsString().equals("native")) {
      throw new IOException("The source clip is not a native clip");
    }
    if(!clip.get("source_sha256").getAsString().equals(sourceSha) || !clip.has("keyframe_fingerprint")) {
      throw new IOException("Native clip does not belong to this rig or has no keyframe fingerprint");
    }

    final byte[] animBytes = Files.readAllBytes(animFile);
    FileData fd = new FileData(animBytes);
    if(fd.size() >= 8 && fd.readInt(0x4) == 0x1a455042) {
      fd = new FileData(Unpacker.decompress(fd));
    }
    final TmdAnimationFile anim = new TmdAnimationFile(fd);
    final int keyCount = anim.partTransforms_10.length;
    final String fingerprint = BattleAnimationCorrection.fingerprint(anim.partTransforms_10);
    if(!fingerprint.equals(clip.get("keyframe_fingerprint").getAsString()) || clip.getAsJsonArray("keyframes").size() != keyCount) {
      throw new IOException("The native animation file does not match the native clip (fingerprint or key count)");
    }
    final int clipHash = clipHash(anim.partTransforms_10[0]);

    final TrellisMeshData mesh = TrellisMeshData.read(rigDir.resolve("mesh.trls"));
    final FieldPartyRigSkin skin = new FieldPartyRigSkin(mesh.vertices(), rigDir, sourceSha);
    if(clip.has(BattleCalibrationFingerprint.KEY) && !skin.calibrationFingerprint().equals(clip.get(BattleCalibrationFingerprint.KEY).getAsString())) {
      throw new IOException("The native clip belongs to a different calibrated body");
    }
    final int n = skin.joints();
    final float scale = skin.scale();
    final int[] order = skin.jointOrder();
    final Matrix3f[] frames = PoseStudioFieldPose.buildFrames(skin, order);
    final JsonArray pv = bind.getAsJsonArray("source_pivots");
    final Vector3f[] pivots = new Vector3f[n];
    for(int j = 0; j < n; j++) {
      pivots[j] = vec(pv.get(j).getAsJsonArray());
    }
    final Vector3f rootTarget = vec(bind.getAsJsonArray("root_target"));
    int rootJoint = -1;
    for(int j = 0; j < n; j++) {
      if(skin.parentOf(j) < 0) {
        rootJoint = j;
      }
    }
    final Vector3f origin = new Vector3f(rootTarget.x - pivots[rootJoint].x * scale, rootTarget.y + pivots[rootJoint].y * scale, rootTarget.z + pivots[rootJoint].z * scale);

    // ---- the capture and its metadata sidecar -------------------------------------------------------------------------------------------------------------
    final Path drawsFile = Path.of(captureFile + ".draws.csv");
    if(!Files.exists(drawsFile)) {
      throw new IOException("Capture has no .draws.csv metadata sidecar (taken before Phase 8.1F.3C.2 or without it): " + drawsFile);
    }
    final List<String> metaLines = Files.readAllLines(drawsFile);
    final Map<String, String> header = new TreeMap<>();
    final List<Meta> metas = new ArrayList<>();
    for(final String line : metaLines) {
      if(line.startsWith("#")) {
        final int eq = line.indexOf('=');
        if(eq > 0) {
          header.put(line.substring(1, eq), line.substring(eq + 1));
        }
      } else if(!line.isBlank() && !line.startsWith("index,")) {
        final String[] p = line.split(",", -1);
        final float[] root = new float[12], weapon = new float[12];
        for(int i = 0; i < 12; i++) {
          root[i] = Float.parseFloat(p[9 + i]);
          weapon[i] = Float.parseFloat(p[21 + i]);
        }
        metas.add(new Meta(Integer.parseInt(p[0]), Integer.parseInt(p[2]), Integer.parseInt(p[3]), Integer.parseInt(p[4]), Float.parseFloat(p[5]), Boolean.parseBoolean(p[6]), Boolean.parseBoolean(p[7]),
          Integer.parseInt(p[8]), root, weapon, p.length > 36 ? p[36] : ""));
      }
    }
    if(!"disabled".equals(header.get("studio_runtime_corrections")) || !"0".equals(header.get("anim_correction_count"))) {
      throw new IOException("The capture was taken with Pose Studio runtime corrections enabled; a production baseline must be captured with them disabled");
    }
    if(!"hd-battle-capture-draws".equals(header.get("format")) || !"1".equals(header.get("version")) || !character.equalsIgnoreCase(header.getOrDefault("character", ""))) {
      throw new IOException("Unsupported capture metadata (format/version/character): " + header);
    }
    final String skinMode = header.getOrDefault("skin", "?");
    final String correctionsId = header.getOrDefault("production_corrections", "?");
    final String capturedCalibration = header.get("calibration_fingerprint");
    final boolean identifiedCapture = capturedCalibration != null;
    if(identifiedCapture && (!capturedCalibration.matches("[0-9a-f]{64}") || !capturedCalibration.equals(skin.calibrationFingerprint())
      || !capturedCalibration.equals(readString(clip, BattleCalibrationFingerprint.KEY))
      || !ExportBattleAnimation.sha256(animBytes).equals(readString(clip, "clip_sha256"))
      || !readString(bind, "native_sha256").equals(readString(clip, "native_model_sha256"))
      || !readString(clip, "native_model_sha256").matches("[0-9a-f]{64}")
      || !(("LBS".equals(skinMode) && "none".equals(correctionsId)) || (("LBS".equals(skinMode) || "DQS".equals(skinMode)) && correctionsId.matches("[0-9a-f]{64}"))))) {
      throw new IOException("Capture has missing or incompatible body, native clip, or production skinning identity");
    }
    final boolean verifiedDqs = identifiedCapture && "DQS".equals(skinMode) && head.matches("[0-9a-f]{40}");

    final List<Rec> recs = new ArrayList<>();
    try(var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(captureFile), 1 << 20))) {
      if(in.readInt() != 0x43415048 || in.readInt() != 1) {
        throw new IOException("Unsupported battle capture header");
      }
      final int parts = in.readInt(), joints = in.readInt();
      if(joints != n || parts != anim.modelPartCount_0c) {
        throw new IOException("Capture mesh joint or native part count differs from the rig or clip");
      }
      int index = 0;
      while(true) {
        try {
          in.readInt();
        } catch(final java.io.EOFException e) {
          break;
        }
        final int hash = in.readInt(), keys = in.readInt(), key = in.readInt(), sub = in.readInt();
        for(int i = 0; i < parts * 12; i++) {
          in.readFloat();
        }
        final float[] j = new float[joints * 12];
        for(int i = 0; i < j.length; i++) {
          j[i] = in.readFloat();
          if(!Float.isFinite(j[i])) {
            throw new IOException("Nonfinite battle capture affine");
          }
        }
        recs.add(new Rec(index++, hash, keys, key, sub, j));
      }
    } catch(final java.io.EOFException e) {
      // truncated tail: keep what was read
    }
    if(recs.size() != metas.size()) {
      throw new IOException("Capture records (" + recs.size() + ") and metadata rows (" + metas.size() + ") differ: the files do not belong together");
    }
    for(int i = 0; i < recs.size(); i++) {
      final Rec r = recs.get(i);
      final Meta m = metas.get(i);
      if(m.index != i || r.keys != m.keys || r.counter != m.counter || r.sub != m.sub) {
        throw new IOException("Capture record " + i + " does not match its metadata row (clip keys / counter / sub)");
      }
    }

    // ---- sample selection ---------------------------------------------------------------------------------------------------------------------------------
    final List<List<Integer>> samples = new ArrayList<>();
    for(int k = 0; k < keyCount; k++) {
      samples.add(new ArrayList<>());
    }
    int ofClip = 0, fractional = 0, wrap = 0;
    for(final Rec r : recs) {
      if(r.hash != clipHash || r.keys != keyCount) {
        continue;
      }
      final Meta m = metas.get(r.index);
      if(identifiedCapture && !m.fingerprint.matches("[0-9a-f]{64}")) {
        throw new IOException("Matching draw is missing its decoded native clip fingerprint");
      }
      if(identifiedCapture && !fingerprint.equals(m.fingerprint)) {
        continue;
      }
      ofClip++;
      if(r.counter == 0 && r.sub > 0) {
        wrap++;   // loop-restart wrap segment (last key toward first): not a key pose
        continue;
      }
      final float pos = m.drawKeyPos;
      if(Math.abs(pos - Math.round(pos)) > 1e-4f) {
        fractional++;
        continue;
      }
      final int key = Math.round(pos);
      if(key < 0 || key >= keyCount) {
        throw new IOException("Draw key position outside the clip: " + pos);
      }
      samples.get(key).add(r.index);
    }

    final JsonArray keysStatus = new JsonArray();
    final JsonArray keyframes = clip.getAsJsonArray("keyframes");
    int captured = 0, missing = 0, ambiguous = 0, duplicates = 0;
    final StringBuilder statusDigest = new StringBuilder();
    final StringBuilder report = new StringBuilder();
    for(int k = 0; k < keyCount; k++) {
      final List<Integer> s = samples.get(k);
      final JsonObject st = new JsonObject();
      st.addProperty("key", k);
      st.addProperty("samples", s.size());
      String status;
      if(s.isEmpty()) {
        status = "native_fallback_missing";
        missing++;
      } else {
        status = s.size() > 1 ? "captured_duplicate_consistent" : "captured";
        final Rec first = recs.get(s.get(0));
        final Meta firstMeta = metas.get(s.get(0));
        for(int i = 1; i < s.size(); i++) {
          final Rec o = recs.get(s.get(i));
          final Meta om = metas.get(s.get(i));
          double d = 0;
          for(int x = 0; x < first.joints.length; x++) {
            d = Math.max(d, Math.abs(first.joints[x] - o.joints[x]));
          }
          if(d > JOINT_TOLERANCE || om.propDrawn != firstMeta.propDrawn || om.holder != firstMeta.holder || om.propVisible != firstMeta.propVisible) {
            status = "native_fallback_ambiguous";
            report.append(String.format("key %d: %d repeated draws disagree (joint difference %.5f, holder %d/%d, visible %b/%b)%n", k, s.size(), d, firstMeta.holder, om.holder, firstMeta.propVisible, om.propVisible));
            break;
          }
        }
        if(status.equals("native_fallback_ambiguous")) {
          ambiguous++;
        } else {
          captured++;
          duplicates += s.size() > 1 ? 1 : 0;
          writeKey(keyframes.get(k).getAsJsonObject().getAsJsonObject("pose"), skin, order, frames, pivots, rootJoint, rootTarget, origin, scale, first, firstMeta);
          if(verifiedDqs) {
            st.add("skin_joint_offsets_m", skinJointOffsets(skin, pivots, scale, first.joints));
          }
          st.addProperty("holder", firstMeta.holder);
          st.addProperty("prop_visible", firstMeta.propVisible);
          st.addProperty("prop_drawn", firstMeta.propDrawn);
          st.addProperty("capture_counter", first.counter);
        }
      }
      st.addProperty("status", status);
      keysStatus.add(st);
      statusDigest.append(k).append(':').append(status).append(':').append(s.size()).append(';');
    }
    if(missing > 0) {
      report.append("missing whole-key samples (kept native, flagged): ");
      for(int k = 0; k < keyCount; k++) {
        if(samples.get(k).isEmpty()) {
          report.append(k).append(' ');
        }
      }
      report.append('\n');
    }

    // ---- provenance --------------------------------------------------------------------------------------------------------------------------------------
    final String weaponSha = weaponDir == null ? "none" : ExportBattleAnimation.sha256(Files.readAllBytes(weaponDir.resolve("manifest.json")));
    final String bindSha = ExportBattleAnimation.sha256(bindBytes);
    final String captureSha = ExportBattleAnimation.sha256(Files.readAllBytes(captureFile)), drawsSha = ExportBattleAnimation.sha256(Files.readAllBytes(drawsFile));
    final JsonObject prod = new JsonObject();
    prod.addProperty("format", FORMAT);
    prod.addProperty("version", 1);
    prod.addProperty("native_clip_sha256", clip.has("clip_sha256") ? clip.get("clip_sha256").getAsString() : "");
    prod.addProperty("native_keyframe_fingerprint", fingerprint);
    prod.addProperty("native_model_sha256", clip.has("native_model_sha256") ? clip.get("native_model_sha256").getAsString() : "");
    prod.addProperty("rig_bind_sha256", bindSha);
    prod.addProperty("weapon_manifest_sha256", weaponSha);
    prod.addProperty("skin_mode", skinMode);
    prod.addProperty("production_corrections_identity", correctionsId);
    prod.addProperty("studio_runtime_corrections", header.get("studio_runtime_corrections"));
    prod.addProperty("engine_head", head);
    prod.addProperty("capture_tag", tag);
    prod.addProperty("capture_sha256", captureSha);
    prod.addProperty("draws_sha256", drawsSha);
    if(verifiedDqs) {
      prod.addProperty("rig_calibration_fingerprint", capturedCalibration);
    }
    prod.addProperty("clip_draws_in_capture", ofClip);
    prod.addProperty("keys_captured", captured);
    prod.addProperty("keys_native_fallback_missing", missing);
    prod.addProperty("keys_native_fallback_ambiguous", ambiguous);
    prod.addProperty("keys_with_consistent_duplicates", duplicates);
    final JsonObject limits = new JsonObject();
    limits.addProperty("fractional_draws_not_used", fractional);
    limits.addProperty("loop_wrap_draws_not_used", wrap);
    limits.addProperty("interpolation", "Only whole-key draws are baseline keyframes. The engine interpolates the NATIVE pose and then applies its production stages at fractional draws; Studio interpolates between production keys (slerp). Fractional draws are counted here, not reproduced.");
    limits.addProperty("skinning", "DQS".equals(skinMode)
      ? verifiedDqs
        ? "Verified dual-quaternion skinning and captured skin-joint offsets. The viewport computes its own display normals."
        : "UNSUPPORTED PREVIEW FIDELITY: this capture uses dual quaternions and lacks verified calibration or engine revision. Studio uses linear blend skinning."
      : "Production skinning is linear blend skinning, identical to Studio's preview.");
    prod.add("limits", limits);
    prod.add("keys", keysStatus);
    final String identity = identityDigest(prod, statusDigest.toString());
    prod.addProperty("production_identity_sha256", identity);
    clip.addProperty("baseline", "production");
    clip.add("production", prod);
    ExportBattleAnimation.writeJson(outFile, clip);
    report.insert(0, String.format("Production baseline %s: %d keys, captured %d (duplicates consistent %d), missing %d, ambiguous %d; clip draws in capture %d, fractional %d, wrap %d; skin %s; corrections %s; identity %s%n",
      outFile, keyCount, captured, duplicates, missing, ambiguous, ofClip, fractional, wrap, skinMode, correctionsId, identity));
    Files.writeString(Path.of(outFile + ".report.txt"), report.toString());
    System.out.print(report);
    return strict && (missing > 0 || ambiguous > 0) ? 3 : 0;
  }

  /** The identity digest Studio recomputes ({@code ProductionBaseline.identityDigest}): every field that makes a capture stale or incompatible, plus the per-key status string. */
  static String identityDigest(final JsonObject p, final String statusDigest) {
    try {
      final String s = "native_keyframe_fingerprint=" + p.get("native_keyframe_fingerprint").getAsString() + "\nnative_clip_sha256=" + p.get("native_clip_sha256").getAsString() + "\nrig_bind_sha256="
        + p.get("rig_bind_sha256").getAsString() + "\nweapon_manifest_sha256=" + p.get("weapon_manifest_sha256").getAsString() + "\nskin=" + p.get("skin_mode").getAsString() + "\nproduction_corrections="
        + p.get("production_corrections_identity").getAsString() + "\ncapture_sha256=" + p.get("capture_sha256").getAsString() + "\ndraws_sha256=" + p.get("draws_sha256").getAsString() + "\nengine_head="
        + p.get("engine_head").getAsString() + "\nkeys=" + statusDigest;
      final String captureDetails = p.has("rig_calibration_fingerprint")
        ? "\nrig_calibration_fingerprint=" + p.get("rig_calibration_fingerprint").getAsString() + "\nskin_joint_offsets=" + offsetsDigestInput(p)
        : "";
      return ExportBattleAnimation.sha256((s + captureDetails).getBytes(StandardCharsets.UTF_8));
    } catch(final Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static String offsetsDigestInput(final JsonObject production) {
    final StringBuilder out = new StringBuilder();
    for(final var key : production.getAsJsonArray("keys")) {
      out.append(key.getAsJsonObject().get("skin_joint_offsets_m")).append(';');
    }
    return out.toString();
  }

  private static String readString(final JsonObject object, final String key) {
    return object.has(key) ? object.get(key).getAsString() : "";
  }

  /** Same hash HdBattleCapture writes per record: the first keyframe's part rotations and X translation. */
  static int clipHash(final Keyframe0c[] first) {
    int hash = 17;
    for(final var k : first) {
      hash = hash * 31 + Float.floatToIntBits(k.rotate_00.x) * 7 + Float.floatToIntBits(k.rotate_00.y) * 13 + Float.floatToIntBits(k.rotate_00.z) * 29 + Float.floatToIntBits(k.translate_06.x);
    }
    return hash;
  }

  private static Vector3f vec(final JsonArray a) {
    return new Vector3f(a.get(0).getAsFloat(), a.get(1).getAsFloat(), a.get(2).getAsFloat());
  }

  /** Replaces one clip key's pose with the captured production state (the exporter's own joint-mapping convention; full float precision, no rounding). */
  private static void writeKey(final JsonObject pose, final FieldPartyRigSkin skin, final int[] order, final Matrix3f[] frames, final Vector3f[] pivots, final int rootJoint, final Vector3f rootTarget,
    final Vector3f origin, final float scale, final Rec rec, final Meta meta) {
    writeBody(pose, skin, order, frames, pivots, rootJoint, rootTarget, scale, rec.joints);
    writeWeapon(pose, origin, scale, meta);
  }

  /** Parent-local translation that the skin-only rotation would otherwise lose during Studio FK. */
  static JsonObject skinJointOffsets(final FieldPartyRigSkin skin, final Vector3f[] pivots, final float scale, final float[] affines) {
    final JsonObject offsets = new JsonObject();
    for(int joint = 0; joint < pivots.length; joint++) {
      final int parent = skin.parentOf(joint);
      if(parent < 0) {
        continue;
      }
      final Vector3f delta = transformPivot(affines, joint, pivots[joint]).sub(transformPivot(affines, parent, pivots[parent])).div(scale);
      final int p = parent * 12;
      final Matrix3f invParent = new Matrix3f();
      for(int r = 0; r < 3; r++) {
        for(int c = 0; c < 3; c++) {
          invParent.set(r, c, affines[p + r * 4 + c] / scale);
        }
      }
      invParent.transform(delta).sub(pivots[joint]).add(pivots[parent]);
      // Below one micrometre the residual is ordinary float roundoff, well below clip pose precision.
      if(delta.lengthSquared() > 1e-12f) {
        final JsonArray vector = new JsonArray();
        vector.add(delta.x);
        vector.add(delta.y);
        vector.add(delta.z);
        offsets.add(skin.jointName(joint), vector);
      }
    }
    return offsets;
  }

  private static Vector3f transformPivot(final float[] affines, final int joint, final Vector3f pivot) {
    final int a = joint * 12;
    return new Vector3f(
      affines[a] * pivot.x + affines[a + 1] * pivot.y + affines[a + 2] * pivot.z + affines[a + 3],
      affines[a + 4] * pivot.x + affines[a + 5] * pivot.y + affines[a + 6] * pivot.z + affines[a + 7],
      affines[a + 8] * pivot.x + affines[a + 9] * pivot.y + affines[a + 10] * pivot.z + affines[a + 11]);
  }

  /**
   * Joint rotations and root offset of one captured pose in the exporter's own convention (full float precision). Shared by the offline production baseline export and the Phase 11B live pose capture,
   * so both produce identical values for the same rendered joint affines. {@code joints} holds the engine's joint affines, rows of four, in joint index order.
   */
  static void writeBody(final JsonObject pose, final FieldPartyRigSkin skin, final int[] order, final Matrix3f[] frames, final Vector3f[] pivots, final int rootJoint, final Vector3f rootTarget,
    final float scale, final float[] jointAffines) {
    final int n = skin.joints();
    final Matrix3f[] map = new Matrix3f[n];
    for(int j = 0; j < n; j++) {
      map[j] = new Matrix3f();
      for(int r = 0; r < 3; r++) {
        for(int c = 0; c < 3; c++) {
          map[j].set(c, r, jointAffines[j * 12 + r * 4 + c] / scale);   // affine rows of four: linear part includes the rig scale
        }
      }
    }
    final JsonObject joints = new JsonObject();
    for(final int j : order) {
      final int p = skin.parentOf(j);
      final Matrix3f local = p < 0 ? new Matrix3f(FLIP).mul(map[j]) : new Matrix3f(map[p]).transpose().mul(map[j]);
      final float[] e = capturedJointAngles(new Matrix3f(frames[j]).transpose().mul(local).mul(frames[j]));
      if(e[0] != 0 || e[1] != 0 || e[2] != 0) {
        final JsonArray a = new JsonArray();
        a.add(e[0]);
        a.add(e[1]);
        a.add(e[2]);
        joints.add(skin.jointName(j), a);
      }
    }
    pose.add("joints", joints);
    final float[] a = Arrays.copyOfRange(jointAffines, rootJoint * 12, rootJoint * 12 + 12);
    final Vector3f piv = pivots[rootJoint];
    final Vector3f rootPos = new Vector3f(a[0] * piv.x + a[1] * piv.y + a[2] * piv.z + a[3], a[4] * piv.x + a[5] * piv.y + a[6] * piv.z + a[7], a[8] * piv.x + a[9] * piv.y + a[10] * piv.z + a[11]);
    final JsonArray ro = new JsonArray();
    ro.add((rootPos.x - rootTarget.x) / scale);
    ro.add(-(rootPos.y - rootTarget.y) / scale);
    ro.add(-(rootPos.z - rootTarget.z) / scale);
    pose.add("root_offset_m", ro);
  }

  static float[] capturedJointAngles(final Matrix3f rotation) {
    final float[] angles = ExportBattleAnimation.eulerAngles(rotation);
    // The cosine terms preserve the small pitch displacement at the pole. A rounded sine alone
    // can report a much larger tilt after removing the scale from a captured affine.
    final double sinPitch = rotation.m20();
    if(Math.abs(sinPitch) >= 0.999999) {
      final double cosPitch = Math.hypot(rotation.m00(), rotation.m10());
      angles[1] = (float)Math.toDegrees(Math.atan2(sinPitch, cosPitch));
    }
    return angles;
  }

  private static void writeWeapon(final JsonObject pose, final Vector3f origin, final float scale, final Meta meta) {
    final JsonObject weapon = pose.has("weapon") ? pose.getAsJsonObject("weapon") : new JsonObject();
    weapon.addProperty("visible", meta.propVisible);
    if(meta.propDrawn) {
      // inverse of StudioWeaponMath.studioToWorld: R_studio = F * root^T * R_weapon * F, position = flip((root^-1 (p - t) - origin) / scale)
      final Matrix3f rootRot = rowMajor(meta.root), wRot = rowMajor(meta.weapon);
      final float wScale = new Vector3f(wRot.m00(), wRot.m10(), wRot.m20()).length();
      wRot.scale(1f / wScale);
      final Vector3f model = new Matrix3f(rootRot).transpose().transform(new Vector3f(meta.weapon[9] - meta.root[9], meta.weapon[10] - meta.root[10], meta.weapon[11] - meta.root[11]));
      final Matrix3f rs = new Matrix3f(FLIP).mul(new Matrix3f(rootRot).transpose()).mul(wRot).mul(FLIP);
      final float[] euler = ExportBattleAnimation.eulerAngles(rs);
      final JsonArray we = new JsonArray(), wp = new JsonArray();
      for(final float f : euler) {
        we.add(f);
      }
      wp.add((model.x - origin.x) / scale);
      wp.add(-(model.y - origin.y) / scale);
      wp.add(-(model.z - origin.z) / scale);
      weapon.add("euler", we);
      weapon.add("pos_m", wp);
    }
    pose.add("weapon", weapon);
  }

  private static Matrix3f rowMajor(final float[] m12) {
    final Matrix3f m = new Matrix3f();
    for(int r = 0; r < 3; r++) {
      for(int c = 0; c < 3; c++) {
        m.set(c, r, m12[r * 3 + c]);
      }
    }
    return m;
  }
}
