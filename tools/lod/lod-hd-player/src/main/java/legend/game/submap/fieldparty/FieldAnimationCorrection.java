package legend.game.submap.fieldparty;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import legend.game.Graphics;
import legend.game.types.Model124;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Generic data-driven runtime evaluator for HD Pose Studio {@code hd-pose-studio-correction} v1
 * ({@code *.animcorr.json}) packages. Evaluates multi-keyframe joint corrections, blend-in/hold/blend-out
 * ranges, easing, root offsets, grounding, and weapon attachment modes without character-specific Java code.
 */
public final class FieldAnimationCorrection {
  public static final int VERSION = 1;
  public static final String FORMAT = "hd-pose-studio-correction";

  public enum Easing {
    LINEAR,
    SMOOTHSTEP
  }

  public enum WeaponAttachMode {
    NATIVE,
    WORLD,
    HAND_RELATIVE
  }

  public enum Scope {
    SELECTED_JOINTS,
    SELECTED_REGION,
    FULL_BODY,
    WEAPON_ONLY,
    BODY_AND_WEAPON
  }

  private static final Set<String> TOP_KEYS = Set.of(
    "version", "format", "character", "source_sha256", "rig_dir",
    "native_model_sha256", "clip_sha256", "native_anim_file",
    "total_frames", "keyframe_count", "fps", "activation",
    "weapon_name", "hand_joint", "scope",
    "corrected_joints", "corrected_regions", "blend", "keyframes", "domain", "weapon_sha256",
    "calibration_fingerprint", "keyframe_fingerprint", "runtime_replay_supported", "drgn_dir", "rig_fingerprint", "addition_id"
  );
  private static final Set<String> BLEND_KEYS = Set.of(
    "blend_range_enabled", "blend_in_start", "blend_in_end",
    "blend_out_start", "blend_out_end", "strength", "easing", "hold_pose"
  );
  private static final Set<String> ACTIVATION_KEYS = Set.of(
    "clip_sha256", "cut", "scene", "slot", "actor_slot", "domain", "keyframe_fingerprint", "drgn_dir", "addition_id", "family", "forms"
  );
  private static final Set<String> KEYFRAME_KEYS = Set.of(
    "key_pos", "active_joints", "has_root_offset", "has_weapon_pos", "has_weapon_rot",
    "weapon_attach_mode", "hand_rel_pos_m", "hand_rel_euler", "pose"
  );
  private static final Set<String> POSE_KEYS = Set.of(
    "joints", "root_offset_m", "ground", "weapon"
  );
  private static final Set<String> WEAPON_KEYS = Set.of(
    "pos_m", "euler", "visible"
  );

  public static final class Keyframe {
    public final float keyPos;
    public final boolean[] activeJoints;
    public final Matrix3f[] localRotations;
    public final boolean hasRootOffset;
    public final Vector3f rootOffsetM;
    public final boolean ground;
    public final boolean hasWeaponPos;
    public final boolean hasWeaponRot;
    public final WeaponAttachMode weaponAttachMode;
    public final Vector3f weaponPosM;
    public final Vector3f weaponEulerDeg;
    public final Matrix3f weaponRotStudio;
    public final boolean weaponVisible;
    public final Vector3f handRelPosM;
    public final Vector3f handRelEulerDeg;
    public final Matrix3f handRelRotNative;

    Keyframe(
      final float keyPos,
      final boolean[] activeJoints,
      final Matrix3f[] localRotations,
      final boolean hasRootOffset,
      final Vector3f rootOffsetM,
      final boolean ground,
      final boolean hasWeaponPos,
      final boolean hasWeaponRot,
      final WeaponAttachMode weaponAttachMode,
      final Vector3f weaponPosM,
      final Vector3f weaponEulerDeg,
      final Matrix3f weaponRotStudio,
      final boolean weaponVisible,
      final Vector3f handRelPosM,
      final Vector3f handRelEulerDeg,
      final Matrix3f handRelRotNative
    ) {
      this.keyPos = keyPos;
      this.activeJoints = activeJoints;
      this.localRotations = localRotations;
      this.hasRootOffset = hasRootOffset;
      this.rootOffsetM = rootOffsetM;
      this.ground = ground;
      this.hasWeaponPos = hasWeaponPos;
      this.hasWeaponRot = hasWeaponRot;
      this.weaponAttachMode = weaponAttachMode;
      this.weaponPosM = weaponPosM;
      this.weaponEulerDeg = weaponEulerDeg;
      this.weaponRotStudio = weaponRotStudio;
      this.weaponVisible = weaponVisible;
      this.handRelPosM = handRelPosM;
      this.handRelEulerDeg = handRelEulerDeg;
      this.handRelRotNative = handRelRotNative;
    }
  }

