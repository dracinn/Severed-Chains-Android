package legend.game.posestudio;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import legend.game.combat.hd.BattleCalibrationFingerprint;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * An ordered sequence of {@link StudioPose} keyframes ({@code hd-pose-studio-clip} v1) with quaternion slerp
 * interpolation for joint and weapon rotations and linear interpolation for pelvis/weapon translations.
 */
public final class StudioClip {
  public static final int VERSION = 1;
  public static final String FORMAT = "hd-pose-studio-clip";

  public static final class Keyframe {
    public final int index;
    public final float timeSec;
    public final StudioPose pose;
    public boolean modified;

    public Keyframe(final int index, final float timeSec, final StudioPose pose, final boolean modified) {
      this.index = index;
      this.timeSec = timeSec;
      this.pose = pose;
      this.modified = modified;
    }
  }

  public final String character;
  public final String sourceSha;
  public final String clipSha;
  public final String nativeModelSha;
  public final String nativeAnimFile;
  public final String nativeModelFile;
  public final int cut;
  public final int scene;
  public final int slot;
  public final int totalFrames;
  public final float fps;
  public final String domain;
  public final String battleClipType;
  public final String additionId;
  public final String drgnDir;
  /** SHA-256 of the decoded native keyframes (battle clips; see BattleAnimationCorrection.fingerprint in the engine); empty for field clips and clips exported before Phase 8.1B. */
  public final String keyframeFingerprint;
  /** The calibration recorded by the opened clip. Empty means its calibration is unknown. */
  private String rigFingerprint = "";

  void copyReplayMetadata(StudioClip source) {
    rigFingerprint=source.rigFingerprint;
    calibrationFingerprint=source.calibrationFingerprint;
    fieldActorSlot=source.fieldActorSlot;
    baseline=source.baseline;
    production=source.production==null?null:source.production.deepCopy();
    // Verified offsets have no mutator after parsing.
    skinJointOffsets=source.skinJointOffsets;
  }
  /** Null when the authoring calibration was never recorded. */
  private String calibrationFingerprint;
  private int fieldActorSlot = -1;
  public final List<Keyframe> keyframes;

  // Reusable scratch objects for allocation-free 60fps playback sampling
  private final Quaternionf q0 = new Quaternionf();
  private final Quaternionf q1 = new Quaternionf();
  private final Matrix3f tmpMat = new Matrix3f();

  public StudioClip(
    final String character,
    final String sourceSha,
    final String clipSha,
    final String nativeAnimFile,
    final String nativeModelFile,
    final int totalFrames,
    final float fps,
    final List<Keyframe> keyframes
  ) {
    this(character, sourceSha, clipSha, "", nativeAnimFile, nativeModelFile, -1, -1, -1, totalFrames, fps, "field", "", "", "", keyframes);
  }

  public StudioClip(
    final String character,
    final String sourceSha,
    final String clipSha,
    final String nativeModelSha,
    final String nativeAnimFile,
    final String nativeModelFile,
    final int cut,
    final int scene,
    final int slot,
    final int totalFrames,
    final float fps,
    final List<Keyframe> keyframes
  ) {
    this(character, sourceSha, clipSha, nativeModelSha, nativeAnimFile, nativeModelFile, cut, scene, slot, totalFrames, fps, "field", "", "", "", keyframes);
  }

  public StudioClip(
    final String character,
    final String sourceSha,
    final String clipSha,
    final String nativeModelSha,
    final String nativeAnimFile,
    final String nativeModelFile,
    final int cut,
    final int scene,
    final int slot,
    final int totalFrames,
    final float fps,
    final String domain,
    final String battleClipType,
    final String additionId,
    final String drgnDir,
    final List<Keyframe> keyframes
  ) {
    this(character, sourceSha, clipSha, nativeModelSha, nativeAnimFile, nativeModelFile, cut, scene, slot, totalFrames, fps, domain, battleClipType, additionId, drgnDir, "", keyframes);
  }

  public StudioClip(
    final String character,
    final String sourceSha,
    final String clipSha,
    final String nativeModelSha,
    final String nativeAnimFile,
    final String nativeModelFile,
    final int cut,
    final int scene,
    final int slot,
    final int totalFrames,
    final float fps,
    final String domain,
    final String battleClipType,
    final String additionId,
    final String drgnDir,
    final String keyframeFingerprint,
    final List<Keyframe> keyframes
  ) {
    if(keyframes.isEmpty()) {
      throw new IllegalArgumentException("Animation clip must contain at least one keyframe");
    }
    this.character = character;
    this.sourceSha = sourceSha;
    this.clipSha = clipSha;
    this.nativeModelSha = nativeModelSha;
    this.nativeAnimFile = nativeAnimFile;
    this.nativeModelFile = nativeModelFile;
    this.cut = cut;
    this.scene = scene;
    this.slot = slot;
    this.totalFrames = totalFrames;
    this.fps = fps > 0 ? fps : 15.0f;
    this.domain = domain == null || domain.isBlank() ? "field" : domain;
    this.battleClipType = battleClipType == null ? "" : battleClipType;
    this.additionId = additionId == null ? "" : additionId;
    this.drgnDir = drgnDir == null ? "" : drgnDir;
    this.keyframeFingerprint = keyframeFingerprint == null ? "" : keyframeFingerprint;
    this.keyframes = keyframes;
  }

