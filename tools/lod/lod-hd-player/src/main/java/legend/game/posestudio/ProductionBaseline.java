package legend.game.posestudio;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Production baseline clips (Phase 8.1F.3C.2): ordinary battle clips whose poses were captured from the engine's production state by {@code ExportProductionPreview}, with the NATIVE clip identity kept and a
 * {@code production} provenance block. This class only reads that block: it never computes a production pose. {@link #validate} detects stale or incompatible captures (altered identity, other rig or prop,
 * recomputed identity digest mismatch, runtime corrections baked in, key-count mismatch) and reports fidelity limits.
 */
public final class ProductionBaseline {
  public static final String FORMAT = "hd-pose-studio-production-baseline";
  public static final String SUFFIX = ".production.anim.json";

  /** {@code errors}: the baseline must not be used (incompatible or tampered). {@code warnings}: usable, with the stated limit. */
  public record Check(List<String> errors, List<String> warnings) {
    public boolean ok() {
      return this.errors.isEmpty();
    }
  }

  record Reference(Path file, StudioClip clip, String label) { }

  private ProductionBaseline() { }

  public static boolean isProductionFile(final Path file) {
    return file.getFileName().toString().endsWith(SUFFIX);
  }

  /** The other baseline's file next to {@code file}: native {@code x.anim.json} <-> {@code x.production.anim.json}. */
  public static Path siblingFile(final Path file) {
    final String name = file.getFileName().toString();
    final String other = name.endsWith(SUFFIX) ? name.substring(0, name.length() - SUFFIX.length()) + ".anim.json" : name.endsWith(".anim.json") ? name.substring(0, name.length() - ".anim.json".length()) + SUFFIX : name;
    return file.resolveSibling(other);
  }

  /** Prefer a complete, clean production capture for Live Game authoring and prepared playback. */
  static Reference liveReference(final Path file, final StudioRig rig, final StudioWeapon weapon) throws IOException {
    final StudioClip baseline = PoseStudioView.readClip(rig, weapon, file);
    if(baseline.isProduction()) {
      return new Reference(file, baseline, completeCapture(baseline)
        ? "Production capture" : "Partial production capture. Uncaptured keys use the native reference.");
    }
    final Path capturedFile = siblingFile(file);
    if(capturedFile.equals(file) || !Files.isRegularFile(capturedFile)) {
      return new Reference(file, baseline, "Native reference. A production capture is unavailable.");
    }
    try {
      final StudioClip captured = PoseStudioView.readClip(rig, weapon, capturedFile);
      final Check check = validate(captured, rig, weapon, baseline, null);
      if(check.ok() && completeCapture(captured)) {
        return new Reference(capturedFile, captured, "Production capture");
      }
    } catch(final IOException | RuntimeException ignored) {
      // Continue from the verified native clip if the optional capture is stale or unreadable.
    }
    return new Reference(file, baseline, "Native reference. The production capture is incomplete or incompatible.");
  }

  private static boolean completeCapture(final StudioClip clip) {
    for(final JsonElement key : clip.production.getAsJsonArray("keys")) {
      final String status = str(key.getAsJsonObject(), "status");
      if(!status.equals("captured") && !status.equals("captured_duplicate_consistent")) {
        return false;
      }
    }
    return true;
  }