  public static final class WeaponEval {
    public boolean active;
    public float weight;
    public float t;
    public Keyframe k0;
    public Keyframe k1;
    public boolean visible = true;
    public boolean affectPos;
    public boolean affectRot;
  }

  public final String character;
  public final String sourceSha;
  public final String nativeModelSha;
  public final String clipSha;
  public final String calibrationFingerprint;
  public final String activationKeyframeFingerprint;
  public final int totalFrames;
  public final int keyframeCount;
  public final float fps;
  public final int activationCut;
  public final int activationScene;
  public final int activationSlot;
  public final int activationActorSlot;
  /** Field family forms this correction applies to; empty for corrections authored before form scoping. */
  public final Set<String> scopeForms;
  public final String weaponName;
  public final String weaponSha;
  public final String handJointName;
  public final int handJointIndex;
  public final Scope scope;

  public final boolean blendRangeEnabled;
  public final float blendInStart;
  public final float blendInEnd;
  public final float blendOutStart;
  public final float blendOutEnd;
  public final float strength;
  public final Easing easing;
  public final boolean holdPose;
  public final List<Keyframe> keyframes;

  // Scratch fields for allocation-free per-frame evaluation
  private final Matrix3f[] nativeLocal;
  private final Matrix3f[] evalLocal;
  private final Matrix3f flipX = new Matrix3f().scaling(1f, -1f, -1f);
  private final Matrix3f tmpMat = new Matrix3f();
  private final Matrix3f tmpParentInv = new Matrix3f();
  private final Quaternionf q0 = new Quaternionf();
  private final Quaternionf q1 = new Quaternionf();
  private final Quaternionf qNat = new Quaternionf();
  private final Vector3f tmpRootOffset = new Vector3f();
  private final WeaponEval weaponEval = new WeaponEval();
  private legend.game.types.Keyframe0c[][] lastCheckedKeyframes;
  private boolean lastCheckedKeyframeMatch;

  private FieldAnimationCorrection(
    final String character,
    final String sourceSha,
    final String nativeModelSha,
    final String clipSha,
    final String calibrationFingerprint,
    final String activationKeyframeFingerprint,
    final int totalFrames,
    final int keyframeCount,
    final float fps,
    final int activationCut,
    final int activationScene,
    final int activationSlot,
    final int activationActorSlot,
    final String weaponName,
    final String weaponSha,
    final String handJointName,
    final int handJointIndex,
    final Scope scope,
    final boolean blendRangeEnabled,
    final float blendInStart,
    final float blendInEnd,
    final float blendOutStart,
    final float blendOutEnd,
    final float strength,
    final Easing easing,
    final boolean holdPose,
    final List<Keyframe> keyframes,
    final int jointCount,
    final Set<String> scopeForms
  ) {
    this.scopeForms = Set.copyOf(scopeForms);
    this.character = character;
    this.sourceSha = sourceSha;
    this.nativeModelSha = nativeModelSha;
    this.clipSha = clipSha;
    this.calibrationFingerprint = calibrationFingerprint;
    this.activationKeyframeFingerprint = activationKeyframeFingerprint;
    this.totalFrames = totalFrames;
    this.keyframeCount = keyframeCount;
    this.fps = fps;
    this.activationCut = activationCut;
    this.activationScene = activationScene;
    this.activationSlot = activationSlot;
    this.activationActorSlot = activationActorSlot;
    this.weaponName = weaponName;
    this.weaponSha = weaponSha;
    this.handJointName = handJointName;
    this.handJointIndex = handJointIndex;
    this.scope = scope;
    this.blendRangeEnabled = blendRangeEnabled;
    this.blendInStart = blendInStart;
    this.blendInEnd = blendInEnd;
    this.blendOutStart = blendOutStart;
    this.blendOutEnd = blendOutEnd;
    this.strength = strength;
    this.easing = easing;
    this.holdPose = holdPose;
    this.keyframes = List.copyOf(keyframes);
    this.nativeLocal = new Matrix3f[jointCount];
    this.evalLocal = new Matrix3f[jointCount];
    for(int j = 0; j < jointCount; j++) {
      this.nativeLocal[j] = new Matrix3f();
      this.evalLocal[j] = new Matrix3f();
    }
  }

  public static FieldAnimationCorrection load(
    final Path file,
    final FieldPartyRigSkin rig,
    final String expectedSourceSha
  ) throws IOException {
    final String text;
    try {
      text = Files.readString(file);
    } catch(final Exception e) {
      throw new IOException("Malformed animation correction JSON: " + file, e);
    }
    return parseDocument(file.toString(), text, rig, expectedSourceSha, null);
  }