  /** "native" (default) or "production" (Phase 8.1F.3C.2: poses captured from the engine's production state, see {@link ProductionBaseline}). Identity fields stay the native clip's either way. */
  public String baseline = "native";
  /** The {@code production} provenance block of a production baseline clip (null for native clips); kept verbatim through project save/load. */
  public com.google.gson.JsonObject production;
  private Vector3f[][] skinJointOffsets;

  void hashOffsets(AnalysisFingerprint h) {
    h.put(skinJointOffsets==null?-1:skinJointOffsets.length);
    if(skinJointOffsets!=null) for(var offsets:skinJointOffsets) {
      if(offsets==null) { h.put(-1); continue; }
      h.put(offsets.length);
      for(var p:offsets) {
        if(p==null) h.put(-1);
        else h.floats(new float[]{p.x,p.y,p.z});
      }
    }
  }

  public boolean isProduction() {
    return "production".equals(this.baseline);
  }

  boolean usesDualQuaternionSkinning() {
    return this.skinJointOffsets != null;
  }

  Vector3f[] skinJointPositions(final StudioRig rig, final Matrix3f[] rotations, final float keyPosition) {
    if(this.skinJointOffsets == null) {
      return rig.positions(rotations);
    }
    final float position = Math.max(0f, Math.min(keyPosition, this.skinJointOffsets.length - 1));
    final int first = (int)position;
    final int next = Math.min(first + 1, this.skinJointOffsets.length - 1);
    return rig.positions(rotations, this.skinJointOffsets[first], this.skinJointOffsets[next], position - first);
  }

  public boolean isBattle() {
    return "battle".equalsIgnoreCase(this.domain);
  }

  String calibrationFingerprint() {
    return this.calibrationFingerprint;
  }

  String importedRigFingerprint() {
    return this.rigFingerprint;
  }

  int fieldActorSlot() {
    return this.fieldActorSlot;
  }

  public int keyframeCount() {
    return this.keyframes.size();
  }

  public float durationSec() {
    return this.keyframes.size() <= 1 ? 0f : (this.keyframes.size() - 1) / this.fps;
  }

  /** Samples the clip at fractional keyframe position {@code keyPos} (0 .. keyframeCount - 1) into {@code out}. */
  public void sample(final float keyPos, final StudioPose out) {
    final int last = this.keyframes.size() - 1;
    final float clamped = Math.max(0f, Math.min(last, keyPos));
    final int i0 = (int)Math.floor(clamped);
    final int i1 = Math.min(i0 + 1, last);
    final float t = clamped - i0;
    final StudioPose p0 = this.keyframes.get(i0).pose;
    if(t <= 1e-4f || i0 == i1) {
      out.set(p0);
      return;
    }
    final StudioPose p1 = this.keyframes.get(i1).pose;
    if(t >= 1f - 1e-4f) {
      out.set(p1);
      return;
    }

    for(int j = 0; j < out.euler.length; j++) {
      slerpEuler(p0.euler[j], p1.euler[j], t, out.euler[j]);
    }
    for(int k = 0; k < 3; k++) {
      out.rootOffset[k] = p0.rootOffset[k] + (p1.rootOffset[k] - p0.rootOffset[k]) * t;
      out.weaponPos[k] = p0.weaponPos[k] + (p1.weaponPos[k] - p0.weaponPos[k]) * t;
    }
    slerpEuler(p0.weaponEuler, p1.weaponEuler, t, out.weaponEuler);
    out.ground = t < 0.5f ? p0.ground : p1.ground;
    out.weaponVisible = t < 0.5f ? p0.weaponVisible : p1.weaponVisible;
  }

  private void slerpEuler(final float[] a, final float[] b, final float t, final float[] out) {
    if(a[0] == b[0] && a[1] == b[1] && a[2] == b[2]) {
      out[0] = a[0];
      out[1] = a[1];
      out[2] = a[2];
      return;
    }
    this.q0.setFromNormalized(StudioRig.eulerMatrix(a[0], a[1], a[2]));
    this.q1.setFromNormalized(StudioRig.eulerMatrix(b[0], b[1], b[2]));
    this.q0.slerp(this.q1, t);
    this.tmpMat.set(this.q0);
    final float[] res = StudioRig.eulerAngles(this.tmpMat);
    out[0] = res[0];
    out[1] = res[1];
    out[2] = res[2];
  }

