package legend.game.submap.fieldparty;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import legend.game.combat.hd.BattleCalibrationFingerprint;
import legend.game.release.ReleaseRuntime;
import legend.game.release.UserAnimationCorrections;
import legend.game.types.Keyframe0c;
import legend.game.types.Model124;
import legend.core.gte.MV;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Phase 8.1B (2026-11-28): loader, schema/identity validation, decoded-keyframe fingerprint and battle tick mapping for Pose Studio
 * {@code hd-pose-studio-correction} v1 files with {@code domain: "battle"}. V3 rigs only; joint rotations only.
 * <p>Phase 8.1B added loading and identity checks; Phase 8.1C.2 adds {@link #applyOverride} and {@link #finalStage}, wired only into {@code RigBattleHdModel} (Haschel, opt-in
 * {@code -Dhaschel.battle.animCorrection}). Nothing else in combat references this class.</p>
 *
 * <h3>How production corrections and unmodified joints are preserved (defined before any replacement behaviour exists)</h3>
 * <ol>
 *   <li>A correction that fails to load, fails an identity check, does not match the playing clip, or has zero blend weight is ignored: the production
 *   {@code HdBattleCorrections} output is used exactly as today. A rejected file can never remove an approved correction.</li>
 *   <li>For a matched, active correction the production corrector runs first. Only joints named in a keyframe's {@code active_joints} are then overridden
 *   (local rotation relative to the parent's final rotation). Every other joint keeps the local rotation production produced, so approved production shape on unmodified
 *   joints, and on the children of an overridden joint, is retained. Blending slerps from the production-corrected local rotation (not the native one) to the Studio rotation.</li>
 *   <li>The override of an active joint's production correction is an explicit authoring act recorded in the file's {@code corrected_joints}; replay (a later phase) must log it.</li>
 *   <li>Grounding in a file is rejected here, not ignored, so it can never be half-applied. A visual root offset (Phase 8.1F.4) is replayed only by bodies that opt in ({@code rootAllowed}, RigBattleHdModel);
 *   every other body rejects root keys exactly as before. The root shift moves the SKINNED pose only (joints and mesh, through the rig's root-shift hook): the model's entity transform, native movement, scripts,
 *   hit timing and Addition timing are never touched, and carried / hand-relative weapons follow because they derive from the shifted joint affines (WORLD weapon keys are in Studio scene space and stay put).</li>
 * </ol>
 * Dual-quaternion skinning stays whatever production configured; skeletal (joint transform) parity and mesh skinning parity are separate checks.
 */
public final class BattleAnimationCorrection {
  public static final int VERSION = 1;
  public static final String FORMAT = "hd-pose-studio-correction";
  public static final String DOMAIN = "battle";

  public enum Easing { LINEAR, SMOOTHSTEP }

  private static final Set<String> TOP_KEYS = Set.of(
    "version", "format", "domain", "runtime_replay_supported", "character", "source_sha256", "rig_dir", "native_model_sha256", "clip_sha256",
    "keyframe_fingerprint", BattleCalibrationFingerprint.KEY, "native_anim_file", "battle_clip_type", "addition_id", "drgn_dir", "total_frames", "keyframe_count", "fps", "activation",
    "weapon_name", "weapon_sha256", "hand_joint", "scope", "corrected_joints", "corrected_regions", "blend", "keyframes");
  private static final Set<String> ACTIVATION_KEYS = Set.of("domain", "clip_sha256", "keyframe_fingerprint", "cut", "scene", "battle_slot", "slot", "addition_id", "drgn_dir");
  private static final Set<String> BLEND_KEYS = Set.of("blend_range_enabled", "blend_in_start", "blend_in_end", "blend_out_start", "blend_out_end", "strength", "easing", "hold_pose");
  private static final Set<String> KEYFRAME_KEYS = Set.of("key_pos", "active_joints", "has_root_offset", "has_weapon_pos", "has_weapon_rot", "weapon_attach_mode", "hand_rel_pos_m", "hand_rel_euler", "pose");
  private static final Set<String> POSE_KEYS = Set.of("joints", "root_offset_m", "ground", "weapon");
  private static final Set<String> SUPPORTED_SCOPES = Set.of("SELECTED_JOINTS", "SELECTED_REGION", "FULL_BODY");
  /** Phase 8.1G: a correction whose keys carry only a root offset (no joint, no weapon). */
  private static final String ROOT_ONLY_SCOPE = "ROOT_TRANSLATION_ONLY";
  private static final Set<String> WEAPON_SCOPES = Set.of("WEAPON_ONLY", "BODY_AND_WEAPON");
  private static final Set<String> WEAPON_KEYS = Set.of("pos_m", "euler", "visible");

  public static final class Keyframe {
    public final float keyPos;
    public final boolean[] activeJoints;
    /** Studio joint rotations converted to native-frame local rotations (same conversion as the field loader); meaningful where {@code activeJoints[j]}. */
    public final Matrix3f[] localRotations;

    /** Weapon (Phase 8.1F.2, rigid X-aligned props, WORLD/NATIVE only). A keyframe carries weapon data iff {@code hasWeaponPos || hasWeaponRot}; {@code weaponNative} resolves both components to the production weapon. */
    public final boolean hasWeaponPos, hasWeaponRot, weaponNative;
    public final Vector3f weaponPosM;
    public final Matrix3f weaponRotStudio;
    /**
     * Phase 8.1F.3A: HAND_RELATIVE weapon key. The weapon is placed relative to the FINAL (corrected) holder hand: position = hand joint transform applied to (joint pivot + {@code handRelPosM}),
     * rotation = hand rotation * {@code handRelRot} (the field convention: Euler matrix times the Studio-to-native flip). A hand-relative key always carries both components.
     */
    public final boolean weaponHandRelative;
    public final Vector3f handRelPosM;
    public final Matrix3f handRelRot;
    /** Phase 8.1F.4: visual root. {@code rootOffsetM} is the ABSOLUTE Pose Studio scene root offset (Studio units, y and z as the exporter writes them); meaningful iff {@code hasRootOffset}. */
    public boolean hasRootOffset;
    public final Vector3f rootOffsetM = new Vector3f();

    Keyframe(final float keyPos, final boolean[] activeJoints, final Matrix3f[] localRotations) {
      this(keyPos, activeJoints, localRotations, false, false, false, new Vector3f(), new Matrix3f());
    }

    Keyframe(final float keyPos, final boolean[] activeJoints, final Matrix3f[] localRotations, final boolean hasWeaponPos, final boolean hasWeaponRot, final boolean weaponNative, final Vector3f weaponPosM, final Matrix3f weaponRotStudio) {
      this(keyPos, activeJoints, localRotations, hasWeaponPos, hasWeaponRot, weaponNative, weaponPosM, weaponRotStudio, false, new Vector3f(), new Matrix3f());
    }

    Keyframe(final float keyPos, final boolean[] activeJoints, final Matrix3f[] localRotations, final boolean hasWeaponPos, final boolean hasWeaponRot, final boolean weaponNative, final Vector3f weaponPosM, final Matrix3f weaponRotStudio,
      final boolean weaponHandRelative, final Vector3f handRelPosM, final Matrix3f handRelRot) {
      this.keyPos = keyPos;
      this.activeJoints = activeJoints;
      this.localRotations = localRotations;
      this.hasWeaponPos = hasWeaponPos;
      this.hasWeaponRot = hasWeaponRot;
      this.weaponNative = weaponNative;
      this.weaponPosM = weaponPosM;
      this.weaponRotStudio = weaponRotStudio;
      this.weaponHandRelative = weaponHandRelative;
      this.handRelPosM = handRelPosM;
      this.handRelRot = handRelRot;
    }

    boolean weaponKey() {
      return this.hasWeaponPos || this.hasWeaponRot || this.weaponHandRelative;
    }

    /** Whether this key moves the weapon position / rotation (NATIVE keys resolve to the production weapon; a hand-relative key moves both). */
    boolean affectsPos() {
      return !this.weaponNative && (this.hasWeaponPos || this.weaponHandRelative);
    }

    boolean affectsRot() {
      return !this.weaponNative && (this.hasWeaponRot || this.weaponHandRelative);
    }
  }

  /** Identity of the one weapon a body may replay: the Studio {@code weapon_name} (prop attach.json "prop") and the SHA-256 of the prop folder's manifest.json. {@code null} = this body accepts no weapon data. */
  public record WeaponIdentity(String name, String manifestSha256) { }

  /** Minimal read-only rig schema shared by V3 (FieldPartyRigSkin) and Dart V2 (DartFieldSkin) validation and replay. */
  public interface RigSchema {
    int joints();
    int bindVersion();
    int[] jointOrder();
    int jointIndex(String name);
    int parentOf(int joint);
    Vector3f pivotOf(int joint);
    float scale();
    String calibrationFingerprint();
    boolean importedCalibration();
    Matrix3f[] frames();

    static RigSchema forV3(final FieldPartyRigSkin skin) {
      final int[] order = skin.jointOrder();
      final Matrix3f[] frames = PoseStudioFieldPose.buildFrames(skin, order);
      return new RigSchema() {
        @Override public int joints() { return skin.joints(); }
        @Override public int bindVersion() { return 3; }
        @Override public int[] jointOrder() { return order; }
        @Override public int jointIndex(final String name) { return skin.jointIndex(name); }
        @Override public int parentOf(final int j) { return skin.parentOf(j); }
        @Override public Vector3f pivotOf(final int j) { return skin.pivotOf(j); }
        @Override public float scale() { return skin.scale(); }
        @Override public String calibrationFingerprint() { return skin.calibrationFingerprint(); }
        @Override public boolean importedCalibration() { return skin.importedCalibration(); }
        @Override public Matrix3f[] frames() { return frames; }
      };
    }

    static RigSchema forV2(final legend.game.submap.dartfield.DartFieldSkin skin) {
      final int[] order = hierarchyOrder(DART_V2_PARENTS);
      final Vector3f[] pivots = new Vector3f[DART_V2_NAMES.length];
      for(int j = 0; j < pivots.length; j++) {
        pivots[j] = skin.pivotOf(j);
      }
      final Matrix3f[] frames = buildFramesV2(order, DART_V2_PARENTS, pivots);
      return new RigSchema() {
        @Override public int joints() { return DART_V2_NAMES.length; }
        @Override public int bindVersion() { return 2; }
        @Override public int[] jointOrder() { return order; }
        @Override public int jointIndex(final String name) {
          for(int j = 0; j < DART_V2_NAMES.length; j++) {
            if(DART_V2_NAMES[j].equals(name)) {
              return j;
            }
          }
          return -1;
        }
        @Override public int parentOf(final int j) { return DART_V2_PARENTS[j]; }
        @Override public Vector3f pivotOf(final int j) { return pivots[j]; }
        @Override public float scale() { return skin.scale(); }
        @Override public String calibrationFingerprint() { return skin.calibrationFingerprint(); }
        @Override public boolean importedCalibration() { return false; }
        @Override public Matrix3f[] frames() { return frames; }
      };
    }
  }

  public static final String[] DART_V2_NAMES = {
    "LeftForeArm", "RightForeArm", "Spine", "LeftFoot", "RightFoot",
    "LeftHand", "RightHand", "Head", "Hips", "LeftLeg",
    "RightLeg", "LeftArm", "RightArm", "LeftUpLeg", "RightUpLeg"
  };
  public static final int[] DART_V2_PARENTS = {
    11, 12, 8, 9, 10,
    0, 1, 2, -1, 13,
    14, 2, 2, 8, 8
  };
  public static final int DART_V2_HIPS_ROLE = 8;
  public static final int DART_V2_RIGHT_HAND_ROLE = 6;
  public static final int DART_V2_LEFT_HAND_ROLE = 5;

  private static int[] hierarchyOrder(final int[] parents) {
    final int[] order = new int[parents.length];
    final boolean[] done = new boolean[parents.length];
    int next = 0;
    while(next < order.length) {
      boolean progress = false;
      for(int j = 0; j < parents.length; j++) {
        if(!done[j] && (parents[j] < 0 || done[parents[j]])) {
          order[next++] = j;
          done[j] = true;
          progress = true;
        }
      }
      if(!progress) {
        throw new IllegalArgumentException("Cyclic skeleton");
      }
    }
    return order;
  }

  private static Matrix3f[] buildFramesV2(final int[] order, final int[] parents, final Vector3f[] pivots) {
    final int n = parents.length;
    final List<List<Integer>> kids = new ArrayList<>();
    for(int j = 0; j < n; j++) {
      kids.add(new ArrayList<>());
    }
    for(int j = 0; j < n; j++) {
      if(parents[j] >= 0) {
        kids.get(parents[j]).add(j);
      }
    }
    final Matrix3f[] frames = new Matrix3f[n];
    final Vector3f[] dir = new Vector3f[n];
    for(final int j : order) {
      final Vector3f parentDir = parents[j] < 0 ? new Vector3f(0, 1, 0) : dir[parents[j]];
      Vector3f best = null;
      float bestDot = -2f;
      for(final int c : kids.get(j)) {
        final Vector3f d = new Vector3f(pivots[c]).sub(pivots[j]);
        if(d.lengthSquared() < 1e-12f) {
          continue;
        }
        d.normalize();
        final float dot = d.dot(parentDir);
        if(best == null || dot > bestDot) {
          best = d;
          bestDot = dot;
        }
      }
      if(best == null && parents[j] >= 0) {
        final Vector3f d = new Vector3f(pivots[j]).sub(pivots[parents[j]]);
        best = d.lengthSquared() < 1e-12f ? new Vector3f(parentDir) : d.normalize();
      }
      dir[j] = best != null ? best : new Vector3f(parentDir);
      final Vector3f y = dir[j];
      Vector3f ref = new Vector3f(1, 0, 0);
      if(Math.abs(y.dot(ref)) > 0.85f) {
        ref = new Vector3f(0, 0, 1);
      }
      final Vector3f x = new Vector3f(ref).fma(-ref.dot(y), y).normalize();
      final Vector3f z = new Vector3f(x).cross(y).normalize();
      final Matrix3f b = new Matrix3f();
      b.setColumn(0, x);
      b.setColumn(1, y);
      b.setColumn(2, z);
      frames[j] = b;
    }
    return frames;
  }

  public final String character;
  public final String sourceSha;
  public final String nativeModelSha;
  public final String keyframeFingerprint;
  public final String clipSha;
  public volatile String originName = "";
  public volatile String contentSha256 = "";
  private UserAnimationCorrections.Candidate userCandidate;
  public final int keyframeCount;
  public final int totalFrames;
  public final float fps;
  public final String battleClipType;
  public final String additionId;
  public final String drgnDir;
  public final int battleSlot;
  /** Value of the file's {@code runtime_replay_supported}; recorded only, replay is not enabled in this phase. */
  public final boolean runtimeReplayDeclared;
  public final List<String> correctedJoints;
  public final boolean blendRangeEnabled;
  public final float blendInStart, blendInEnd, blendOutStart, blendOutEnd, strength;
  public final Easing easing;
  public final boolean holdPose;
  public final List<Keyframe> keyframes;
  /** True if any keyframe carries weapon data (then {@code weaponName}/{@code weaponSha} were validated against the body's {@link WeaponIdentity}). */
  public final boolean hasWeapon;
  public final String weaponName, weaponSha;
  /** Rig joint index of the file's {@code hand_joint} when any key is HAND_RELATIVE (a holder hand: RightHand or LeftHand), else -1. */
  public final int handJointIndex;
  /** True if any weapon key is HAND_RELATIVE. */
  public final boolean hasHandRelative;
  /** True if any keyframe carries a visual root offset (Phase 8.1F.4; only accepted by bodies that opt in). */
  public final boolean hasRoot;
  private final List<Keyframe> weaponKeys;

  private BattleAnimationCorrection(final JsonObject o, final String clipSha, final String fingerprint, final int battleSlot, final List<String> corrected, final List<Keyframe> keyframes,
    final boolean blendRangeEnabled, final float blendInStart, final float blendInEnd, final float blendOutStart, final float blendOutEnd, final float strength, final Easing easing, final boolean holdPose, final int handJointIndex) {
    this.handJointIndex = handJointIndex;
    this.hasHandRelative = keyframes.stream().anyMatch(k -> k.weaponHandRelative);
    this.hasRoot = keyframes.stream().anyMatch(k -> k.hasRootOffset);
    this.character = o.get("character").getAsString();
    this.sourceSha = o.get("source_sha256").getAsString();
    this.nativeModelSha = o.get("native_model_sha256").getAsString();
    this.keyframeFingerprint = fingerprint;
    this.clipSha = clipSha;
    this.keyframeCount = o.get("keyframe_count").getAsInt();
    this.totalFrames = o.get("total_frames").getAsInt();
    this.fps = o.has("fps") ? o.get("fps").getAsFloat() : 15f;
    this.battleClipType = str(o, "battle_clip_type");
    this.additionId = str(o, "addition_id");
    this.drgnDir = str(o, "drgn_dir");
    this.battleSlot = battleSlot;
    this.runtimeReplayDeclared = o.has("runtime_replay_supported") && o.get("runtime_replay_supported").getAsBoolean();
    this.correctedJoints = List.copyOf(corrected);
    this.keyframes = List.copyOf(keyframes);
    this.weaponKeys = keyframes.stream().filter(Keyframe::weaponKey).toList();
    this.hasWeapon = !this.weaponKeys.isEmpty();
    this.weaponName = str(o, "weapon_name");
    this.weaponSha = str(o, "weapon_sha256");
    this.blendRangeEnabled = blendRangeEnabled;
    this.blendInStart = blendInStart;
    this.blendInEnd = blendInEnd;
    this.blendOutStart = blendOutStart;
    this.blendOutEnd = blendOutEnd;
    this.strength = strength;
    this.easing = easing;
    this.holdPose = holdPose;
  }

  private static String str(final JsonObject o, final String key) {
    return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
  }

  /**
   * Parses and validates a battle correction file. Everything is checked before an object exists; any problem throws {@link IOException} and the caller keeps production behaviour.
   *
   * @param expectedCharacter       battle character name of the body (for example {@code haschel})
   * @param expectedSourceSha       body {@code source_sha256} (also checked by {@link FieldPartyRigSkin})
   * @param expectedNativeModelSha  SHA-256 of the native battle model file the payload was fitted to (bind/manifest {@code native_sha256})
   */
  public static BattleAnimationCorrection load(final Path file, final FieldPartyRigSkin rig, final String expectedCharacter, final String expectedSourceSha, final String expectedNativeModelSha) throws IOException {
    return load(file, rig, expectedCharacter, expectedSourceSha, expectedNativeModelSha, null);
  }

  /** As {@link #load(Path, FieldPartyRigSkin, String, String, String)}; {@code weapon} names the one weapon this body may replay (null = weapon data is rejected). */
  public static BattleAnimationCorrection load(final Path file, final FieldPartyRigSkin rig, final String expectedCharacter, final String expectedSourceSha, final String expectedNativeModelSha, final WeaponIdentity weapon) throws IOException {
    return load(file, rig, expectedCharacter, expectedSourceSha, expectedNativeModelSha, weapon, false);
  }

  /** As above; {@code rootAllowed} (Phase 8.1F.4) lets this body replay a visual root offset. Bodies that do not opt in reject root keys exactly as before. */
  public static BattleAnimationCorrection load(final Path file, final FieldPartyRigSkin rig, final String expectedCharacter, final String expectedSourceSha, final String expectedNativeModelSha, final WeaponIdentity weapon, final boolean rootAllowed) throws IOException {
    return load(file, RigSchema.forV3(rig), expectedCharacter, expectedSourceSha, expectedNativeModelSha, weapon, rootAllowed);
  }

  public static BattleAnimationCorrection load(final Path file, final RigSchema rig, final String expectedCharacter, final String expectedSourceSha, final String expectedNativeModelSha, final WeaponIdentity weapon, final boolean rootAllowed) throws IOException {
    final byte[] bytes;
    final String text;
    try {
      bytes = Files.readAllBytes(file);
      text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    } catch(final IOException e) {
      throw new IOException("Malformed battle animation correction: " + file + ": " + e.getMessage(), e);
    }
    final BattleAnimationCorrection c = loadText(text, String.valueOf(file), rig, expectedCharacter, expectedSourceSha, expectedNativeModelSha, weapon, rootAllowed);
    c.originName = file.getFileName() != null ? file.getFileName().toString() : String.valueOf(file);
    c.contentSha256 = BattleCalibrationFingerprint.sha256(bytes);
    return c;
  }

  /**
   * Phase 11B: the same parse and validation as {@link #load(Path, FieldPartyRigSkin, String, String, String, WeaponIdentity, boolean)} for a correction held in memory (the live preview payload). {@code origin}
   * only names the source in messages. The rig is read for immutable metadata only (joint names, hierarchy), so this may run on any thread; nothing is applied to the game here.
   */
  public static BattleAnimationCorrection loadText(final String text, final String origin, final FieldPartyRigSkin rig, final String expectedCharacter, final String expectedSourceSha, final String expectedNativeModelSha, final WeaponIdentity weapon, final boolean rootAllowed) throws IOException {
    return loadText(text, origin, RigSchema.forV3(rig), expectedCharacter, expectedSourceSha, expectedNativeModelSha, weapon, rootAllowed);
  }

  public static BattleAnimationCorrection loadText(final String text, final String origin, final RigSchema rig, final String expectedCharacter, final String expectedSourceSha, final String expectedNativeModelSha, final WeaponIdentity weapon, final boolean rootAllowed) throws IOException {
    final JsonObject o;
    try {
      final JsonElement root = JsonParser.parseString(text);
      if(!root.isJsonObject()) {
        throw new IOException("not a JSON object");
      }
      o = root.getAsJsonObject();
    } catch(final IOException e) {
      throw new IOException("Malformed battle animation correction: " + origin + ": " + e.getMessage(), e);
    } catch(final RuntimeException e) {
      throw new IOException("Malformed battle animation correction JSON: " + origin, e);
    }
    try {
      return parse(o, rig, expectedCharacter, expectedSourceSha, expectedNativeModelSha, weapon, rootAllowed);
    } catch(final IOException e) {
      throw e;
    } catch(final RuntimeException e) {
      // Wrong JSON types and similar structural damage surface as unchecked exceptions from Gson; never let them escape as anything but a rejection.
      throw new IOException("Malformed battle animation correction content: " + origin + ": " + e.getMessage(), e);
    }
  }

  private static BattleAnimationCorrection parse(final JsonObject o, final RigSchema rig, final String expectedCharacter, final String expectedSourceSha, final String expectedNativeModelSha, final WeaponIdentity weapon, final boolean rootAllowed) throws IOException {
    keys(o, TOP_KEYS, "top-level");
    if(!o.has("version") || o.get("version").getAsInt() != VERSION || !o.has("format") || !FORMAT.equals(o.get("format").getAsString())) {
      throw new IOException("Not an hd-pose-studio-correction v1 file");
    }
    if(!o.has("domain") || !DOMAIN.equals(o.get("domain").getAsString())) {
      throw new IOException("Not a battle correction (domain must be \"battle\")");
    }
    require(o, "character");
    require(o, "source_sha256");
    require(o, "native_model_sha256");
    if(!expectedCharacter.equals(o.get("character").getAsString())) {
      throw new IOException("Correction character mismatch: expected " + expectedCharacter + " got " + o.get("character").getAsString());
    }
    if(!expectedSourceSha.equals(o.get("source_sha256").getAsString())) {
      throw new IOException("Correction source_sha256 mismatch");
    }
    if(!expectedNativeModelSha.equals(o.get("native_model_sha256").getAsString())) {
      throw new IOException("Correction native_model_sha256 mismatch");
    }
    if(rig.bindVersion() == 2) {
      if(rig.joints() != DART_V2_NAMES.length || !"dart".equalsIgnoreCase(expectedCharacter)) {
        throw new IOException("V2 battle correction replay supports accepted Dart V2 only");
      }
      validateCalibration(o, rig, expectedCharacter);
    } else {
      validateCalibration(o, rig, expectedCharacter);
      if(rig.joints() < 40) {
        throw new IOException("Battle correction replay supports V3 rigs only");
      }
    }
    if(!o.has("keyframe_count") || !o.has("total_frames")) {
      throw new IOException("Correction lacks keyframe_count/total_frames");
    }
    final int keyframeCount = o.get("keyframe_count").getAsInt();
    final int totalFrames = o.get("total_frames").getAsInt();
    if(keyframeCount <= 0 || totalFrames <= 0) {
      throw new IOException("Invalid keyframe_count/total_frames");
    }
    String fingerprint = str(o, "keyframe_fingerprint");
    String clipSha = str(o, "clip_sha256");
    int slot = -1;
    if(o.has("activation")) {
      final JsonObject act = o.getAsJsonObject("activation");
      keys(act, ACTIVATION_KEYS, "activation");
      if(act.has("domain") && !DOMAIN.equals(act.get("domain").getAsString())) {
        throw new IOException("Activation domain is not battle");
      }
      final String actFp = str(act, "keyframe_fingerprint");
      if(!actFp.isEmpty()) {
        if(!fingerprint.isEmpty() && !fingerprint.equals(actFp)) {
          throw new IOException("Conflicting keyframe_fingerprint in activation block");
        }
        fingerprint = actFp;
      }
      final String actClip = str(act, "clip_sha256");
      if(!actClip.isEmpty()) {
        if(!clipSha.isEmpty() && !clipSha.equals(actClip)) {
          throw new IOException("Conflicting clip_sha256 in activation block");
        }
        clipSha = actClip;
      }
      if(act.has("battle_slot")) {
        slot = act.get("battle_slot").getAsInt();
      }
    }
    if(!fingerprint.matches("[0-9a-f]{64}")) {
      throw new IOException("Correction has no valid keyframe_fingerprint (re-export the clip with the Phase 8.1B exporter); the raw clip_sha256 cannot be checked in the engine");
    }
    final String scope = o.has("scope") ? o.get("scope").getAsString() : "";
    if(!scope.isEmpty() && !SUPPORTED_SCOPES.contains(scope) && !(weapon != null && WEAPON_SCOPES.contains(scope)) && !(rootAllowed && ROOT_ONLY_SCOPE.equals(scope))) {
      throw new IOException("Unsupported battle correction scope: " + scope);
    }

    boolean blendRangeEnabled = false;
    float blendInStart = 0f, blendInEnd = 0f, blendOutStart = 0f, blendOutEnd = 0f, strength = 1f;
    Easing easing = Easing.SMOOTHSTEP;
    boolean holdPose = false;
    if(o.has("blend")) {
      final JsonObject b = o.getAsJsonObject("blend");
      keys(b, BLEND_KEYS, "blend");
      blendRangeEnabled = bool(b, "blend_range_enabled", false);
      blendInStart = num(b, "blend_in_start", 0f);
      blendInEnd = num(b, "blend_in_end", 0f);
      blendOutStart = num(b, "blend_out_start", 0f);
      blendOutEnd = num(b, "blend_out_end", 0f);
      strength = num(b, "strength", 1f);
      if(strength < 0f || strength > 1f) {
        throw new IOException("Correction blend strength out of [0,1]: " + strength);
      }
      if(b.has("easing")) {
        try {
          easing = Easing.valueOf(b.get("easing").getAsString());
        } catch(final IllegalArgumentException e) {
          throw new IOException("Unsupported correction easing: " + b.get("easing").getAsString(), e);
        }
      }
      holdPose = bool(b, "hold_pose", false);
    }

    if(!o.has("keyframes") || !o.get("keyframes").isJsonArray() || o.getAsJsonArray("keyframes").isEmpty()) {
      throw new IOException("Correction has no keyframes");
    }
    final Matrix3f[] frames = rig.frames();
    final List<Keyframe> keyframes = new ArrayList<>();
    final java.util.TreeSet<String> corrected = new java.util.TreeSet<>();
    for(final JsonElement el : o.getAsJsonArray("keyframes")) {
      keyframes.add(parseKeyframe(el.getAsJsonObject(), rig, frames, keyframeCount, corrected, weapon != null, rootAllowed));
    }
    keyframes.sort(Comparator.comparingDouble(k -> k.keyPos));
    for(int i = 1; i < keyframes.size(); i++) {
      if(keyframes.get(i).keyPos == keyframes.get(i - 1).keyPos) {
        throw new IOException("Duplicate correction key_pos " + keyframes.get(i).keyPos);
      }
    }
    final boolean weaponData = keyframes.stream().anyMatch(Keyframe::weaponKey);
    if(weaponData) {
      // Strict weapon identity: the file must name exactly the prop this body draws, by name and by the SHA-256 of the prop manifest (which pins mesh, texture and attach hashes).
      if(!weapon.name().equals(str(o, "weapon_name"))) {
        throw new IOException("Correction weapon_name mismatch: expected " + weapon.name() + " got " + str(o, "weapon_name"));
      }
      if(!weapon.manifestSha256().equals(str(o, "weapon_sha256"))) {
        throw new IOException("Correction weapon_sha256 mismatch (wrong or missing weapon identity)");
      }
    }
    if(WEAPON_SCOPES.contains(scope) && !weaponData) {
      throw new IOException("Weapon scope without any weapon keyframe data");
    }
    if(ROOT_ONLY_SCOPE.equals(scope)) {
      // Root translation only: every key carries a root offset and nothing else, so it can never rotate the pelvis or any joint, or touch the weapon.
      if(!corrected.isEmpty() || weaponData || !keyframes.stream().allMatch(k -> k.hasRootOffset)) {
        throw new IOException("ROOT_TRANSLATION_ONLY correction must carry only root offsets (no joint, no weapon)");
      }
    }
    if(scope.equals("WEAPON_ONLY") && !corrected.isEmpty()) {
      throw new IOException("WEAPON_ONLY correction must not edit joints");
    }
    int handJoint = -1;
    if(keyframes.stream().anyMatch(k -> k.weaponHandRelative)) {
      // Hand-relative keys are authored against one hand; the file must name it and it must be a holder hand of this rig. The per-frame holder check happens at replay.
      final String hj = str(o, "hand_joint");
      if(!hj.equals("RightHand") && !hj.equals("LeftHand")) {
        throw new IOException("HAND_RELATIVE weapon keys require hand_joint RightHand or LeftHand, got: " + hj);
      }
      handJoint = rig.jointIndex(hj);
      if(handJoint < 0) {
        throw new IOException("hand_joint is not a joint of this rig: " + hj);
      }
    }
    return new BattleAnimationCorrection(o, clipSha, fingerprint, slot, new ArrayList<>(corrected), keyframes, blendRangeEnabled, blendInStart, blendInEnd, blendOutStart, blendOutEnd, strength, easing, holdPose, handJoint);
  }

  private static Keyframe parseKeyframe(final JsonObject k, final RigSchema rig, final Matrix3f[] frames, final int keyframeCount, final java.util.Set<String> corrected, final boolean weaponAllowed, final boolean rootAllowed) throws IOException {
    keys(k, KEYFRAME_KEYS, "keyframe");
    final float keyPos = num(k, "key_pos", Float.NaN);
    if(!Float.isFinite(keyPos) || keyPos < 0f || keyPos > keyframeCount - 1) {
      throw new IOException("key_pos missing, non-finite or outside the clip: " + keyPos);
    }
    // A visual root offset is replayed only by bodies that opt in (Phase 8.1F.4); anywhere else it is rejected rather than silently dropped.
    final boolean hasRoot = bool(k, "has_root_offset", false);
    if(hasRoot && !rootAllowed) {
      throw new IOException("Root offset replay is not supported for this body (key_pos " + keyPos + ")");
    }
    final boolean hasWeaponPos = bool(k, "has_weapon_pos", false), hasWeaponRot = bool(k, "has_weapon_rot", false);
    final String mode = k.has("weapon_attach_mode") ? k.get("weapon_attach_mode").getAsString() : "WORLD";
    if(!"WORLD".equals(mode) && !"NATIVE".equals(mode) && !"HAND_RELATIVE".equals(mode)) {
      throw new IOException("Unsupported weapon_attach_mode (WORLD, NATIVE and HAND_RELATIVE only): " + mode);
    }
    final boolean handRelative = "HAND_RELATIVE".equals(mode);
    if(!handRelative && (k.has("hand_rel_pos_m") || k.has("hand_rel_euler"))) {
      throw new IOException("hand_rel_* fields on a key that is not HAND_RELATIVE (key_pos " + keyPos + ")");
    }
    if((hasWeaponPos || hasWeaponRot || handRelative) && !weaponAllowed) {
      throw new IOException("Weapon correction replay is not supported for this body (key_pos " + keyPos + ")");
    }
    final Vector3f handRelPos = new Vector3f();
    final Matrix3f handRelRot = new Matrix3f();
    if(handRelative) {
      if(!k.has("hand_rel_pos_m") || !k.has("hand_rel_euler")) {
        throw new IOException("HAND_RELATIVE key lacks hand_rel_pos_m / hand_rel_euler (key_pos " + keyPos + ")");
      }
      final JsonArray rp = k.getAsJsonArray("hand_rel_pos_m"), re = k.getAsJsonArray("hand_rel_euler");
      if(rp.size() != 3 || re.size() != 3) {
        throw new IOException("Expected 3 components in hand_rel_pos_m / hand_rel_euler (key_pos " + keyPos + ")");
      }
      handRelPos.set(rp.get(0).getAsFloat(), rp.get(1).getAsFloat(), rp.get(2).getAsFloat());
      final float ex = re.get(0).getAsFloat(), ey = re.get(1).getAsFloat(), ez = re.get(2).getAsFloat();
      if(!handRelPos.isFinite() || Math.abs(handRelPos.x) > 100f || Math.abs(handRelPos.y) > 100f || Math.abs(handRelPos.z) > 100f
        || !Float.isFinite(ex) || !Float.isFinite(ey) || !Float.isFinite(ez) || Math.abs(ex) > 360f || Math.abs(ey) > 360f || Math.abs(ez) > 360f) {
        throw new IOException("Invalid hand-relative weapon values at key_pos " + keyPos);
      }
      // Field convention (FieldAnimationCorrection): Euler matrix times the Studio-to-native flip.
      handRelRot.set(PoseStudioFieldPose.eulerMatrix(ex, ey, ez)).mul(new Matrix3f().scaling(1f, -1f, -1f));
    }
    final int n = rig.joints();
    final boolean[] active = new boolean[n];
    if(k.has("active_joints")) {
      for(final JsonElement je : k.getAsJsonArray("active_joints")) {
        final int idx = rig.jointIndex(je.getAsString());
        if(idx < 0) {
          throw new IOException("Unknown joint in active_joints: " + je.getAsString());
        }
        active[idx] = true;
        corrected.add(je.getAsString());
      }
    }
    if(!k.has("pose") || !k.get("pose").isJsonObject()) {
      throw new IOException("Missing pose object in correction keyframe");
    }
    final JsonObject p = k.getAsJsonObject("pose");
    keys(p, POSE_KEYS, "pose");
    final Matrix3f[] local = new Matrix3f[n];
    for(int j = 0; j < n; j++) {
      local[j] = new Matrix3f();
    }
    if(p.has("joints")) {
      for(final var entry : p.getAsJsonObject("joints").entrySet()) {
        final int idx = rig.jointIndex(entry.getKey());
        if(idx < 0) {
          throw new IOException("Unknown joint in pose.joints: " + entry.getKey());
        }
        final JsonArray a = entry.getValue().getAsJsonArray();
        if(a.size() != 3) {
          throw new IOException("Expected 3 Euler angles for joint " + entry.getKey());
        }
        final float rx = a.get(0).getAsFloat(), ry = a.get(1).getAsFloat(), rz = a.get(2).getAsFloat();
        if(!Float.isFinite(rx) || !Float.isFinite(ry) || !Float.isFinite(rz) || Math.abs(rx) > 180f || Math.abs(ry) > 180f || Math.abs(rz) > 180f) {
          throw new IOException("Invalid Euler angle for joint " + entry.getKey());
        }
        local[idx].set(frames[idx]).mul(PoseStudioFieldPose.eulerMatrix(rx, ry, rz)).mul(new Matrix3f(frames[idx]).transpose());
      }
    }
    final Vector3f weaponPos = new Vector3f();
    final Matrix3f weaponRot = new Matrix3f();
    if(p.has("weapon")) {
      final JsonObject w = p.getAsJsonObject("weapon");
      keys(w, WEAPON_KEYS, "pose.weapon");
      if(w.has("visible") && !w.get("visible").getAsBoolean()) {
        throw new IOException("Weapon visibility editing is not supported (native scripts own visibility) at key_pos " + keyPos);
      }
      if(hasWeaponPos || hasWeaponRot) {
        if(w.has("pos_m")) {
          final JsonArray a = w.getAsJsonArray("pos_m");
          if(a.size() != 3) {
            throw new IOException("Expected 3 weapon position components");
          }
          weaponPos.set(a.get(0).getAsFloat(), a.get(1).getAsFloat(), a.get(2).getAsFloat());
        }
        if(w.has("euler")) {
          final JsonArray a = w.getAsJsonArray("euler");
          if(a.size() != 3) {
            throw new IOException("Expected 3 weapon Euler angles");
          }
          final float ex = a.get(0).getAsFloat(), ey = a.get(1).getAsFloat(), ez = a.get(2).getAsFloat();
          if(!Float.isFinite(ex) || !Float.isFinite(ey) || !Float.isFinite(ez) || Math.abs(ex) > 360f || Math.abs(ey) > 360f || Math.abs(ez) > 360f) {
            throw new IOException("Invalid weapon Euler angle at key_pos " + keyPos);
          }
          weaponRot.set(PoseStudioFieldPose.eulerMatrix(ex, ey, ez));
        }
        if(!weaponPos.isFinite() || Math.abs(weaponPos.x) > 100f || Math.abs(weaponPos.y) > 100f || Math.abs(weaponPos.z) > 100f) {
          throw new IOException("Invalid weapon position at key_pos " + keyPos);
        }
      }
    }
    final Keyframe key = new Keyframe(keyPos, active, local, hasWeaponPos, hasWeaponRot, "NATIVE".equals(mode), weaponPos, weaponRot, handRelative, handRelPos, handRelRot);
    if(hasRoot) {
      // Visual root (Phase 8.1F.4): the absolute Pose Studio scene root offset. Grounding (floor snap) is not replayed; a key that asks for it is rejected rather than half-applied.
      if(!p.has("root_offset_m") || !p.get("root_offset_m").isJsonArray() || p.getAsJsonArray("root_offset_m").size() != 3) {
        throw new IOException("has_root_offset without a 3-component pose.root_offset_m (key_pos " + keyPos + ")");
      }
      final JsonArray ro = p.getAsJsonArray("root_offset_m");
      key.rootOffsetM.set(ro.get(0).getAsFloat(), ro.get(1).getAsFloat(), ro.get(2).getAsFloat());
      if(!key.rootOffsetM.isFinite() || Math.abs(key.rootOffsetM.x) > MAX_ROOT_OFFSET || Math.abs(key.rootOffsetM.y) > MAX_ROOT_OFFSET || Math.abs(key.rootOffsetM.z) > MAX_ROOT_OFFSET) {
        throw new IOException("Invalid root offset at key_pos " + keyPos);
      }
      if(p.has("ground") && p.get("ground").getAsBoolean()) {
        throw new IOException("Root offset with grounding is not supported (turn on 'Preserve Battle Root Y'; key_pos " + keyPos + ")");
      }
      key.hasRootOffset = true;
    }
    return key;
  }

  /** Sanity bound for an authored root offset component, in Studio units (metres of the Studio scene). */
  private static final float MAX_ROOT_OFFSET = 10f;

  // ---- identity -------------------------------------------------------------------------------------------------------------------------------------

  /** SHA-256 (lower-case hex) of the decoded keyframes: key count, part count, then rotate xyz and translate xyz (float bits) of every part of every key. */
  public static String fingerprint(final Keyframe0c[][] keyframes) {
    try {
      final MessageDigest h = MessageDigest.getInstance("SHA-256");
      final ByteBuffer head = ByteBuffer.allocate(8);
      head.putInt(keyframes.length).putInt(keyframes.length == 0 ? 0 : keyframes[0].length);
      h.update(head.array());
      final ByteBuffer b = ByteBuffer.allocate(24);
      for(final Keyframe0c[] key : keyframes) {
        for(final Keyframe0c part : key) {
          b.clear();
          b.putFloat(part.rotate_00.x).putFloat(part.rotate_00.y).putFloat(part.rotate_00.z).putFloat(part.translate_06.x).putFloat(part.translate_06.y).putFloat(part.translate_06.z);
          h.update(b.array());
        }
      }
      return HexFormat.of().formatHex(h.digest());
    } catch(final java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private Object fingerprintSource;
  private String fingerprintCached;

  /** True if the playing clip is exactly the one this correction was authored on (decoded content, key count and frame count). Caches the fingerprint per {@code keyframes_90} instance. */
  public boolean matchesClip(final Model124 model) {
    if(model == null || model.keyframes_90 == null || model.keyframes_90.length != this.keyframeCount || model.totalFrames_9a != this.totalFrames) {
      return false;
    }
    if(this.fingerprintSource != model.keyframes_90) {
      this.fingerprintCached = fingerprint(model.keyframes_90);
      this.fingerprintSource = model.keyframes_90;
    }
    return this.keyframeFingerprint.equals(this.fingerprintCached);
  }

  /**
   * Position, in Studio key units, of the pose the native parts hold when a battle model is drawn (Phase 8.1F.3A.2). The battle ticker ({@code BattleEntity27c.bentTicker} ->
   * {@code Models.animateModel}) writes the pose for the current key and only THEN increments {@code currentKeyframe_94}, and the HD body is queued after the render, so at draw time the counter
   * is one key ahead of the pose: state {@code (c, s)} shows {@code c - 1 + s / framesPerKey} (framesPerKey = {@code round(2 * interpolationScale)}, halved when interpolation is disabled, where
   * {@code s} stays 0 at the usual scale 1). Clip start ({@code c == 0}) is key 0. The loop-restart frame ({@code c == 0, s > 0}) is really a last-key to first-key wrap segment that no authored key
   * can address; it is reported as key 0. Same convention as {@link FieldAnimationCorrection#keyPosForModel}; measured against the pose the parts really hold in the timing investigation
   * ({@code docs/phase8-1f3a1-battle-animation-timing-2026-11-29.md}). With interpolation scales above 1 the engine compounds rotation at fractional states, so those are only approximate.
   */
  public static float keyPos(final Model124 model) {
    final int count = model.keyframes_90 != null ? model.keyframes_90.length : 0;
    if(count <= 1 || model.currentKeyframe_94 <= 0) {
      return 0f;
    }
    // Models.animateModel divides by framesPerKeyframe, or by half of it when interpolation is disabled (then s only exceeds 0 for scales above 1).
    final int perKey = Math.max(1, Math.round(2 * model.interpolationScale));
    final int divisor = model.disableInterpolation_a2 ? Math.max(1, perKey / 2) : perKey;
    final float kp = model.currentKeyframe_94 - 1 + (float)model.subFrameIndex / divisor;
    return Math.max(0f, Math.min(count - 1, kp));
  }

  /** Blend weight at {@code keyPos}; same rule as the field evaluator and Studio ({@code StudioCorrectionLayer.blendWeightAt}). */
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

  // ---- replay: active-joint override (Phase 8.1C.2) ----------------------------------------------------------------------------------------------

  /** Frames in which a matched correction was applied / clip matched but weight was zero, since start (diagnostics and tests). */
  public static long appliedFrames, matchedInactiveFrames;

  private int[] order;
  private int[] parents;
  private Matrix3f[] original, productionLocal;
  private boolean[] moved;
  private final Matrix3f flipX = new Matrix3f().scaling(1f, -1f, -1f);
  private final Matrix3f tmpLocal = new Matrix3f(), tmpTarget = new Matrix3f(), tmpA = new Matrix3f(), tmpB = new Matrix3f();
  private final org.joml.Quaternionf q0 = new org.joml.Quaternionf(), q1 = new org.joml.Quaternionf();

  private void prepare(final FieldPartyRigSkin rig) {
    if(this.order != null) {
      return;
    }
    final int n = rig.joints();
    this.order = rig.jointOrder();
    this.parents = new int[n];
    this.original = new Matrix3f[n];
    this.productionLocal = new Matrix3f[n];
    this.moved = new boolean[n];
    for(int j = 0; j < n; j++) {
      this.parents[j] = rig.parentOf(j);
      this.original[j] = new Matrix3f();
      this.productionLocal[j] = new Matrix3f();
    }
  }

  private void slerp(final Matrix3f a, final Matrix3f b, final float t, final Matrix3f out) {
    if(t <= 1e-4f) {
      out.set(a);
    } else if(t >= 1f - 1e-4f) {
      out.set(b);
    } else {
      this.q0.setFromNormalized(a);
      this.q1.setFromNormalized(b);
      out.set(this.q0.slerp(this.q1, t));
    }
  }

  /**
   * Applies this correction on top of PRODUCTION-final joint mappings (the state after native rotations, wrist caps, production corrections, reach and the grip/fist-curl stage; the
   * rig's final-corrector hook, so it runs exactly once per pose solve and never sees its own output). Each active joint's local rotation (relative to its parent) is slerped from the
   * production-corrected local rotation toward the authored one by the blend weight; inactive joints keep their production local rotation and follow a moved parent. Joints whose
   * ancestors and themselves are inactive are left bit-identical. Root translation, grounding and weapons are not touched.
   *
   * @return true if the correction changed the pose (weight above zero)
   */
  public boolean applyOverride(final float keyPos, final FieldPartyRigSkin rig, final Matrix3f[] mappings) {
    final float weight = this.blendWeightAt(keyPos);
    if(weight <= 1e-4f) {
      return false;
    }
    if(this.correctedJoints.isEmpty()) {
      return false;   // weapon-only correction: the skeleton stays production
    }
    this.prepare(rig);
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
          t = this.holdPose || span <= 1e-4f ? 0f : (keyPos - a.keyPos) / span;
          break;
        }
      }
    }
    for(final int j : this.order) {
      this.original[j].set(mappings[j]);
    }
    for(final int j : this.order) {
      final int p = this.parents[j];
      if(p < 0) {
        this.productionLocal[j].set(this.flipX).mul(this.original[j]);
      } else {
        this.productionLocal[j].set(this.original[p]).transpose().mul(this.original[j]);
      }
    }
    for(final int j : this.order) {
      final int p = this.parents[j];
      final boolean a0 = k0.activeJoints[j], a1 = k1.activeJoints[j];
      this.moved[j] = a0 || a1 || (p >= 0 && this.moved[p]);
      if(!this.moved[j]) {
        continue;   // untouched branch: production mapping stays bit-identical
      }
      if(a0 || a1) {
        this.slerp(a0 ? k0.localRotations[j] : this.productionLocal[j], a1 ? k1.localRotations[j] : this.productionLocal[j], t, this.tmpTarget);
        this.slerp(this.productionLocal[j], this.tmpTarget, weight, this.tmpLocal);
      } else {
        this.tmpLocal.set(this.productionLocal[j]);
      }
      if(p < 0) {
        mappings[j].set(this.flipX).mul(this.tmpLocal);
      } else {
        mappings[j].set(mappings[p]).mul(this.tmpLocal);
      }
    }
    return true;
  }

  /** Frames in which a matched correction shifted the skinned pose by a visual root offset (diagnostics and tests). */
  public static long rootAppliedFrames;

  /**
   * Phase 8.1F.4 visual root: shifts the SKINNED pose (joints and mesh, through the rig's root-shift hook) so the body is drawn at Studio's corrected root. The shift is {@code weight * (c - b)} in Studio
   * units, where {@code b} is the baseline root (the native hips displacement the exporters call the clip root offset, read from the playing model) and {@code c} the keys' absolute root offsets
   * interpolated like the joint keys (a side without a root key stays at {@code b}), the same evaluation Pose Studio performs. Only the drawn skin moves: the model's entity transform, native
   * movement, scripts, hit timing and the weapon's WORLD frame (Studio scene space, which already contains the root offset) are untouched, and hand-relative / carried weapons follow because they are
   * derived from the shifted joint affines. Called from the final stage, which runs inside every pose solve before the shift is applied to the affines.
   *
   * @return true if a shift was applied
   */
  public boolean applyRoot(final float keyPos, final FieldPartyRigSkin rig, final Model124 model) {
    final float weight = this.blendWeightAt(keyPos);
    if(!this.hasRoot || weight <= 1e-4f) {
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
          t = this.holdPose || span <= 1e-4f ? 0f : (keyPos - a.keyPos) / span;
          break;
        }
      }
    }
    if(!k0.hasRootOffset && !k1.hasRootOffset) {
      return false;
    }
    final Vector3f delta = rig.nativeHipsDelta(model);
    final float inv = 1f / rig.scale();
    final float bx = delta.x * inv, by = -delta.y * inv, bz = -delta.z * inv;   // baseline root in Studio units (exporter convention)
    final float r0x = k0.hasRootOffset ? k0.rootOffsetM.x : bx, r0y = k0.hasRootOffset ? k0.rootOffsetM.y : by, r0z = k0.hasRootOffset ? k0.rootOffsetM.z : bz;
    final float r1x = k1.hasRootOffset ? k1.rootOffsetM.x : bx, r1y = k1.hasRootOffset ? k1.rootOffsetM.y : by, r1z = k1.hasRootOffset ? k1.rootOffsetM.z : bz;
    final float cx = r0x + (r1x - r0x) * t, cy = r0y + (r1y - r0y) * t, cz = r0z + (r1z - r0z) * t;
    rig.setVisualRootShift((cx - bx) * weight, (cy - by) * weight, (cz - bz) * weight);
    return true;
  }

  /** The rig's final-corrector for a set of loaded corrections: the first one whose decoded clip matches the playing clip is applied; everything else is production. */
  public static FieldPartyRigSkin.Corrector finalStage(final List<BattleAnimationCorrection> corrections) {
    final List<BattleAnimationCorrection> list = List.copyOf(corrections);
    final boolean anyRoot = list.stream().anyMatch(c -> c.hasRoot);
    return (rig, mappings, model) -> {
      if(anyRoot) {
        rig.clearVisualRootShift();   // no stale shift from a previous clip, key or frame; absent root keys leave the rig exactly as before
      }
      for(final BattleAnimationCorrection c : list) {
        if(c.matchesClip(model)) {
          applyOne(c, rig, mappings, model);
          return;
        }
      }
    };
  }

  /** One matched correction's joint and root replay for this frame (shared by the production final stage and the Phase 11B live preview stage). */
  private static void applyOne(final BattleAnimationCorrection c, final FieldPartyRigSkin rig, final Matrix3f[] mappings, final Model124 model) {
    final float kp = keyPos(model);
    if(c.hasRoot && c.applyRoot(kp, rig, model)) {
      rootAppliedFrames++;
      c.reportUserApplication();
    }
    if(c.correctedJoints.isEmpty()) {
      return;   // weapon-only or root-only correction: no joint override
    }
    if(c.applyOverride(kp, rig, mappings)) {
      appliedFrames++;
      c.reportUserApplication();
    } else {
      matchedInactiveFrames++;
    }
  }

  /** Dart V2 joint override: preserves V2 15-role LBS bind/scale while blending active Studio joint rotations in the 15-role hierarchy. */
  public boolean applyOverrideV2(final float keyPos, final Matrix3f[] linears, final Vector3f[] translations) {
    final float weight = this.blendWeightAt(keyPos);
    if(weight <= 1e-4f || this.correctedJoints.isEmpty()) {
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
          t = this.holdPose || span <= 1e-4f ? 0f : (keyPos - a.keyPos) / span;
          break;
        }
      }
    }
    final int roles = DART_V2_NAMES.length;
    final int[] ord = hierarchyOrder(DART_V2_PARENTS);
    final Matrix3f[] prodRot = new Matrix3f[roles];
    final Matrix3f[] residual = new Matrix3f[roles];
    final Matrix3f[] prodLocal = new Matrix3f[roles];
    final Matrix3f[] finalRot = new Matrix3f[roles];
    final Vector3f[] origTrans = new Vector3f[roles];
    final boolean[] mv = new boolean[roles];
    for(int r = 0; r < roles; r++) {
      prodRot[r] = new Matrix3f().set(new Quaternionf().setFromUnnormalized(linears[r]));
      residual[r] = new Matrix3f(prodRot[r]).transpose().mul(linears[r]);
      origTrans[r] = new Vector3f(translations[r]);
      finalRot[r] = new Matrix3f(prodRot[r]);
    }
    for(final int j : ord) {
      final int p = DART_V2_PARENTS[j];
      prodLocal[j] = p < 0 ? new Matrix3f(this.flipX).mul(prodRot[j]) : new Matrix3f(prodRot[p]).transpose().mul(prodRot[j]);
    }
    for(final int j : ord) {
      final int p = DART_V2_PARENTS[j];
      final boolean a0 = k0.activeJoints[j], a1 = k1.activeJoints[j];
      mv[j] = a0 || a1 || (p >= 0 && mv[p]);
      if(!mv[j]) {
        continue;
      }
      if(a0 || a1) {
        this.slerp(a0 ? k0.localRotations[j] : prodLocal[j], a1 ? k1.localRotations[j] : prodLocal[j], t, this.tmpTarget);
        this.slerp(prodLocal[j], this.tmpTarget, weight, this.tmpLocal);
      } else {
        this.tmpLocal.set(prodLocal[j]);
      }
      if(p < 0) {
        finalRot[j].set(this.flipX).mul(this.tmpLocal);
      } else {
        finalRot[j].set(finalRot[p]).mul(this.tmpLocal);
        final Matrix3f parentDelta = new Matrix3f(finalRot[p]).mul(new Matrix3f(prodRot[p]).transpose());
        translations[j].set(translations[p]).add(parentDelta.transform(new Vector3f(origTrans[j]).sub(origTrans[p])));
      }
      linears[j].set(finalRot[j]).mul(residual[j]);
    }
    return true;
  }

  /** Dart V2 visual root shift (skinned pose only; native entity transform and timing are untouched). */
  public boolean applyRootV2(final float keyPos, final legend.game.submap.dartfield.DartFieldSkin skin, final Model124 model, final Vector3f[] translations) {
    final float weight = this.blendWeightAt(keyPos);
    if(!this.hasRoot || weight <= 1e-4f) {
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
          t = this.holdPose || span <= 1e-4f ? 0f : (keyPos - a.keyPos) / span;
          break;
        }
      }
    }
    if(!k0.hasRootOffset && !k1.hasRootOffset) {
      return false;
    }
    final Vector3f delta = skin.nativeHipsDelta(model);
    final float scale = skin.scale();
    final float inv = 1f / scale;
    final float bx = delta.x * inv, by = -delta.y * inv, bz = -delta.z * inv;
    final float r0x = k0.hasRootOffset ? k0.rootOffsetM.x : bx, r0y = k0.hasRootOffset ? k0.rootOffsetM.y : by, r0z = k0.hasRootOffset ? k0.rootOffsetM.z : bz;
    final float r1x = k1.hasRootOffset ? k1.rootOffsetM.x : bx, r1y = k1.hasRootOffset ? k1.rootOffsetM.y : by, r1z = k1.hasRootOffset ? k1.rootOffsetM.z : bz;
    final float cx = r0x + (r1x - r0x) * t, cy = r0y + (r1y - r0y) * t, cz = r0z + (r1z - r0z) * t;
    final float sx = (cx - bx) * weight * scale, sy = -(cy - by) * weight * scale, sz = -(cz - bz) * weight * scale;
    for(final Vector3f tr : translations) {
      tr.add(sx, sy, sz);
    }
    return true;
  }

  private static void applyOneV2(final BattleAnimationCorrection c, final legend.game.submap.dartfield.DartFieldSkin skin, final Matrix3f[] linears, final Vector3f[] translations, final Model124 model) {
    final float kp = keyPos(model);
    if(!c.correctedJoints.isEmpty()) {
      if(c.applyOverrideV2(kp, linears, translations)) {
        appliedFrames++;
        c.reportUserApplication();
      } else {
        matchedInactiveFrames++;
      }
    }
    if(c.hasRoot && c.applyRootV2(kp, skin, model, translations)) {
      rootAppliedFrames++;
      c.reportUserApplication();
    }
  }

  /** Captures Dart V2's current rendered pose ({@code joints} + {@code root_offset_m}) using the ExportBattleAnimation V2 convention. */
  public static JsonObject captureV2Pose(final legend.game.submap.dartfield.DartFieldSkin skin) {
    final int roles = DART_V2_NAMES.length;
    final int[] ord = hierarchyOrder(DART_V2_PARENTS);
    final Vector3f[] pivots = new Vector3f[roles];
    final Matrix3f[] worldRot = new Matrix3f[roles];
    for(int r = 0; r < roles; r++) {
      pivots[r] = skin.pivotOf(r);
      worldRot[r] = new Matrix3f().set(new Quaternionf().setFromUnnormalized(skin.roleLinear(r)));
    }
    final Matrix3f[] frames = buildFramesV2(ord, DART_V2_PARENTS, pivots);
    final Matrix3f nativeAxes = new Matrix3f().scaling(1f, -1f, -1f);
    final JsonObject joints = new JsonObject();
    for(final int j : ord) {
      final int p = DART_V2_PARENTS[j];
      final Matrix3f local = p < 0 ? new Matrix3f(nativeAxes).mul(worldRot[j]) : new Matrix3f(worldRot[p]).transpose().mul(worldRot[j]);
      final Matrix3f q = new Matrix3f(frames[j]).transpose().mul(local).mul(frames[j]);
      final float[] e = eulerAnglesDeg(q);
      if(Math.abs(e[0]) > 1e-4f || Math.abs(e[1]) > 1e-4f || Math.abs(e[2]) > 1e-4f) {
        final JsonArray a = new JsonArray();
        a.add(Math.round(e[0] * 100f) / 100f);
        a.add(Math.round(e[1] * 100f) / 100f);
        a.add(Math.round(e[2] * 100f) / 100f);
        joints.add(DART_V2_NAMES[j], a);
      }
    }
    final Vector3f delta = skin.lastHipsDelta();
    final float inv = 1f / skin.scale();
    final JsonArray rootOff = new JsonArray();
    rootOff.add(Math.round(delta.x * inv * 10000f) / 10000f);
    rootOff.add(Math.round(-delta.y * inv * 10000f) / 10000f);
    rootOff.add(Math.round(-delta.z * inv * 10000f) / 10000f);
    final JsonObject pose = new JsonObject();
    pose.add("joints", joints);
    pose.add("root_offset_m", rootOff);
    return pose;
  }

  private static float[] eulerAnglesDeg(final Matrix3f q) {
    final float r02 = q.m20, r12 = q.m21, r22 = q.m22, r01 = q.m10, r00 = q.m00;
    final float y = (float)Math.asin(Math.max(-1f, Math.min(1f, r02)));
    final float x;
    final float z;
    if(Math.abs(r02) < 0.999999f) {
      x = (float)Math.atan2(-r12, r22);
      z = (float)Math.atan2(-r01, r00);
    } else {
      x = (float)Math.atan2(q.m12, q.m11);
      z = 0f;
    }
    return new float[] {(float)Math.toDegrees(x), (float)Math.toDegrees(y), (float)Math.toDegrees(z)};
  }

  // ---- weapon replay (Phase 8.1F.2): rigid X-aligned prop, WORLD/NATIVE modes ------------------------------------------------------------------------------

  /** Frames (solves of the weapon stage) in which a matched correction changed the weapon / matched but had zero weight (diagnostics and tests). */
  public static long weaponAppliedFrames, weaponMatchedInactiveFrames;

  /** Test telemetry (-Dhdbattle.animTrace=true): the latest drawn weapon world matrix and model root, row-major 3x3 then translation. */
  public static final boolean TRACE = Boolean.getBoolean("hdbattle.animTrace");
  public static final float[] LAST_WEAPON_WORLD = new float[12], LAST_ROOT = new float[12];

  public static void recordWeapon(final Matrix4f world) {
    for(int r = 0; r < 3; r++) {
      for(int c = 0; c < 3; c++) {
        LAST_WEAPON_WORLD[r * 3 + c] = world.get(c, r);
      }
    }
    LAST_WEAPON_WORLD[9] = world.m30();
    LAST_WEAPON_WORLD[10] = world.m31();
    LAST_WEAPON_WORLD[11] = world.m32();
  }

  public static void recordRoot(final MV root) {
    for(int r = 0; r < 3; r++) {
      for(int c = 0; c < 3; c++) {
        LAST_ROOT[r * 3 + c] = root.get(c, r);
      }
    }
    LAST_ROOT[9] = root.transfer.x;
    LAST_ROOT[10] = root.transfer.y;
    LAST_ROOT[11] = root.transfer.z;
  }

  /** Test telemetry (Phase 8.1F.3A): holder side (0 right, 1 left, -1 none), the holder hand joint world matrix (row-major 3x3 then translation) and the HD palm point, as of the latest draw. */
  public static int lastHolderSide = -1;
  /** Battle key position of the model at the moment of the latest draw (test telemetry): the state the draw itself used, independent of when a harness reads the model. */
  public static float lastDrawKeyPos = Float.NaN;
  public static final float[] LAST_HAND_WORLD = new float[12], LAST_PALM = new float[3];

  public static void recordHolder(final int side, final MV hand, final Vector3f palm) {
    lastHolderSide = side;
    if(hand == null) {
      java.util.Arrays.fill(LAST_HAND_WORLD, Float.NaN);
      java.util.Arrays.fill(LAST_PALM, Float.NaN);
      return;
    }
    for(int r = 0; r < 3; r++) {
      for(int c = 0; c < 3; c++) {
        LAST_HAND_WORLD[r * 3 + c] = hand.get(c, r);
      }
    }
    LAST_HAND_WORLD[9] = hand.transfer.x;
    LAST_HAND_WORLD[10] = hand.transfer.y;
    LAST_HAND_WORLD[11] = hand.transfer.z;
    LAST_PALM[0] = palm.x;
    LAST_PALM[1] = palm.y;
    LAST_PALM[2] = palm.z;
  }

  private final Vector3f wPosA = new Vector3f(), wPosB = new Vector3f(), wNativePos = new Vector3f(), wTmpPos = new Vector3f();
  private final Matrix3f wRotA = new Matrix3f(), wRotB = new Matrix3f(), wNativeRot = new Matrix3f(), wTmpRot = new Matrix3f();
  private final Quaternionf wQ0 = new Quaternionf(), wQ1 = new Quaternionf();
  private final MV handMv = new MV();
  private final Matrix3f wHandRot = new Matrix3f();
  private Keyframe sel0, sel1;
  private float selT;

  /** Frames (draws) in which a HAND_RELATIVE weapon was applied, and frames in which it was deactivated because the native holder hand was not the authored hand (diagnostics and tests). */
  public static long weaponHandRelativeFrames, weaponHolderMismatchFrames;

  /** Selects the two weapon keys bracketing {@code keyPos} (same rule as the joint stage) into {@code sel0/sel1/selT}. */
  private void selectWeaponKeys(final float keyPos) {
    final int n = this.weaponKeys.size();
    Keyframe k0 = this.weaponKeys.get(0);
    Keyframe k1 = this.weaponKeys.get(n - 1);
    float t = 0f;
    if(keyPos <= k0.keyPos) {
      k1 = k0;
    } else if(keyPos >= k1.keyPos) {
      k0 = k1;
    } else {
      for(int i = 0; i < n - 1; i++) {
        final Keyframe a = this.weaponKeys.get(i), b = this.weaponKeys.get(i + 1);
        if(keyPos >= a.keyPos && keyPos <= b.keyPos) {
          k0 = a;
          k1 = b;
          final float span = b.keyPos - a.keyPos;
          t = this.holdPose || span <= 1e-4f ? 0f : (keyPos - a.keyPos) / span;
          break;
        }
      }
    }
    this.sel0 = k0;
    this.sel1 = k1;
    this.selT = t;
  }

  /**
   * Phase 8.1F.3A: how strongly a HAND_RELATIVE weapon override owns the holder hand this frame (0 when there is none). Non-zero only when this correction has hand-relative keys among the keys
   * bracketing {@code keyPos}, the blend weight is above zero and the native holder hand is the authored hand. The body uses it to fade out the native-shaft hand reach (which turns the HD
   * hand to wrap the NATIVE shaft) so the hand keeps the orientation Pose Studio authored the weapon against; with 0 the production reach is bit-identical.
   */
  public float handRelativeWeight(final float keyPos, final int holderHandJoint) {
    if(!this.hasHandRelative) {
      return 0f;
    }
    final float weight = this.blendWeightAt(keyPos);
    if(weight <= 1e-4f) {
      return 0f;
    }
    this.selectWeaponKeys(keyPos);
    if(!(this.sel0.weaponHandRelative && !this.sel0.weaponNative) && !(this.sel1.weaponHandRelative && !this.sel1.weaponNative)) {
      return 0f;
    }
    return holderHandJoint == this.handJointIndex ? weight : 0f;
  }

  /** As {@link #applyWeapon(float, Model124, FieldPartyRigSkin, MV, Matrix4f, int)} for bodies that report no holder hand (hand-relative keys then never apply). */
  public boolean applyWeapon(final float keyPos, final Model124 model, final FieldPartyRigSkin rig, final MV root, final Matrix4f world) {
    return this.applyWeapon(keyPos, model, rig, root, world, -1);
  }

  /**
   * Applies the authored weapon transform to {@code world}, the production weapon world matrix of this frame (native part carried to the HD fist). Called after the skeleton (joint stage and
   * hand placement) is final. WORLD keys are in Pose Studio scene space (where the body is drawn: forward kinematics plus the clip root offset = native hips displacement), converted with
   * {@link StudioWeaponMath} and the origin from {@link FieldPartyRigSkin#studioSceneOrigin}; the weapon follows the model root (character movement) through {@code root}, exactly like the
   * body. HAND_RELATIVE keys (Phase 8.1F.3A) are resolved against the FINAL transform of the authored hand joint; they apply only while {@code holderHandJoint} (the joint index of the hand the
   * native logic has chosen as holder, or -1) is that hand, otherwise the whole override is skipped for the frame and the production weapon stays (never attached to the wrong hand). At weight
   * 0 (or without weapon keys) {@code world} is left untouched; between 0 and 1 position is lerped and rotation slerped from the production matrix; at 1 the authored transform replaces it
   * (the production uniform scale, if any, is kept). NATIVE keys resolve to the production weapon. Visibility is never touched.
   *
   * @return true if {@code world} was changed
   */
  public boolean applyWeapon(final float keyPos, final Model124 model, final FieldPartyRigSkin rig, final MV root, final Matrix4f world, final int holderHandJoint) {
    if(this.weaponKeys.isEmpty()) {
      return false;
    }
    final float weight = this.blendWeightAt(keyPos);
    if(weight <= 1e-4f) {
      return false;
    }
    this.selectWeaponKeys(keyPos);
    final Keyframe k0 = this.sel0, k1 = this.sel1;
    final float t = this.selT;
    final boolean affectPos = k0.affectsPos() || k1.affectsPos();
    final boolean affectRot = k0.affectsRot() || k1.affectsRot();
    if(!affectPos && !affectRot) {
      return false;
    }
    final boolean handKey = (k0.weaponHandRelative && !k0.weaponNative) || (k1.weaponHandRelative && !k1.weaponNative);
    if(handKey && holderHandJoint != this.handJointIndex) {
      weaponHolderMismatchFrames++;
      return false;
    }
    // production (native) components of this frame
    this.wNativePos.set(world.m30(), world.m31(), world.m32());
    world.get3x3(this.wNativeRot);
    final float scale = this.wNativeRot.getColumn(0, this.wTmpPos).length();
    if(scale > 1e-6f && Math.abs(scale - 1f) > 1e-6f) {
      this.wNativeRot.scale(1f / scale);
    }
    final Vector3f origin = rig.studioSceneOrigin();
    this.resolveWeapon(k0, rig, root, origin, rig.scale(), this.wPosA, this.wRotA);
    if(t <= 1e-4f) {
      this.wPosB.set(this.wPosA);
      this.wRotB.set(this.wRotA);
    } else {
      this.resolveWeapon(k1, rig, root, origin, rig.scale(), this.wPosB, this.wRotB);
      this.wPosA.lerp(this.wPosB, t);
      this.wPosB.set(this.wPosA);
      this.wQ0.setFromNormalized(this.wRotA);
      this.wQ1.setFromNormalized(this.wRotB);
      this.wRotB.set(this.wQ0.slerp(this.wQ1, t));
    }
    // wPosB / wRotB now hold the authored target (position / rotation); blend from production
    if(affectPos) {
      if(weight >= 1f - 1e-4f) {
        this.wTmpPos.set(this.wPosB);
      } else {
        this.wTmpPos.set(this.wNativePos).lerp(this.wPosB, weight);
      }
      world.setTranslation(this.wTmpPos);
    }
    if(affectRot) {
      if(weight >= 1f - 1e-4f) {
        this.wTmpRot.set(this.wRotB);
      } else {
        this.wQ0.setFromNormalized(this.wNativeRot);
        this.wQ1.setFromNormalized(this.wRotB);
        this.wTmpRot.set(this.wQ0.slerp(this.wQ1, weight));
      }
      if(scale > 1e-6f && Math.abs(scale - 1f) > 1e-6f) {
        this.wTmpRot.scale(scale);
      }
      world.set3x3(this.wTmpRot);
    }
    if(handKey) {
      weaponHandRelativeFrames++;
    }
    return true;
  }

  /** The key's weapon target: NATIVE (or a missing component) resolves to the production weapon of this frame. */
  private void resolveWeapon(final Keyframe k, final FieldPartyRigSkin rig, final MV root, final Vector3f origin, final float scale, final Vector3f outPos, final Matrix3f outRot) {
    if(k.weaponNative) {
      outPos.set(this.wNativePos);
      outRot.set(this.wNativeRot);
      return;
    }
    if(k.weaponHandRelative) {
      // Final transform of the authored hand (after the joint stage): the joint affine maps the hand's source-rest space to the world, so the hand-relative offset (metres, hand frame) is added
      // to the joint pivot before transforming (same math as FieldPartyProp.resolveAnimCorrWeapon); the rotation removes the rig scale from the affine and applies the Euler * flip offset.
      rig.jointWorld(this.handJointIndex, root, this.handMv);
      this.wHandRot.set(this.handMv).scale(1f / scale);
      outRot.set(this.wHandRot).mul(k.handRelRot);
      outPos.set(rig.pivotOf(this.handJointIndex)).add(k.handRelPosM);
      this.handMv.transform(outPos).add(this.handMv.transfer);
      return;
    }
    StudioWeaponMath.studioToWorld(root, origin, scale, k.weaponPosM, k.weaponRotStudio, this.wTmpPos, this.wTmpRot);
    outPos.set(k.hasWeaponPos ? this.wTmpPos : this.wNativePos);
    outRot.set(k.hasWeaponRot ? this.wTmpRot : this.wNativeRot);
  }

  /** Dart V2 rigid sword replay (WORLD, NATIVE, HAND_RELATIVE). */
  public boolean applyWeaponV2(final float keyPos, final Model124 model, final legend.game.submap.dartfield.DartFieldSkin skin, final MV root, final Matrix4f world, final int holderHandRole) {
    if(this.weaponKeys.isEmpty()) {
      return false;
    }
    final float weight = this.blendWeightAt(keyPos);
    if(weight <= 1e-4f) {
      return false;
    }
    this.selectWeaponKeys(keyPos);
    final Keyframe k0 = this.sel0, k1 = this.sel1;
    final float t = this.selT;
    final boolean affectPos = k0.affectsPos() || k1.affectsPos();
    final boolean affectRot = k0.affectsRot() || k1.affectsRot();
    if(!affectPos && !affectRot) {
      return false;
    }
    final boolean handKey = (k0.weaponHandRelative && !k0.weaponNative) || (k1.weaponHandRelative && !k1.weaponNative);
    if(handKey && holderHandRole >= 0 && holderHandRole != this.handJointIndex) {
      weaponHolderMismatchFrames++;
      return false;
    }
    this.wNativePos.set(world.m30(), world.m31(), world.m32());
    world.get3x3(this.wNativeRot);
    final float scale = this.wNativeRot.getColumn(0, this.wTmpPos).length();
    if(scale > 1e-6f && Math.abs(scale - 1f) > 1e-6f) {
      this.wNativeRot.scale(1f / scale);
    }
    final Vector3f origin = new Vector3f();
    this.resolveWeaponV2(k0, skin, root, origin, skin.scale(), this.wPosA, this.wRotA);
    if(t <= 1e-4f) {
      this.wPosB.set(this.wPosA);
      this.wRotB.set(this.wRotA);
    } else {
      this.resolveWeaponV2(k1, skin, root, origin, skin.scale(), this.wPosB, this.wRotB);
      this.wPosA.lerp(this.wPosB, t);
      this.wPosB.set(this.wPosA);
      this.wQ0.setFromNormalized(this.wRotA);
      this.wQ1.setFromNormalized(this.wRotB);
      this.wRotB.set(this.wQ0.slerp(this.wQ1, t));
    }
    if(affectPos) {
      if(weight >= 1f - 1e-4f) {
        this.wTmpPos.set(this.wPosB);
      } else {
        this.wTmpPos.set(this.wNativePos).lerp(this.wPosB, weight);
      }
      world.setTranslation(this.wTmpPos);
    }
    if(affectRot) {
      if(weight >= 1f - 1e-4f) {
        this.wTmpRot.set(this.wRotB);
      } else {
        this.wQ0.setFromNormalized(this.wNativeRot);
        this.wQ1.setFromNormalized(this.wRotB);
        this.wTmpRot.set(this.wQ0.slerp(this.wQ1, weight));
      }
      if(scale > 1e-6f && Math.abs(scale - 1f) > 1e-6f) {
        this.wTmpRot.scale(scale);
      }
      world.set3x3(this.wTmpRot);
    }
    if(handKey) {
      weaponHandRelativeFrames++;
    }
    return true;
  }

  private void resolveWeaponV2(final Keyframe k, final legend.game.submap.dartfield.DartFieldSkin skin, final MV root, final Vector3f origin, final float scale, final Vector3f outPos, final Matrix3f outRot) {
    if(k.weaponNative) {
      outPos.set(this.wNativePos);
      outRot.set(this.wNativeRot);
      return;
    }
    if(k.weaponHandRelative) {
      skin.roleWorld(this.handJointIndex, root, this.handMv);
      this.wHandRot.set(this.handMv).scale(1f / scale);
      outRot.set(this.wHandRot).mul(k.handRelRot);
      outPos.set(skin.pivotOf(this.handJointIndex)).add(k.handRelPosM);
      this.handMv.transform(outPos).add(this.handMv.transfer);
      return;
    }
    StudioWeaponMath.studioToWorld(root, origin, scale, k.weaponPosM, k.weaponRotStudio, this.wTmpPos, this.wTmpRot);
    outPos.set(k.hasWeaponPos ? this.wTmpPos : this.wNativePos);
    outRot.set(k.hasWeaponRot ? this.wTmpRot : this.wNativeRot);
  }

  /** What a body installed: its corrections, the joint final stage and the weapon override (null set = nothing installed). */
  public static final class Replay {
    private final List<BattleAnimationCorrection> list;
    /** The production final stage installed with {@link #list} (null when nothing production is installed). */
    private final FieldPartyRigSkin.Corrector base;
    /**
     * Phase 11B live preview overlay: a validated temporary correction that, while the playing clip is the one it was authored on, replaces the production correction for that clip. Touched by the render
     * thread only (the bridge latches a new value at the start of a draw, never mid-draw); null on every body unless the development bridge is on.
     */
    private BattleAnimationCorrection overlay;
    private boolean rootTouched;

    Replay(final List<BattleAnimationCorrection> list, final FieldPartyRigSkin.Corrector base) {
      this.list = List.copyOf(list);
      this.base = base;
    }

    /** A replay with no production correction (the live preview needs one on every body while the bridge is on). */
    public static Replay empty() {
      return new Replay(List.of(), null);
    }

    /** Number of production corrections (the temporary preview is never counted). */
    public int count() {
      return this.list.size();
    }

    /**
     * Phase 11B: installs the preview-aware final stage on {@code skin}: the overlay (when set and the playing clip matches it) replaces the production correction of that clip, everything else is exactly the
     * production stage. Call once, only when the development bridge is on.
     */
    public Replay enableLive(final FieldPartyRigSkin skin) {
      skin.setFinalCorrector((rig, mappings, model) -> {
        if(this.rootTouched) {
          rig.clearVisualRootShift();   // a preview that moved the root must leave no stale shift when it ends or the clip changes
        }
        final BattleAnimationCorrection o = this.overlay;
        if(o != null && o.matchesClip(model)) {
          applyOne(o, rig, mappings, model);
          return;
        }
        if(this.base != null) {
          this.base.correct(rig, mappings, model);
        }
      });
      return this;
    }

    /** Dart V2 live preview hook on {@code DartFieldSkin}: overlay replaces any production correction for its clip; restores cleanly when cleared. */
    public Replay enableLiveV2(final legend.game.submap.dartfield.DartFieldSkin skin) {
      skin.setPoseOverride((model, s, linears, translations) -> {
        final BattleAnimationCorrection c = this.active(model);
        if(c != null) {
          applyOneV2(c, s, linears, translations, model);
        }
      });
      return this;
    }

    /** Dart V2 rigid sword replay. */
    public boolean applyWeaponV2(final Model124 model, final legend.game.submap.dartfield.DartFieldSkin skin, final MV root, final Matrix4f world, final int holderHandRole) {
      final BattleAnimationCorrection c = this.active(model);
      if(c == null || !c.hasWeapon) {
        return false;
      }
      if(c.applyWeaponV2(keyPos(model), model, skin, root, world, holderHandRole)) {
        weaponAppliedFrames++;
        c.reportUserApplication();
        return true;
      }
      weaponMatchedInactiveFrames++;
      return false;
    }

    /** Render thread only: sets or clears (null) the live overlay. */
    public void setOverlay(final BattleAnimationCorrection c) {
      this.overlay = c;
      this.rootTouched |= c != null && c.hasRoot;
    }

    /** True when the overlay is set and corrects the clip playing on {@code model}. */
    public boolean overlayMatches(final Model124 model) {
      final BattleAnimationCorrection o = this.overlay;
      return o != null && o.matchesClip(model);
    }

    /** Identity of the persistent correction currently loaded in the engine and matching {@code model} (never counts transient live overlays). */
    public record ActivePersistent(String name, String sha256) { }

    public ActivePersistent activePersistent(final Model124 model) {
      if(model == null || this.list == null || this.list.isEmpty()) {
        return null;
      }
      for(final BattleAnimationCorrection c : this.list) {
        if(c.matchesClip(model)) {
          return new ActivePersistent(c.originName, c.contentSha256);
        }
      }
      return null;
    }

    /** The correction (overlay first, then production) that corrects the clip on {@code model}, or null. */
    private BattleAnimationCorrection active(final Model124 model) {
      final BattleAnimationCorrection o = this.overlay;
      if(o != null && o.matchesClip(model)) {
        return o;
      }
      for(final BattleAnimationCorrection c : this.list) {
        if(c.matchesClip(model)) {
          return c;
        }
      }
      return null;
    }

    /** Applies the matched correction's weapon transform to {@code world}; false when nothing matched, nothing is authored, or the weight is zero. Never changes visibility. */
    public boolean applyWeapon(final Model124 model, final FieldPartyRigSkin rig, final MV root, final Matrix4f world) {
      return this.applyWeapon(model, rig, root, world, -1);
    }

    /** Hand-relative reach attenuation of the matched correction (see {@link BattleAnimationCorrection#handRelativeWeight}); 0 when nothing matched or nothing hand-relative is active. */
    public float handRelativeWeight(final Model124 model, final int holderHandJoint) {
      final BattleAnimationCorrection c = this.active(model);
      return c != null && c.hasWeapon ? c.handRelativeWeight(keyPos(model), holderHandJoint) : 0f;
    }

    /** As above; {@code holderHandJoint} is the joint index of the hand the native logic currently uses as holder (or -1): HAND_RELATIVE keys apply only for their authored hand. */
    public boolean applyWeapon(final Model124 model, final FieldPartyRigSkin rig, final MV root, final Matrix4f world, final int holderHandJoint) {
      final BattleAnimationCorrection c = this.active(model);
      if(c == null || !c.hasWeapon) {
        return false;
      }
      if(c.applyWeapon(keyPos(model), model, rig, root, world, holderHandJoint)) {
        weaponAppliedFrames++;
        c.reportUserApplication();
        return true;
      }
      weaponMatchedInactiveFrames++;
      return false;
    }
  }

  // ---- configuration (default off) -----------------------------------------------------------------------------------------------------------------

  /** System property naming a correction file or folder for a battle character, for example {@code haschel.battle.animCorrection}. */
  public static String propertyName(final String label) {
    return label.toLowerCase() + ".battle.animCorrection";
  }

  private static final org.apache.logging.log4j.Logger LOGGER = org.apache.logging.log4j.LogManager.getLogger(BattleAnimationCorrection.class);

  /**
   * Generic opt-in install for every V3 battle HD body (Phase 8.1E): reads {@code -D<label>.battle.animCorrection}, validates every file against this body's character, rig, native model and clip
   * fingerprints, and on success installs {@link #finalStage} as the rig's final corrector. Property absent: nothing happens. Any problem logs a WARN and leaves production behaviour untouched.
   *
   * @return number of corrections installed
   */
  public static int install(final FieldPartyRigSkin skin, final String label, final String sourceSha, final String nativeModelSha) {
    final Replay replay = installReplay(skin, label, sourceSha, nativeModelSha, null);
    return replay == null ? 0 : replay.count();
  }

  /**
   * As {@link #install}; {@code weapon} (nullable) names the one weapon this body may replay. Returns the installed {@link Replay} (use it for the weapon override) or null when nothing is
   * configured or anything was rejected.
   */
  public static Replay installReplay(final FieldPartyRigSkin skin, final String label, final String sourceSha, final String nativeModelSha, final WeaponIdentity weapon) {
    return installReplay(skin, label, sourceSha, nativeModelSha, weapon, false);
  }

  /** As above; {@code rootAllowed} (Phase 8.1F.4) lets the body replay a visual root offset (RigBattleHdModel only; bows and everything else reject root keys). */
  public static Replay installReplay(final FieldPartyRigSkin skin, final String label, final String sourceSha, final String nativeModelSha, final WeaponIdentity weapon, final boolean rootAllowed) {
    return installReplay(skin, label, sourceSha, nativeModelSha, weapon, rootAllowed, List.of());
  }

  public static Replay installReplay(final FieldPartyRigSkin skin, final String label, final String sourceSha, final String nativeModelSha, final WeaponIdentity weapon,
                                    final boolean rootAllowed, final List<UserAnimationCorrections.Candidate> packaged) {
    try {
      final List<BattleAnimationCorrection> list = loadForBody(RigSchema.forV3(skin), label, sourceSha, nativeModelSha, weapon, rootAllowed, packaged);
      if(list.isEmpty()) {
        return null;
      }
      final FieldPartyRigSkin.Corrector stage = finalStage(list);
      skin.setFinalCorrector(stage);
      LOGGER.info("Battle HD {}: {} Pose Studio animation correction(s) loaded", label, list.size());
      return new Replay(list, stage);
    } catch(final Throwable e) {
      LOGGER.warn("Battle HD {}: Pose Studio animation correction rejected; production corrections kept", label, e);
      return null;
    }
  }

  /**
   * Loads every correction named by {@code -D<label>.battle.animCorrection=<file-or-folder>}. Property absent or blank returns an empty list without touching the file system.
   * Any invalid file throws, so the caller can reject the whole set and keep production behaviour.
   */
  public static List<BattleAnimationCorrection> loadConfigured(final String property, final FieldPartyRigSkin rig, final String character, final String sourceSha, final String nativeModelSha) throws IOException {
    return loadConfigured(property, rig, character, sourceSha, nativeModelSha, null);
  }

  public static List<BattleAnimationCorrection> loadConfigured(final String property, final FieldPartyRigSkin rig, final String character, final String sourceSha, final String nativeModelSha, final WeaponIdentity weapon) throws IOException {
    return loadConfigured(property, rig, character, sourceSha, nativeModelSha, weapon, false);
  }

  /** Opt-in persistent correction install for Dart V2 ({@code -Ddart.battle.animCorrection=<file-or-folder>}). */
  public static Replay installV2Replay(final legend.game.submap.dartfield.DartFieldSkin skin, final String label, final String sourceSha, final String nativeModelSha, final WeaponIdentity weapon, final boolean rootAllowed) {
    try {
      final List<BattleAnimationCorrection> list = loadForBody(RigSchema.forV2(skin), label, sourceSha, nativeModelSha, weapon, rootAllowed, List.of());
      if(list.isEmpty()) {
        return null;
      }
      final Replay replay = new Replay(list, null).enableLiveV2(skin);
      LOGGER.info("Battle HD {} (V2): {} Pose Studio animation correction(s) loaded", label, list.size());
      return replay;
    } catch(final Throwable e) {
      LOGGER.warn("Battle HD {} (V2): Pose Studio animation correction rejected; production behaviour kept", label, e);
      return null;
    }
  }

  private static List<BattleAnimationCorrection> loadForBody(final RigSchema rig, final String label, final String sourceSha, final String nativeModelSha, final WeaponIdentity weapon,
                                                            final boolean rootAllowed, final List<UserAnimationCorrections.Candidate> packaged) throws IOException {
    final String character = label.toLowerCase(Locale.ROOT);
    final UserAnimationCorrections user = ReleaseRuntime.userCorrections();
    if(user == null && packaged.isEmpty()) {
      return loadConfigured(propertyName(label), rig, character, sourceSha, nativeModelSha, weapon, rootAllowed);
    }

    final var byFingerprint = compatibleCandidates(user == null ? List.of() : user.forCharacter(character), rig, character, sourceSha, nativeModelSha, weapon, rootAllowed);
    final var packageMatches = compatibleCandidates(packaged, rig, character, sourceSha, nativeModelSha, weapon, rootAllowed);
    packageMatches.forEach((fingerprint, matching) -> {
      final var shadowed = byFingerprint.put(fingerprint, matching);
      if(shadowed != null) {
        shadowed.forEach(c -> c.userCandidate.reportRejected("The selected character package supplies this animation correction."));
      }
    });

    final List<BattleAnimationCorrection> accepted = new ArrayList<>();
    for(final List<BattleAnimationCorrection> matching : byFingerprint.values()) {
      if(matching.size() == 1) {
        final BattleAnimationCorrection correction = matching.getFirst();
        correction.userCandidate.reportValidated();
        accepted.add(correction);
      } else {
        for(final BattleAnimationCorrection correction : matching) {
          correction.userCandidate.reportRejected("Multiple corrections in this source target the same native animation. Keep one correction for this scope and restart. The original animation is kept for this scope.");
        }
      }
    }
    return List.copyOf(accepted);
  }

  private static Map<String, List<BattleAnimationCorrection>> compatibleCandidates(final List<UserAnimationCorrections.Candidate> candidates,
      final RigSchema rig, final String character, final String sourceSha, final String nativeModelSha, final WeaponIdentity weapon, final boolean rootAllowed) {
    final var byFingerprint = new LinkedHashMap<String, List<BattleAnimationCorrection>>();
    for(final UserAnimationCorrections.Candidate candidate : candidates) {
      try {
        final BattleAnimationCorrection correction = loadText(candidate.text(), candidate.name(), rig, character, sourceSha, nativeModelSha, weapon, rootAllowed);
        correction.originName = candidate.name();
        correction.contentSha256 = candidate.sha256();
        correction.userCandidate = candidate;
        byFingerprint.computeIfAbsent(correction.keyframeFingerprint, ignored -> new ArrayList<>()).add(correction);
      } catch(final IOException failure) {
        // Parser errors can quote arbitrary JSON fields. Report a fixed reason for user files.
        candidate.reportRejected(userRejectionReason(failure.getMessage()));
      }
    }

    return byFingerprint;
  }

  private static String userRejectionReason(final String message) {
    if(message.startsWith("Correction source_sha256 mismatch") || message.startsWith("Correction native_model_sha256 mismatch")) {
      return "Export again for this release's HD body and original game model.";
    }
    if(message.contains("calibration fingerprint")) {
      return "Export again using this release's calibrated HD body.";
    }
    if(message.startsWith("Correction weapon_") || message.startsWith("Weapon correction replay")) {
      return "Use the compatible weapon and supported correction scope for this character.";
    }
    if(message.contains("keyframe_fingerprint") || message.contains("clip_sha256") || message.contains("keyframe_count/total_frames")) {
      return "Export again from the compatible original animation.";
    }
    return "Check the correction schema and supported scope, or export the correction again from HD Pose Studio.";
  }

  private void reportUserApplication() {
    if(this.userCandidate != null) {
      this.userCandidate.reportApplied();
    }
  }

  public static List<BattleAnimationCorrection> loadConfigured(final String property, final FieldPartyRigSkin rig, final String character, final String sourceSha, final String nativeModelSha, final WeaponIdentity weapon, final boolean rootAllowed) throws IOException {
    return loadConfigured(property, RigSchema.forV3(rig), character, sourceSha, nativeModelSha, weapon, rootAllowed);
  }

  public static List<BattleAnimationCorrection> loadConfigured(final String property, final RigSchema rig, final String character, final String sourceSha, final String nativeModelSha, final WeaponIdentity weapon, final boolean rootAllowed) throws IOException {
    final String value = System.getProperty(property);
    if(value == null || value.isBlank()) {
      return List.of();
    }
    final Path path = Path.of(value);
    final List<Path> files = new ArrayList<>();
    if(Files.isDirectory(path)) {
      try(var s = Files.list(path)) {
        s.filter(f -> f.getFileName().toString().endsWith(".animcorr.json")).sorted().forEach(files::add);
      }
    } else {
      files.add(path);
    }
    if(files.isEmpty()) {
      throw new IOException("No *.animcorr.json in " + path);
    }
    final List<BattleAnimationCorrection> out = new ArrayList<>();
    for(final Path f : files) {
      final BattleAnimationCorrection c = load(f, rig, character, sourceSha, nativeModelSha, weapon, rootAllowed);
      for(final BattleAnimationCorrection other : out) {
        if(other.keyframeFingerprint.equals(c.keyframeFingerprint)) {
          throw new IOException("Two corrections target the same clip: " + f);
        }
      }
      out.add(c);
    }
    return List.copyOf(out);
  }

  // ---- helpers --------------------------------------------------------------------------------------------------------------------------------------

  private static void validateCalibration(final JsonObject correction, final RigSchema rig, final String character) throws IOException {
    final JsonElement value = correction.get(BattleCalibrationFingerprint.KEY);
    if(value == null) {
      if(!BattleCalibrationFingerprint.allowsLegacy(character, rig.calibrationFingerprint(), rig.importedCalibration())) {
        throw new IOException("Correction is missing a calibration fingerprint. Re-author it on this calibrated body.");
      }
      return;
    }
    if(!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString() || !BattleCalibrationFingerprint.valid(value.getAsString())) {
      throw new IOException("Correction calibration fingerprint is malformed");
    }
    if(!value.getAsString().equals(rig.calibrationFingerprint())) {
      throw new IOException("Correction was authored for a different calibrated body (calibration fingerprint mismatch)");
    }
  }

  private static void keys(final JsonObject o, final Set<String> allowed, final String context) throws IOException {
    for(final String key : o.keySet()) {
      if(!allowed.contains(key)) {
        throw new IOException("Unsupported " + context + " key: " + key);
      }
    }
  }

  private static void require(final JsonObject o, final String key) throws IOException {
    if(!o.has(key) || !o.get(key).isJsonPrimitive() || o.get(key).getAsString().isEmpty()) {
      throw new IOException("Missing required field: " + key);
    }
  }

  private static boolean bool(final JsonObject o, final String key, final boolean def) {
    return o.has(key) ? o.get(key).getAsBoolean() : def;
  }

  private static float num(final JsonObject o, final String key, final float def) throws IOException {
    if(!o.has(key)) {
      return def;
    }
    final float v = o.get(key).getAsFloat();
    if(!Float.isFinite(v)) {
      throw new IOException("Non-finite " + key);
    }
    return v;
  }
}