  public static FieldAnimationCorrection loadFromString(
    final String label,
    final String jsonText,
    final FieldPartyRigSkin rig,
    final String expectedSourceSha,
    final String expectedCalibrationFingerprint
  ) throws IOException {
    return parseDocument(label, jsonText, rig, expectedSourceSha, expectedCalibrationFingerprint);
  }

  private static FieldAnimationCorrection parseDocument(
    final String label,
    final String jsonText,
    final FieldPartyRigSkin rig,
    final String expectedSourceSha,
    final String expectedCalibrationFingerprint
  ) throws IOException {
    final JsonObject o;
    try {
      o = JsonParser.parseString(jsonText).getAsJsonObject();
    } catch(final Exception e) {
      throw new IOException("Malformed animation correction JSON: " + label, e);
    }
    checkSupportedKeys(o, TOP_KEYS, "top-level");
    requireFieldDomain(o);
    if(!o.has("version") || o.get("version").getAsInt() != VERSION
      || !o.has("format") || !FORMAT.equals(o.get("format").getAsString())) {
      throw new IOException("Not an hd-pose-studio-correction v1 file: " + label);
    }
    final String sourceSha = reqString(o, "source_sha256");
    if(!expectedSourceSha.equals(sourceSha)) {
      throw new IOException("Correction source_sha256 mismatch: expected " + expectedSourceSha + " got " + sourceSha);
    }
    final String calFp = optString(o, "calibration_fingerprint", "");
    if(expectedCalibrationFingerprint != null && !expectedCalibrationFingerprint.equals(calFp)) {
      throw new IOException("Correction calibration_fingerprint mismatch in " + label);
    }
    final String character = optString(o, "character", "");
    final String nativeModelSha = optString(o, "native_model_sha256", "");
    String clipSha = optString(o, "clip_sha256", "");
    String kfFp = optString(o, "keyframe_fingerprint", "");
    final int totalFrames = optInt(o, "total_frames", -1);
    final int keyframeCount = optInt(o, "keyframe_count", -1);
    final float fps = optFloat(o, "fps", 15f);

    int actCut = -1;
    int actScene = -1;
    int actSlot = -1;
    int actorSlot = -1;
    if(o.has("activation")) {
      final JsonObject act = o.getAsJsonObject("activation");
      checkSupportedKeys(act, ACTIVATION_KEYS, "activation");
      requireFieldDomain(act);
      final String actClipSha = optString(act, "clip_sha256", "");
      if(!actClipSha.isEmpty()) {
        if(!clipSha.isEmpty() && !clipSha.equals(actClipSha)) {
          throw new IOException("Conflicting clip_sha256 in activation block");
        }
        clipSha = actClipSha;
      }
      final String actKfFp = optString(act, "keyframe_fingerprint", "");
      if(!actKfFp.isEmpty()) {
        if(!kfFp.isEmpty() && !kfFp.equals(actKfFp)) {
          throw new IOException("Conflicting keyframe_fingerprint in activation block");
        }
        kfFp = actKfFp;
      }
      actCut = optInt(act, "cut", -1);
      actScene = optInt(act, "scene", -1);
      actSlot = optInt(act, "slot", -1);
      if(act.has("actor_slot")) {
        final JsonElement actor = act.get("actor_slot");
        if(!actor.isJsonPrimitive() || !actor.getAsJsonPrimitive().isNumber()
          || !actor.getAsString().matches("[0-9]{1,3}")
          || actCut < 0 || actScene < 0 || actSlot < 0 || nativeModelSha.isEmpty() || clipSha.isEmpty()) {
          throw new IOException("Actor scope requires an object slot and exact cut, scene, model and animation identity");
        }
        actorSlot = actor.getAsInt();
        if(actorSlot < 0 || actorSlot > 255) {
          throw new IOException("Invalid field correction actor_slot");
        }
      }
    }
    final Set<String> scopeForms = parseScopeForms(o);
    if(!scopeForms.isEmpty() && (kfFp.isEmpty() || actorSlot >= 0)) {
      throw new IOException("A form-scoped field correction needs an exact keyframe fingerprint and no actor slot");
    }

    final String weaponName = optString(o, "weapon_name", "");
    final String weaponSha = optString(o, "weapon_sha256", "");
    final String handJointName = optString(o, "hand_joint", "RightHand");
    final int handJointIndex = handJointName.isEmpty() ? -1 : rig.jointIndex(handJointName);
    if(!handJointName.isEmpty() && handJointIndex < 0) {
      throw new IOException("Correction hand_joint missing from rig: " + handJointName);
    }

    Scope scope = null;
    if(o.has("scope")) {
      final String s = o.get("scope").getAsString();
      try {
        scope = Scope.valueOf(s);
      } catch(final IllegalArgumentException e) {
        throw new IOException("Unsupported correction scope: " + s, e);
      }
    }

    boolean blendRangeEnabled = false;
    float blendInStart = 0f;
    float blendInEnd = 0f;
    float blendOutStart = 0f;
    float blendOutEnd = 0f;
    float strength = 1f;
    Easing easing = Easing.SMOOTHSTEP;
    boolean holdPose = false;
    if(o.has("blend")) {
      final JsonObject b = o.getAsJsonObject("blend");
      checkSupportedKeys(b, BLEND_KEYS, "blend");
      blendRangeEnabled = optBool(b, "blend_range_enabled", false);
      blendInStart = optFloat(b, "blend_in_start", 0f);
      blendInEnd = optFloat(b, "blend_in_end", 0f);
      blendOutStart = optFloat(b, "blend_out_start", 0f);
      blendOutEnd = optFloat(b, "blend_out_end", 0f);
      strength = optFloat(b, "strength", 1f);
      if(strength < 0f || strength > 1f) {
        throw new IOException("Correction blend strength out of [0,1]: " + strength);
      }
      if(b.has("easing")) {
        final String es = b.get("easing").getAsString();
        try {
          easing = Easing.valueOf(es);
        } catch(final IllegalArgumentException e) {
          throw new IOException("Unsupported correction easing: " + es, e);
        }
      }
      holdPose = optBool(b, "hold_pose", false);
    }

    final int[] order = rig.jointOrder();
    final Matrix3f[] frames = PoseStudioFieldPose.buildFrames(rig, order);
    final List<Keyframe> keyframes = new ArrayList<>();
    if(o.has("keyframes")) {
      final JsonArray arr = o.getAsJsonArray("keyframes");
      for(final JsonElement el : arr) {
        keyframes.add(parseKeyframe(el.getAsJsonObject(), rig, frames, handJointIndex));
      }
      keyframes.sort(Comparator.comparingDouble(k -> k.keyPos));
    }

    return new FieldAnimationCorrection(
      character, sourceSha, nativeModelSha, clipSha, calFp, kfFp, totalFrames, keyframeCount, fps,
      actCut, actScene, actSlot, actorSlot, weaponName, weaponSha, handJointName, handJointIndex, scope,
      blendRangeEnabled, blendInStart, blendInEnd, blendOutStart, blendOutEnd,
      strength, easing, holdPose, keyframes, rig.joints(), scopeForms
    );
  }