  public static StudioClip parse(final StudioRig rig, final String text) {
    final JsonObject o = JsonParser.parseString(text).getAsJsonObject();
    if(o.get("version").getAsInt() != VERSION || !FORMAT.equals(o.get("format").getAsString())) {
      throw new IllegalArgumentException("Not a LOD Character Studio animation clip");
    }
    final String sha = o.get("source_sha256").getAsString();
    if(!rig.sourceSha.equals(sha)) {
      throw new IllegalArgumentException("The animation clip was made for a different model (source hash differs)");
    }
    final String character = o.has("character") ? o.get("character").getAsString() : "";
    if(rig.imported && !character.isEmpty() && !character.equals(rig.importedId)) {
      // An imported character only plays clips made for it, even when the file it was imported from is the one a production character was built from.
      throw new IllegalArgumentException("The animation clip was made for another character (" + character + "), not for the imported character " + rig.importedId + ". Production clips and corrections never apply to an imported character.");
    }
    final String clipRigFingerprint = o.has("rig_fingerprint") ? o.get("rig_fingerprint").getAsString() : "";
    if(rig.imported && !clipRigFingerprint.isEmpty() && !clipRigFingerprint.equals(rig.rigFingerprint)) {
      // Same source GLB and same id, but the calibration or the skin weights changed since: the clip (or the correction made on it) belongs to the old calibration.
      throw new IllegalArgumentException("The animation clip was made for another calibration of " + rig.importedId
        + ". Its saved rig fingerprint differs. Reopen the matching profile or play the original animation using this calibration.");
    }
    final String clipSha = o.has("clip_sha256") ? o.get("clip_sha256").getAsString() : "";
    final String nativeModelSha = o.has("native_model_sha256") ? o.get("native_model_sha256").getAsString() : "";
    final String animFile = o.has("native_anim_file") ? o.get("native_anim_file").getAsString() : "";
    final String modelFile = o.has("native_model_file") ? o.get("native_model_file").getAsString() : "";
    final int cut = o.has("cut") ? o.get("cut").getAsInt() : -1;
    final int scene = o.has("scene") ? o.get("scene").getAsInt() : -1;
    final int slot = o.has("battle_slot") ? o.get("battle_slot").getAsInt() : (o.has("slot") ? o.get("slot").getAsInt() : -1);
    final String domain = o.has("domain") ? o.get("domain").getAsString() : "field";
    final String battleClipType = o.has("battle_clip_type") ? o.get("battle_clip_type").getAsString() : "";
    final String additionId = o.has("addition_id") ? o.get("addition_id").getAsString() : "";
    final String drgnDir = o.has("drgn_dir") ? o.get("drgn_dir").getAsString() : "";
    final String keyframeFingerprint = o.has("keyframe_fingerprint") ? o.get("keyframe_fingerprint").getAsString() : "";
    final float fps = o.has("fps") ? o.get("fps").getAsFloat() : 15.0f;
    final JsonArray arr = o.getAsJsonArray("keyframes");
    final int totalFrames = o.has("total_frames") ? o.get("total_frames").getAsInt() : arr.size() * 2;
    final List<Keyframe> list = new ArrayList<>(arr.size());
    for(int i = 0; i < arr.size(); i++) {
      final JsonObject kf = arr.get(i).getAsJsonObject();
      final int idx = kf.has("index") ? kf.get("index").getAsInt() : i;
      final float timeSec = kf.has("time_s") ? kf.get("time_s").getAsFloat() : idx / fps;
      final boolean mod = kf.has("modified") && kf.get("modified").getAsBoolean();
      final JsonElement poseEl = kf.get("pose");
      final StudioPose pose = StudioPose.parsePoseFields(rig, poseEl.getAsJsonObject());
      list.add(new Keyframe(idx, timeSec, pose, mod));
    }
    final StudioClip parsed = new StudioClip(character, sha, clipSha, nativeModelSha, animFile, modelFile, cut, scene, slot, totalFrames, fps, domain, battleClipType, additionId, drgnDir, keyframeFingerprint, list);
    parsed.rigFingerprint = clipRigFingerprint;
    final JsonElement actor = o.get("actor_slot");
    if(!parsed.isBattle() && actor != null) {
      if(!actor.isJsonPrimitive() || !actor.getAsJsonPrimitive().isNumber()
        || !actor.getAsString().matches("[0-9]{1,3}") || actor.getAsInt() > 255) {
        throw new IllegalArgumentException("Invalid field animation actor slot");
      }
      parsed.fieldActorSlot = actor.getAsInt();
    }
    final JsonElement calibration = o.get(BattleCalibrationFingerprint.KEY);
    if(calibration != null) {
      parsed.calibrationFingerprint = calibration.isJsonPrimitive() && calibration.getAsJsonPrimitive().isString() ? calibration.getAsString() : "";
      if(rig.imported && !rig.calibrationFingerprint.isBlank() && !rig.calibrationFingerprint.equals(parsed.calibrationFingerprint)) {
        throw new IllegalArgumentException("The animation clip records a different or invalid battle calibration fingerprint. Reopen the matching profile or export the clip from this calibration.");
      }
    }
    // Phase 8.1F.3C.2: baseline kind and the production capture provenance travel with the clip (the native identity fields above stay the NATIVE clip's)
    if(o.has("baseline") && o.get("baseline").isJsonPrimitive()) {
      parsed.baseline = o.get("baseline").getAsString();
    }
    if(o.has("production") && o.get("production").isJsonObject()) {
      parsed.production = o.getAsJsonObject("production").deepCopy();
      parsed.skinJointOffsets = ProductionBaseline.verifiedSkinJointOffsets(parsed, rig);
    }
    return parsed;
  }