  /** The digest {@code ExportProductionPreview.identityDigest} computes: every field that makes a capture stale or incompatible, plus the per-key status string. */
  public static String identityDigest(final JsonObject p) {
    final StringBuilder keys = new StringBuilder();
    for(final JsonElement e : p.getAsJsonArray("keys")) {
      final JsonObject k = e.getAsJsonObject();
      keys.append(k.get("key").getAsInt()).append(':').append(k.get("status").getAsString()).append(':').append(k.get("samples").getAsInt()).append(';');
    }
    final String s = "native_keyframe_fingerprint=" + p.get("native_keyframe_fingerprint").getAsString() + "\nnative_clip_sha256=" + p.get("native_clip_sha256").getAsString() + "\nrig_bind_sha256="
      + p.get("rig_bind_sha256").getAsString() + "\nweapon_manifest_sha256=" + p.get("weapon_manifest_sha256").getAsString() + "\nskin=" + p.get("skin_mode").getAsString() + "\nproduction_corrections="
      + p.get("production_corrections_identity").getAsString() + "\ncapture_sha256=" + p.get("capture_sha256").getAsString() + "\ndraws_sha256=" + p.get("draws_sha256").getAsString() + "\nengine_head="
      + p.get("engine_head").getAsString() + "\nkeys=" + keys;
    final StringBuilder details = new StringBuilder();
    if(p.has("rig_calibration_fingerprint")) {
      details.append("\nrig_calibration_fingerprint=").append(str(p, "rig_calibration_fingerprint")).append("\nskin_joint_offsets=");
      for(final JsonElement key : p.getAsJsonArray("keys")) {
        details.append(key.getAsJsonObject().get("skin_joint_offsets_m")).append(';');
      }
    }
    return sha256((s + details).getBytes(StandardCharsets.UTF_8));
  }