  /** The activation block's {@code family} and {@code forms}, checked against the bundled catalog. */
  private static Set<String> parseScopeForms(final JsonObject o) throws IOException {
    final JsonObject activation = o.has("activation") ? o.getAsJsonObject("activation") : null;
    if(activation == null || !activation.has("family") && !activation.has("forms")) {
      return Set.of();
    }
    final var family = legend.game.combat.hd.FieldFamilyCatalog.forCharacter(optString(o, "character", ""));
    if(family == null || !family.id().equals(optString(activation, "family", ""))
      || !activation.has("forms") || !activation.get("forms").isJsonArray()) {
      throw new IOException("Invalid field correction family scope");
    }
    final Set<String> forms = new java.util.HashSet<>();
    for(final JsonElement form : activation.getAsJsonArray("forms")) {
      if(!form.isJsonPrimitive() || family.form(form.getAsString()) == null || !forms.add(form.getAsString())) {
        throw new IOException("Invalid field correction form scope");
      }
    }
    if(forms.isEmpty()) {
      throw new IOException("Field correction form scope is empty");
    }
    return forms;
  }

  private static Keyframe parseKeyframe(
    final JsonObject k,
    final FieldPartyRigSkin rig,
    final Matrix3f[] frames,
    final int handJointIndex
  ) throws IOException {
    checkSupportedKeys(k, KEYFRAME_KEYS, "keyframe");
    final float keyPos = optFloat(k, "key_pos", Float.NaN);
    if(!Float.isFinite(keyPos)) {
      throw new IOException("Missing or non-finite key_pos in correction keyframe");
    }
    final int nJoints = rig.joints();
    final boolean[] activeJoints = new boolean[nJoints];
    if(k.has("active_joints")) {
      for(final JsonElement je : k.getAsJsonArray("active_joints")) {
        final String name = je.getAsString();
        final int idx = rig.jointIndex(name);
        if(idx < 0) {
          throw new IOException("Unknown joint in active_joints: " + name);
        }
        activeJoints[idx] = true;
      }
    }
    final boolean hasRootOffset = optBool(k, "has_root_offset", false);
    final boolean hasWeaponPos = optBool(k, "has_weapon_pos", false);
    final boolean hasWeaponRot = optBool(k, "has_weapon_rot", false);

    WeaponAttachMode attachMode = WeaponAttachMode.WORLD;
    if(k.has("weapon_attach_mode")) {
      final String m = k.get("weapon_attach_mode").getAsString();
      try {
        attachMode = WeaponAttachMode.valueOf(m);
      } catch(final IllegalArgumentException e) {
        throw new IOException("Unsupported weapon_attach_mode: " + m, e);
      }
    }

    final Vector3f handRelPos = new Vector3f();
    final Vector3f handRelEuler = new Vector3f();
    final Matrix3f handRelRotNative = new Matrix3f();
    if(k.has("hand_rel_pos_m")) {
      readVec3(k.getAsJsonArray("hand_rel_pos_m"), handRelPos);
    } else if(attachMode == WeaponAttachMode.HAND_RELATIVE) {
      throw new IOException("Missing hand_rel_pos_m for HAND_RELATIVE keyframe");
    }
    if(k.has("hand_rel_euler")) {
      readVec3(k.getAsJsonArray("hand_rel_euler"), handRelEuler);
    } else if(attachMode == WeaponAttachMode.HAND_RELATIVE) {
      throw new IOException("Missing hand_rel_euler for HAND_RELATIVE keyframe");
    }
    if(attachMode == WeaponAttachMode.HAND_RELATIVE) {
      if(handJointIndex < 0) {
        throw new IOException("HAND_RELATIVE keyframe requires valid hand_joint");
      }
      final Matrix3f flip = new Matrix3f().scaling(1f, -1f, -1f);
      handRelRotNative.set(PoseStudioFieldPose.eulerMatrix(handRelEuler.x, handRelEuler.y, handRelEuler.z)).mul(flip);
    }

    if(!k.has("pose") || !k.get("pose").isJsonObject()) {
      throw new IOException("Missing pose object in correction keyframe");
    }
    final JsonObject p = k.getAsJsonObject("pose");
    checkSupportedKeys(p, POSE_KEYS, "pose");

    final Matrix3f[] localRotations = new Matrix3f[nJoints];
    for(int j = 0; j < nJoints; j++) {
      localRotations[j] = new Matrix3f();
    }
    if(p.has("joints")) {
      final JsonObject jObj = p.getAsJsonObject("joints");
      for(final var entry : jObj.entrySet()) {
        final String jName = entry.getKey();
        final int idx = rig.jointIndex(jName);
        if(idx < 0) {
          throw new IOException("Unknown joint in pose.joints: " + jName);
        }
        final JsonArray arr = entry.getValue().getAsJsonArray();
        if(arr.size() != 3) {
          throw new IOException("Expected 3 Euler angles for joint " + jName);
        }
        final float rx = arr.get(0).getAsFloat();
        final float ry = arr.get(1).getAsFloat();
        final float rz = arr.get(2).getAsFloat();
        if(!Float.isFinite(rx) || !Float.isFinite(ry) || !Float.isFinite(rz)
          || Math.abs(rx) > 180f || Math.abs(ry) > 180f || Math.abs(rz) > 180f) {
          throw new IOException("Invalid Euler angle for joint " + jName);
        }
        final Matrix3f q = PoseStudioFieldPose.eulerMatrix(rx, ry, rz);
        localRotations[idx].set(frames[idx]).mul(q).mul(new Matrix3f(frames[idx]).transpose());
      }
    }

    final Vector3f rootOffset = new Vector3f();
    if(p.has("root_offset_m")) {
      readVec3(p.getAsJsonArray("root_offset_m"), rootOffset);
    }
    final boolean ground = optBool(p, "ground", true);

    final Vector3f wPos = new Vector3f();
    final Vector3f wEuler = new Vector3f();
    final Matrix3f wRot = new Matrix3f();
    boolean wVisible = true;
    if(p.has("weapon")) {
      final JsonObject w = p.getAsJsonObject("weapon");
      checkSupportedKeys(w, WEAPON_KEYS, "pose.weapon");
      if(w.has("pos_m")) readVec3(w.getAsJsonArray("pos_m"), wPos);
      if(w.has("euler")) {
        readVec3(w.getAsJsonArray("euler"), wEuler);
        wRot.set(PoseStudioFieldPose.eulerMatrix(wEuler.x, wEuler.y, wEuler.z));
      }
      wVisible = optBool(w, "visible", true);
    }

    return new Keyframe(
      keyPos, activeJoints, localRotations, hasRootOffset, rootOffset, ground,
      hasWeaponPos, hasWeaponRot, attachMode, wPos, wEuler, wRot, wVisible,
      handRelPos, handRelEuler, handRelRotNative
    );
  }