  public JsonObject toJson(final StudioRig rig) {
    final JsonObject o = new JsonObject();
    o.addProperty("version", VERSION);
    o.addProperty("format", FORMAT);
    o.addProperty("domain", this.domain);
    if(!this.character.isEmpty()) {
      o.addProperty("character", this.character);
    }
    o.addProperty("source_sha256", this.sourceSha);
    if(!this.rigFingerprint.isEmpty()) {
      o.addProperty("rig_fingerprint", this.rigFingerprint);
    }
    if(this.calibrationFingerprint != null) {
      o.addProperty(BattleCalibrationFingerprint.KEY, this.calibrationFingerprint);
    }
    if(!this.clipSha.isEmpty()) {
      o.addProperty("clip_sha256", this.clipSha);
    }
    if(!this.nativeModelSha.isEmpty()) {
      o.addProperty("native_model_sha256", this.nativeModelSha);
    }
    if(!this.nativeAnimFile.isEmpty()) {
      o.addProperty("native_anim_file", this.nativeAnimFile);
    }
    if(!this.nativeModelFile.isEmpty()) {
      o.addProperty("native_model_file", this.nativeModelFile);
    }
    if(!this.battleClipType.isEmpty()) {
      o.addProperty("battle_clip_type", this.battleClipType);
    }
    if(!this.additionId.isEmpty()) {
      o.addProperty("addition_id", this.additionId);
    }
    if(!this.drgnDir.isEmpty()) {
      o.addProperty("drgn_dir", this.drgnDir);
    }
    if(!this.keyframeFingerprint.isEmpty()) {
      o.addProperty("keyframe_fingerprint", this.keyframeFingerprint);
    }
    if(this.cut >= 0) {
      o.addProperty("cut", this.cut);
    }
    if(this.scene >= 0) {
      o.addProperty("scene", this.scene);
    }
    if(this.slot >= 0) {
      o.addProperty(this.isBattle() ? "battle_slot" : "slot", this.slot);
    }
    if(this.fieldActorSlot >= 0) {
      o.addProperty("actor_slot", this.fieldActorSlot);
    }
    if(!"native".equals(this.baseline)) {
      o.addProperty("baseline", this.baseline);
    }
    if(this.production != null) {
      o.add("production", this.production.deepCopy());
    }
    o.addProperty("total_frames", this.totalFrames);
    o.addProperty("keyframe_count", this.keyframes.size());
    o.addProperty("fps", this.fps);
    final JsonArray arr = new JsonArray();
    for(final Keyframe kf : this.keyframes) {
      final JsonObject kObj = new JsonObject();
      kObj.addProperty("index", kf.index);
      kObj.addProperty("time_s", Math.round(kf.timeSec * 10000f) / 10000f);
      if(kf.modified) {
        kObj.addProperty("modified", true);
      }
      final JsonObject pObj = new JsonObject();
      kf.pose.writePoseFields(rig, pObj);
      kObj.add("pose", pObj);
      arr.add(kObj);
    }
    o.add("keyframes", arr);
    return o;
  }

  public void write(final StudioRig rig, final Path target) throws IOException {
    Files.createDirectories(target.toAbsolutePath().getParent());
    final Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
    Files.writeString(tmp, new GsonBuilder().setPrettyPrinting().create().toJson(this.toJson(rig)), StandardCharsets.UTF_8);
    try {
      Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch(final IOException e) {
      Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }
}