  public static String sha256(final byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch(final java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static String albertCalibrationProblem(final StudioClip clip, final StudioRig rig) {
    if(!clip.isProduction() || !clip.isBattle() || !"albert".equalsIgnoreCase(rig.character)) {
      return null;
    }
    final String recorded = clip.calibrationFingerprint();
    final boolean matches = recorded == null
      ? legend.game.combat.hd.BattleCalibrationFingerprint.allowsLegacy(rig.character, rig.calibrationFingerprint, rig.imported)
      : recorded.equals(rig.calibrationFingerprint);
    return matches ? null : "Captured for a different Albert battle calibration. Open its matching rig and capture.";
  }

  /**
   * @param production                 the clip to check (a clip without a production block is reported as an error)
   * @param rig                        the loaded rig (its bind.json hash must be the one the capture was made for)
   * @param weapon                     the loaded prop (nullable); its manifest hash must match the captured prop
   * @param nativeClip                 the native clip of the same animation (nullable); identity and key count must agree
   * @param currentCorrectionsIdentity the identity of the production anatomy corrections the engine would use now (nullable = unknown); a difference means the capture is stale
   */
  public static Check validate(final StudioClip production, final StudioRig rig, final StudioWeapon weapon, final StudioClip nativeClip, final String currentCorrectionsIdentity) {
    final List<String> errors = new ArrayList<>(), warnings = new ArrayList<>();
    final JsonObject p = production.production;
    if(!production.isProduction() || p == null) {
      errors.add("not a production baseline clip");
      return new Check(errors, warnings);
    }
    final String calibrationProblem = albertCalibrationProblem(production, rig);
    if(calibrationProblem != null) {
      errors.add(calibrationProblem);
    }
    try {
      if(!FORMAT.equals(str(p, "format")) || p.get("version").getAsInt() != 1) {
        errors.add("unsupported production baseline format/version");
        return new Check(errors, warnings);
      }
      if(!identityDigest(p).equals(str(p, "production_identity_sha256"))) {
        errors.add("production identity digest mismatch (the file was edited or is corrupt)");
      }
      if(!production.keyframeFingerprint.equals(str(p, "native_keyframe_fingerprint")) || !production.clipSha.equals(str(p, "native_clip_sha256")) || !production.nativeModelSha.equals(str(p, "native_model_sha256"))) {
        errors.add("clip identity fields differ from the native identity recorded at capture time");
      }
      if(production.keyframeFingerprint.isEmpty()) {
        errors.add("no native keyframe fingerprint");
      }
      if(!"disabled".equals(str(p, "studio_runtime_corrections"))) {
        errors.add("captured with LOD Character Studio runtime corrections enabled (the baseline would contain them)");
      }
      final String bindSha = sha256(Files.readAllBytes(rig.rigDir.resolve("bind.json")));
      if(!bindSha.equals(str(p, "rig_bind_sha256"))) {
        errors.add("captured for a different rig bind (bind.json hash differs)");
      }
      final String weaponSha = str(p, "weapon_manifest_sha256");
      if(weapon != null && !"none".equals(weaponSha) && !weapon.manifestSha256.equals(weaponSha)) {
        errors.add("captured with a different weapon prop (manifest hash differs)");
      } else if(weapon == null && !"none".equals(weaponSha)) {
        warnings.add("no weapon loaded: the captured weapon poses cannot be shown");
      }
      final JsonArray keys = p.getAsJsonArray("keys");
      if(keys.size() != production.keyframeCount()) {
        errors.add("key status list (" + keys.size() + ") does not match the clip's " + production.keyframeCount() + " keys");
      }
      if(nativeClip != null) {
        if(!nativeClip.keyframeFingerprint.equals(production.keyframeFingerprint) || !nativeClip.clipSha.equals(production.clipSha) || nativeClip.keyframeCount() != production.keyframeCount()) {
          errors.add("the native clip is not the animation this baseline was captured from");
        }
      }
      if(currentCorrectionsIdentity != null && !currentCorrectionsIdentity.equals(str(p, "production_corrections_identity"))) {
        errors.add("stale: the production corrections payload changed since the capture");
      }
      final List<Integer> fallback = new ArrayList<>();
      for(final JsonElement e : keys) {
        if(e.getAsJsonObject().get("status").getAsString().startsWith("native_fallback")) {
          fallback.add(e.getAsJsonObject().get("key").getAsInt());
        }
      }
      if(!fallback.isEmpty()) {
        warnings.add("keys " + fallback + " were not captured and show the NATIVE pose");
      }
      final JsonObject limits = p.getAsJsonObject("limits");
      if(p.has("rig_calibration_fingerprint")) {
        if(!"DQS".equals(str(p, "skin_mode")) || !production.isBattle() || rig.bindVersion != 3 || rig.imported
          || !rig.character.equalsIgnoreCase(production.character) || !rig.sourceSha.equals(production.sourceSha)
          || !str(p, "rig_calibration_fingerprint").matches("[0-9a-f]{64}") || !rig.calibrationFingerprint.equals(str(p, "rig_calibration_fingerprint"))
          || !rig.calibrationFingerprint.equals(production.calibrationFingerprint()) || !rig.nativeModelSha.equals(production.nativeModelSha)
          || !production.nativeModelSha.matches("[0-9a-f]{64}") || !production.clipSha.matches("[0-9a-f]{64}") || !production.keyframeFingerprint.matches("[0-9a-f]{64}")
          || !str(p, "capture_sha256").matches("[0-9a-f]{64}") || !str(p, "draws_sha256").matches("[0-9a-f]{64}") || !str(p, "engine_head").matches("[0-9a-f]{40}")
          || !str(p, "production_corrections_identity").matches("[0-9a-f]{64}") || !("none".equals(weaponSha) || weaponSha.matches("[0-9a-f]{64}"))) {
          errors.add("DQS capture identity does not match the source, native animation, calibration or production configuration");
        } else {
          readSkinJointOffsets(p, rig);
          warnings.add("Studio uses captured skin-joint offsets and dual-quaternion deformation. It computes display normals from the deformed mesh. Authored corrections can affect production stages differently.");
        }
      } else if("DQS".equals(str(p, "skin_mode"))) {
        warnings.add("UNSUPPORTED PREVIEW FIDELITY: this capture uses dual quaternions and lacks verified skinning provenance. Studio uses linear blend skinning.");
      }
      if(limits != null && limits.get("fractional_draws_not_used").getAsInt() > 0) {
        warnings.add(limits.get("fractional_draws_not_used").getAsInt() + " fractional (interpolated) production draws were not used; Studio interpolates between production keys");
      }
    } catch(final IOException | RuntimeException e) {
      errors.add("unreadable production block: " + e);
    }
    return new Check(errors, warnings);
  }

  private static String str(final JsonObject o, final String key) {
    return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
  }

  static Vector3f[][] verifiedSkinJointOffsets(final StudioClip clip, final StudioRig rig) {
    if(!clip.isProduction() || clip.production == null || !clip.production.has("rig_calibration_fingerprint")
      || !validate(clip, rig, null, null, null).ok()) {
      return null;
    }
    return readSkinJointOffsets(clip.production, rig);
  }

  private static Vector3f[][] readSkinJointOffsets(final JsonObject production, final StudioRig rig) {
    final JsonArray keys = production.getAsJsonArray("keys");
    final Vector3f[][] offsets = new Vector3f[keys.size()][];
    for(int key = 0; key < keys.size(); key++) {
      final JsonObject entry = keys.get(key).getAsJsonObject();
      final int samples = entry.get("samples").getAsInt();
      final String status = str(entry, "status");
      final boolean captured = status.equals("captured") || status.equals("captured_duplicate_consistent");
      final boolean validStatus = switch(status) {
        case "captured" -> samples == 1;
        case "captured_duplicate_consistent", "native_fallback_ambiguous" -> samples > 1;
        case "native_fallback_missing" -> samples == 0;
        default -> false;
      };
      if(entry.get("key").getAsInt() != key || !validStatus || captured != entry.has("skin_joint_offsets_m")) {
        throw new IllegalArgumentException("DQS capture key status and skin-joint offsets differ");
      }
      if(!captured) {
        continue;
      }
      final Vector3f[] row = new Vector3f[rig.jointCount];
      offsets[key] = row;
      for(final var offset : entry.getAsJsonObject("skin_joint_offsets_m").entrySet()) {
        final int joint = rig.indexOf(offset.getKey());
        final JsonArray v = offset.getValue().getAsJsonArray();
        if(joint < 0 || rig.parents[joint] < 0 || v.size() != 3) {
          throw new IllegalArgumentException("Invalid captured skin-joint offset for " + offset.getKey());
        }
        final Vector3f delta = new Vector3f(v.get(0).getAsFloat(), v.get(1).getAsFloat(), v.get(2).getAsFloat());
        if(!delta.isFinite()) {
          throw new IllegalArgumentException("Nonfinite captured skin-joint offset for " + offset.getKey());
        }
        row[joint] = delta;
      }
    }
    return offsets;
  }

  /** Null for unavailable capture data. An empty string is a recorded draw without a holder. */
  static String capturedHolderAt(final StudioClip clip, final float keyPos) {
    if(!clip.isProduction() || clip.production == null) {
      return null;
    }
    final JsonArray keys = clip.production.getAsJsonArray("keys");
    final float pos = Math.max(0f, Math.min(keyPos, clip.keyframeCount() - 1));
    final String first = capturedHolder(keys, (int)Math.floor(pos));
    return first != null && first.equals(capturedHolder(keys, (int)Math.ceil(pos))) ? first : null;
  }

  private static String capturedHolder(final JsonArray keys, final int key) {
    if(keys == null || key >= keys.size() || !keys.get(key).isJsonObject()) {
      return null;
    }
    final JsonObject draw = keys.get(key).getAsJsonObject();
    if(!str(draw, "status").startsWith("captured") || !str(draw, "key").equals(Integer.toString(key))) {
      return null;
    }
    return switch(str(draw, "holder")) {
      case "0" -> "RightHand";
      case "1" -> "LeftHand";
      case "-1" -> "";
      default -> null;
    };
  }

  /** One-line summary for the Battle tab. */
  public static String describe(final StudioClip clip) {
    if(!clip.isProduction() || clip.production == null) {
      return "Baseline: NATIVE (decoded native animation, no production stages)";
    }
    final JsonObject p = clip.production;
    return "Baseline: PRODUCTION (captured engine state, " + str(p, "skin_mode") + ", " + p.get("keys_captured").getAsInt() + "/" + clip.keyframeCount() + " keys, identity " + str(p, "production_identity_sha256").substring(0, 12) + ")";
  }
}