  /** Identity guard checked at model load time. */
  public boolean matchesModelIdentity(final FieldPartyModel.Spec spec) {
    if(!this.sourceSha.equals(spec.sourceSha())) {
      return false;
    }
    if(!this.character.isEmpty() && !this.character.equals(spec.name())) {
      return false;
    }
    if(!this.nativeModelSha.isEmpty() && !this.nativeModelSha.equals(spec.nativeSha())) {
      return false;
    }
    return true;
  }

  /**
   * Runtime activation guard checked per-frame before evaluating. A form-scoped correction never matches here, because
   * this caller cannot say which native form is live.
   */
  public boolean matchesActivation(final int cut, final int scene, final int actor, final int slot, final Model124 model) {
    return this.scopeForms.isEmpty() && this.matches(cut, scene, actor, slot, model);
  }

  /**
   * Activation guard for an imported field body replacing {@code formId}. A scoped correction applies by exact animation
   * content within its forms, in whatever slot a cut keeps it. An unscoped one keeps its slot gate and stays on the
   * standing and sword forms it was written for.
   */
  public boolean matchesImportedForm(final int cut, final int scene, final int slot, final Model124 model, final String formId) {
    if(this.scopeForms.isEmpty()) {
      return ("standing".equals(formId) || "sword".equals(formId)) && this.matches(cut, scene, -1, slot, model);
    }
    return this.scopeForms.contains(formId) && this.matches(cut, scene, -1, -1, model);
  }

  private boolean matches(final int cut, final int scene, final int actor, final int slot, final Model124 model) {
    if(this.keyframes.isEmpty()) {
      return false;
    }
    if(this.activationCut >= 0 && cut != this.activationCut) {
      return false;
    }
    if(this.activationScene >= 0 && scene != this.activationScene) {
      return false;
    }
    if(this.activationActorSlot >= 0 && actor != this.activationActorSlot) {
      return false;
    }
    // slot -1 here means a form-scoped match, where the slot is informational only.
    if(this.activationSlot >= 0 && slot >= 0 && slot != this.activationSlot) {
      return false;
    }
    if(this.keyframeCount > 0 && model != null && model.keyframes_90 != null
      && model.keyframes_90.length != this.keyframeCount) {
      return false;
    }
    if(this.totalFrames > 0 && model != null && model.totalFrames_9a > 0
      && model.totalFrames_9a != this.totalFrames) {
      return false;
    }
    if(!this.clipSha.isEmpty()) {
      if(model == null || !(model.anim_08 instanceof Model124.StandardAnim nativeAnim) || model.keyframes_90 != nativeAnim.anim.partTransforms_10) {
        return false;
      }
      final String liveHash = nativeAnim.anim.sourceHash();
      // Field animations are not source-identified when loaded; an exact keyframe fingerprint is then the required identity.
      if(liveHash.isEmpty() ? this.activationKeyframeFingerprint.isEmpty() : !this.clipSha.equalsIgnoreCase(liveHash)) {
        return false;
      }
    }
    if(!this.activationKeyframeFingerprint.isEmpty()) {
      if(model == null || model.keyframes_90 == null) {
        return false;
      }
      if(this.lastCheckedKeyframes != model.keyframes_90) {
        this.lastCheckedKeyframes = model.keyframes_90;
        this.lastCheckedKeyframeMatch = this.activationKeyframeFingerprint.equalsIgnoreCase(BattleAnimationCorrection.fingerprint(model.keyframes_90));
      }
      if(!this.lastCheckedKeyframeMatch) {
        return false;
      }
    }
    return true;
  }

  /** Converts runtime {@link Model124} animation state into Studio keyframe-index position. */
  public static float keyPosForModel(final Model124 model) {
    final int count = model.keyframes_90 != null ? model.keyframes_90.length : 0;
    if(count <= 1) {
      return 0f;
    }
    final int baseFpk = 4 / Math.max(1, Graphics.vsyncMode_8007a3b8);
    final int fpk = Math.round(baseFpk * model.interpolationScale);
    final int effectiveFpk = model.disableInterpolation_a2 ? Math.max(1, fpk / 2) : Math.max(1, fpk);
    final float kp;
    if(model.subFrameIndex > 0) {
      kp = Math.max(0, model.currentKeyframe_94 - 1) + (float) model.subFrameIndex / effectiveFpk;
    } else if(model.animationState_9c == 1 && model.currentKeyframe_94 > 0) {
      kp = model.currentKeyframe_94 - 1;
    } else {
      kp = model.currentKeyframe_94;
    }
    return Math.max(0f, Math.min(count - 1, kp));
  }

  /** Matches {@code StudioCorrectionLayer.blendWeightAt(keyPos)}. */
  public float blendWeightAt(final float keyPos) {
    if(this.keyframes.isEmpty() || this.strength <= 0f) {
      return 0f;
    }
    if(!this.blendRangeEnabled) {
      return Math.max(0f, Math.min(1f, this.strength));
    }
    float w = 1f;
    if(this.blendInEnd > this.blendInStart) {
      if(keyPos <= this.blendInStart) {
        w = 0f;
      } else if(keyPos < this.blendInEnd) {
        w = (keyPos - this.blendInStart) / (this.blendInEnd - this.blendInStart);
      }
    } else if(keyPos < this.blendInStart) {
      w = 0f;
    }
    if(this.blendOutEnd > this.blendOutStart) {
      if(keyPos >= this.blendOutEnd) {
        w = 0f;
      } else if(keyPos > this.blendOutStart) {
        w = Math.min(w, 1f - (keyPos - this.blendOutStart) / (this.blendOutEnd - this.blendOutStart));
      }
    } else if(this.blendOutEnd > 0f && keyPos > this.blendOutEnd) {
      w = 0f;
    }
    w = Math.max(0f, Math.min(1f, w));
    if(this.easing == Easing.SMOOTHSTEP) {
      w = w * w * (3f - 2f * w);
    }
    return w * Math.max(0f, Math.min(1f, this.strength));
  }

  /**
   * Evaluates this correction at {@code keyPos} onto {@code mappings} and {@code rig} root/ground state,
   * and updates {@link #weaponEval} for subsequent {@link FieldPartyProp} placement.
   *
   * @return {@code true} if the correction was active ({@code weight > 1e-4f}) and applied.
   */
  public boolean evaluate(final float keyPos, final FieldPartyRigSkin rig, final Matrix3f[] mappings) {
    this.weaponEval.active = false;
    final float weight = blendWeightAt(keyPos);
    if(this.keyframes.isEmpty() || weight <= 1e-4f) {
      rig.clearStudioRootShift();
      return false;
    }

    final int n = this.keyframes.size();
    Keyframe k0 = this.keyframes.get(0);
    Keyframe k1 = this.keyframes.get(n - 1);
    float t = 0f;
    if(keyPos <= k0.keyPos) {
      k1 = k0;
    } else if(keyPos >= k1.keyPos) {
      k0 = k1;
    } else {
      for(int i = 0; i < n - 1; i++) {
        final Keyframe a = this.keyframes.get(i);
        final Keyframe b = this.keyframes.get(i + 1);
        if(keyPos >= a.keyPos && keyPos <= b.keyPos) {
          k0 = a;
          k1 = b;
          final float span = b.keyPos - a.keyPos;
          t = span > 1e-4f ? (keyPos - a.keyPos) / span : 0f;
          if(this.holdPose) {
            t = 0f;
          }
          break;
        }
      }
    }

    final int[] order = rig.jointOrder();
    for(final int j : order) {
      final int parent = rig.parentOf(j);
      if(parent < 0) {
        this.nativeLocal[j].set(this.flipX).mul(mappings[j]);
      } else {
        this.tmpParentInv.set(mappings[parent]).transpose();
        this.nativeLocal[j].set(this.tmpParentInv).mul(mappings[j]);
      }
    }

    for(final int j : order) {
      final boolean a0 = k0.activeJoints[j];
      final boolean a1 = k1.activeJoints[j];
      if(!a0 && !a1) {
        this.evalLocal[j].set(this.nativeLocal[j]);
      } else {
        final Matrix3f m0 = a0 ? k0.localRotations[j] : this.nativeLocal[j];
        final Matrix3f m1 = a1 ? k1.localRotations[j] : this.nativeLocal[j];
        slerpMatrix(m0, m1, t, this.tmpMat);
        if(weight >= 1f - 1e-4f) {
          this.evalLocal[j].set(this.tmpMat);
        } else {
          slerpMatrix(this.nativeLocal[j], this.tmpMat, weight, this.evalLocal[j]);
        }
      }
      final int parent = rig.parentOf(j);
      if(parent < 0) {
        mappings[j].set(this.flipX).mul(this.evalLocal[j]);
      } else {
        mappings[j].set(mappings[parent]).mul(this.evalLocal[j]);
      }
    }

    if(k0.hasRootOffset || k1.hasRootOffset) {
      final Vector3f r0 = k0.hasRootOffset ? k0.rootOffsetM : this.tmpRootOffset.set(0f, 0f, 0f);
      final float r0x = k0.hasRootOffset ? r0.x : 0f;
      final float r0y = k0.hasRootOffset ? r0.y : 0f;
      final float r0z = k0.hasRootOffset ? r0.z : 0f;
      final float r1x = k1.hasRootOffset ? k1.rootOffsetM.x : 0f;
      final float r1y = k1.hasRootOffset ? k1.rootOffsetM.y : 0f;
      final float r1z = k1.hasRootOffset ? k1.rootOffsetM.z : 0f;
      final float ox = (r0x + (r1x - r0x) * t) * weight;
      final float oy = (r0y + (r1y - r0y) * t) * weight;
      final float oz = (r0z + (r1z - r0z) * t) * weight;
      final boolean ground = weight >= 0.5f && (t < 0.5f ? k0.ground : k1.ground);
      rig.setStudioRootShift(ox, oy, oz, ground);
    } else {
      rig.clearStudioRootShift();
    }

    final boolean affectPos = k0.hasWeaponPos || k1.hasWeaponPos
      || k0.weaponAttachMode == WeaponAttachMode.HAND_RELATIVE
      || k1.weaponAttachMode == WeaponAttachMode.HAND_RELATIVE;
    final boolean affectRot = k0.hasWeaponRot || k1.hasWeaponRot
      || k0.weaponAttachMode == WeaponAttachMode.HAND_RELATIVE
      || k1.weaponAttachMode == WeaponAttachMode.HAND_RELATIVE;
    if(affectPos || affectRot) {
      this.weaponEval.active = true;
      this.weaponEval.weight = weight;
      this.weaponEval.t = t;
      this.weaponEval.k0 = k0;
      this.weaponEval.k1 = k1;
      this.weaponEval.affectPos = affectPos;
      this.weaponEval.affectRot = affectRot;
      this.weaponEval.visible = weight >= 0.5f ? (t < 0.5f ? k0.weaponVisible : k1.weaponVisible) : true;
    }
    return true;
  }

  public WeaponEval latestWeaponEval() {
    return this.weaponEval;
  }

  private void slerpMatrix(final Matrix3f a, final Matrix3f b, final float t, final Matrix3f out) {
    if(t <= 1e-4f) {
      out.set(a);
      return;
    }
    if(t >= 1f - 1e-4f) {
      out.set(b);
      return;
    }
    this.q0.setFromNormalized(a);
    this.q1.setFromNormalized(b);
    this.q0.slerp(this.q1, t);
    out.set(this.q0);
  }

  private static void checkSupportedKeys(final JsonObject obj, final Set<String> allowed, final String context) throws IOException {
    for(final String key : obj.keySet()) {
      if(!allowed.contains(key)) {
        throw new IOException("Unsupported correction field in " + context + ": " + key);
      }
    }
  }

  private static void requireFieldDomain(final JsonObject obj) throws IOException {
    if(obj.has("domain") && !"field".equals(optString(obj, "domain", ""))) {
      throw new IOException("Expected field correction domain");
    }
  }

  private static String reqString(final JsonObject o, final String key) throws IOException {
    if(!o.has(key) || !o.get(key).isJsonPrimitive()) {
      throw new IOException("Missing required string field: " + key);
    }
    return o.get(key).getAsString();
  }

  private static String optString(final JsonObject o, final String key, final String def) {
    return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : def;
  }

  private static int optInt(final JsonObject o, final String key, final int def) {
    return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsInt() : def;
  }

  private static float optFloat(final JsonObject o, final String key, final float def) throws IOException {
    if(!o.has(key) || o.get(key).isJsonNull()) {
      return def;
    }
    final float v = o.get(key).getAsFloat();
    if(!Float.isFinite(v)) {
      throw new IOException("Non-finite float in field: " + key);
    }
    return v;
  }

  private static boolean optBool(final JsonObject o, final String key, final boolean def) {
    return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsBoolean() : def;
  }

  private static void readVec3(final JsonArray a, final Vector3f out) throws IOException {
    if(a == null || a.size() != 3) {
      throw new IOException("Expected 3-element vector");
    }
    final float x = a.get(0).getAsFloat();
    final float y = a.get(1).getAsFloat();
    final float z = a.get(2).getAsFloat();
    if(!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
      throw new IOException("Non-finite vector component");
    }
    out.set(x, y, z);
  }
}
