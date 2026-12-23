package legend.game.combat.hd;

import com.google.gson.JsonParser;
import legend.core.gpu.Rect4i;
import legend.core.gte.MV;
import legend.core.renderer.*;
import legend.game.combat.trellis.HdRenderContext;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.release.ReleaseRuntime;
import legend.game.release.UserAnimationCorrections;
import legend.game.submap.fieldparty.BattleAnimationCorrection;
import legend.game.submap.fieldparty.FieldPartyRigSkin;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import legend.game.submap.fieldparty.BattleTimingTrace;
import legend.game.types.Keyframe0c;
import legend.game.types.Model124;
import org.joml.AxisAngle4f;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static legend.core.GameEngine.RENDERER;
import static legend.game.Graphics.GsGetLw;

/**
 * Battle Lavitz (char 1, 16 native parts) and Albert (char 5, 21 native parts) built from the ACCEPTED field models (source-rig bind v3) and, optionally, their accepted Tripo
 * spears (Claude, 2026-11-23). Body: FieldPartyRigSkin driven by the native battle parts (tools/fieldintake/prepare_rig_battle_bind.py). Spear: rigid prop in the native part-3
 * frame (prepare_spear_battle_prop.py), carried so its shaft passes through the HD right fist; the HD hand is turned (neutral wrist, knuckle line along the shaft) and its
 * fingers curled round the shaft, as for Shana's bow. Native animation, timing and effects are untouched.
 */
final class RigBattleHdModel implements HdBattleBody {
  private static final Logger LOGGER = LogManager.getLogger(RigBattleHdModel.class);
  /** Accepted field sources (Lavitz112 and Albert689 runtime-rig-v3); the battle payload reuses their mesh, weights and texture byte for byte. */
  static final String LAVITZ_SHA = "0cb486f3878d5bc9d2fb3e82912b5728d2a9ca97f2c70162afe49e38a5710044";
  static final String ALBERT_SHA = "59422ba24704459ad0b6e84311a076320d276440e95b25fa6afde545b19c3b8e";
  static final String HASCHEL_SHA = "0709a3c1a575a03ba5112263ddb46e755c82448ebaa26d27270948204467eec6";
  static final String ROSE_SHA = "474cf1de1708199191a0a41837ac900c8377146a094fc2b21c1d180f3288c4d4";
  static final String MERU_SHA = "525333fa92fbaa882c59b5f74e88efb731b437c344eed41bfeedc082cd7c355b";
  static final String KONGOL_SHA = "1acf9001115f4c5f6f7121029c29a1771b5e3011e82ceda354a6f75bd5ab9b2f";
  /** The owner-approved face-weight repair of the accepted Kongol model. */
  static final String KONGOL_FACE_REPAIR_SHA = "82902a8794c89fc1ecc627b168076a5012d8807713256212afb5b0ae22929cee";
  /** Side 0 = the character's right hand (the field prop's hand), side 1 = the left. The native spear part is parented to ONE hand per animation (checked on the native clips: Lavitz clip 39 and
   *  Albert clip 47 hold it in the left hand, every other clip in the right), so the holder is chosen every frame from the native hand parts' distance to the native shaft. */
  private static final String[] SIDES = {"Right", "Left"};
  private static final String[] HOLD_SUFFIX = {"ForeArm", "Hand", "HandIndex1", "HandMiddle1", "HandPinky1"};
  /** Bare-handed fists (Haschel): both hands curled once, no prop. */
  private static final float[] CURL_FIST = {80f, 100f, 70f};
  /** The holder switches only when the other hand is this much closer to the native shaft (native units): the idle stance has both hands near the shaft. */
  private static final float SWITCH_MARGIN = 25f;
  private static final String[] CURL_FINGERS = {"Index", "Middle", "Ring", "Pinky"};
  private static final float[] CURL = {70f, 90f, 60f};
  private final Mesh mesh;
  private final MeshObj object;
  private final Texture texture;
  private final FieldPartyRigSkin skin;
  private final String fingerprint;
  private final HdBattleProp spear;
  /** Installed Pose Studio corrections (null unless -D<name>.battle.animCorrection was valid) and the model currently being drawn (for the weapon override). */
  private final BattleAnimationCorrection.Replay replay;
  /** Phase 11B live preview target; null unless the development bridge is on. */
  private final legend.game.devbridge.LiveTarget live;
  private Model124 drawing;

  /** Joint index of the hand the native logic holds the prop with this frame (HD "RightHand"/"LeftHand"), or -1 when not holding; HAND_RELATIVE weapon keys apply only for their authored hand. */
  private int holderHandJoint() {
    return this.holding ? this.holdJoints[this.holder][1] : -1;
  }

  /** Weight (0..1) with which an authored HAND_RELATIVE weapon owns the holder hand this frame; the native-shaft hand reach is faded out by it (0 = production behaviour exactly). */
  private float handRelReach;

  private boolean replayWeapon(final Matrix4f weaponWorld) {
    return this.replay.applyWeapon(this.drawing, this.skin, this.root, weaponWorld, this.holderHandJoint());
  }
  private final int nativeParts;
  /** Native part of the prop (spear or axe), or -1 for a bare-handed fighter; native parts of the right and left hand (carry holder decision). */
  private final int propPart;
  private final int[] nativeHandPart;
  private final boolean fists, selfFit, hiltSword;
  private final int[][] holdJoints = new int[2][HOLD_SUFFIX.length];
  private final Vector3f[][] holdPivots = new Vector3f[2][HOLD_SUFFIX.length];
  private final Vector3f[] restKnuckles = new Vector3f[2];
  private final Vector3f[] palmPoint = new Vector3f[2];
  private final Vector3f[] handCentroid = new Vector3f[2];
  /** Current holder side (0 right, 1 left) and the hand whose fingers are curled (-1 none). */
  private int holder, curled = -1;
  private final MV root = new MV();
  private final Matrix4f world = new Matrix4f();
  private boolean holding;
  /** Mesh telemetry (test aid, -Dhdbattle.telemetry=true), per character id: [frames, max edge stretch vs the first frame, frames with an edge stretched beyond 3x, frames with a non-finite vertex]. */
  static final double[][] MESH = new double[9][4];
  private static final boolean TELEMETRY = Boolean.getBoolean("hdbattle.telemetry");
  private static final float MIN_EDGE = 3f;
  private final int charId;
  /** Capture metadata (default off): body label and the identity of the production anatomy corrections payload ("none" without one). */
  private final String label, correctionsIdentity;
  private final String importedPackageId;
  private boolean reportedImportedDraw;
  private Keyframe0c[][] capturedKeys;
  private String capturedClipFingerprint = "";

  /** The source model a body was built from, which must be the accepted one for the character (or Kongol's approved face repair). */
  static String bodySource(final String accepted, final String actual, final String label) throws IOException {
    if(accepted.equals(actual) || KONGOL_SHA.equals(accepted) && KONGOL_FACE_REPAIR_SHA.equals(actual)) {
      return actual;
    }
    throw new IOException("Battle HD body is not the accepted field " + label);
  }

  /** True for a battle bind written by Studio's character calibration. Earlier built-in binds carry no frame mode. */
  static boolean isStudioCalibrated(final com.google.gson.JsonObject bind) {
    final var calibration = bind.get("calibration");
    return calibration != null && calibration.isJsonObject() && calibration.getAsJsonObject().has("frame_mode")
      && "true_native_battle_v1".equals(calibration.getAsJsonObject().get("frame_mode").getAsString());
  }

  private static boolean correctionsBoundTo(final Path corrections, final Path bind) throws IOException {
    final var manifest = JsonParser.parseString(Files.readString(corrections.resolve("manifest.json"))).getAsJsonObject();
    return HdBattleFiles.hash(bind).equals(manifest.get("body_bind_sha256").getAsString());
  }

  /** SHA-256 over the payload's manifest.json and corrections.json file hashes; a missing file reads as "missing". */
  private static String correctionsIdentity(final Path dir) {
    try {
      final var md = java.security.MessageDigest.getInstance("SHA-256");
      for(final String f : new String[] {"manifest.json", "corrections.json"}) {
        md.update((Files.exists(dir.resolve(f)) ? HdBattleFiles.hash(dir.resolve(f)) : "missing").getBytes(java.nio.charset.StandardCharsets.UTF_8));
      }
      return java.util.HexFormat.of().formatHex(md.digest());
    } catch(final Exception e) {
      return "unreadable";
    }
  }
  private int[] edges;
  private float[] edgeRef;

  static void resetMesh() {
    for(final double[] row : MESH) {
      java.util.Arrays.fill(row, 0.0);
    }
  }

  RigBattleHdModel(final Path body, final Path spearDir, final String label, final String sourceSha, final int nativeParts, final int charId, final int propPart, final int rightHandPart, final int leftHandPart,
    final boolean fists) throws Exception {
    this(body, spearDir, label, sourceSha, nativeParts, charId, propPart, rightHandPart, leftHandPart, fists, "", List.of());
  }

  RigBattleHdModel(final Path body, final Path spearDir, final String label, final String sourceSha, final int nativeParts, final int charId, final int propPart, final int rightHandPart, final int leftHandPart,
    final boolean fists, final String importedPackageId, final List<UserAnimationCorrections.Candidate> packaged) throws Exception {
    this.nativeParts = nativeParts;
    this.propPart = propPart;
    this.nativeHandPart = new int[] {rightHandPart, leftHandPart};
    final boolean imported = !importedPackageId.isEmpty();
    this.charId = charId;
    this.importedPackageId = importedPackageId;
    final var manifest = JsonParser.parseString(Files.readString(body.resolve("manifest.json"))).getAsJsonObject();
    HdBattleFiles.verify(body, manifest, Set.of("mesh.trls", "basecolor.png", "native-weights.bin", "bind.json"));
    final String bodySource = bodySource(sourceSha, manifest.get("source_sha256").getAsString(), label);
    final var bind = JsonParser.parseString(Files.readString(body.resolve("bind.json"))).getAsJsonObject();
    if(bind.get("native_parts").getAsInt() != nativeParts || !bind.get("native_sha256").getAsString().equals(manifest.get("native_sha256").getAsString())) {
      throw new IOException("Battle HD bind is not for the " + nativeParts + "-part battle " + label);
    }
    this.fingerprint = bind.get("native_fingerprint").getAsString();
    // A Studio-calibrated rig, imported or built-in, carries its own anatomy: its hand pose is measured on itself.
    final boolean studioRig = imported || isStudioCalibrated(bind);
    final byte[] mesh = Files.readAllBytes(body.resolve("mesh.trls"));
    final var data = TrellisMeshData.decode(mesh);
    if(data.vertices().length / 16 != manifest.get("vertices").getAsInt() || data.indices().length / 3 != manifest.get("triangles").getAsInt()) {
      throw new IOException("Battle HD density mismatch");
    }
    this.skin = new FieldPartyRigSkin(data.vertices(), body, bodySource, BattleCalibrationFingerprint.sha256(mesh));
    // Optional draw-time anatomy corrections (-D<name>.battle.hdCorrections=<folder with manifest.json + corrections.json>); any failure rejects the HD body (native model stays). Default off.
    // An imported package takes none. Corrections made for an older body are skipped on a Studio-calibrated one, not allowed to reject it.
    final String configured = imported ? null : System.getProperty(label.toLowerCase() + ".battle.hdCorrections");
    final String corrections = studioRig && configured != null && !configured.isBlank() && !correctionsBoundTo(Path.of(configured), body.resolve("bind.json")) ? null : configured;
    this.label = label;
    this.correctionsIdentity = corrections == null || corrections.isBlank() ? "none" : correctionsIdentity(Path.of(corrections));
    if(corrections != null && !corrections.isBlank()) {
      this.skin.setCorrector(new HdBattleCorrections(Path.of(corrections), this.skin, body.resolve("bind.json")));
    }
    if(TELEMETRY && charId >= 0) {
      final int[] idx = data.indices();
      final int step = Math.max(1, idx.length / 3 / 30000);
      final java.util.ArrayList<Integer> list = new java.util.ArrayList<>();
      for(int t = 0; t < idx.length / 3; t += step) {
        list.add(idx[t * 3]);
        list.add(idx[t * 3 + 1]);
      }
      this.edges = list.stream().mapToInt(Integer::intValue).toArray();
    }
    // Native-prop-only bodies use the mapped skeleton without Mixamo hand or finger names.
    final var attach = spearDir == null ? null : JsonParser.parseString(Files.readString(spearDir.resolve("attach.json"))).getAsJsonObject();
    // Dart's sword only describes its hilt, so imported bodies and the built-in V3 Dart (character 0) measure the grip on their own hands.
    final boolean selfFit = studioRig || charId == 0;
    this.selfFit = selfFit;
    this.hiltSword = selfFit && attach != null && attach.has("guard_x");
    boolean held = attach != null && (attach.has("hand_joint_point") && "RightHand".equals(attach.get("hand_joint").getAsString()) || selfFit && attach.has("guard_x"));
    boolean curlFists = fists;
    if(selfFit && (held || curlFists)) {
      boolean named = true;
      for(final String side : SIDES) {
        for(final String suffix : HOLD_SUFFIX) {
          named &= HandFit.hasJoints(this.skin, side + suffix);
        }
      }
      if(!named) {
        LOGGER.warn("Imported {} rig lacks hand joint names: {} without a fitted hand pose", label, curlFists ? "fists are drawn" : "the HD weapon follows the original weapon part");
        held = false;
        curlFists = false;
      }
    }
    this.fists = curlFists;
    for(int side = 0; (held || curlFists || !studioRig && spearDir != null) && side < 2; side++) {
      for(int i = 0; i < HOLD_SUFFIX.length; i++) {
        final String name = SIDES[side] + HOLD_SUFFIX[i];
        this.holdJoints[side][i] = this.skin.jointIndex(name);
        if(this.holdJoints[side][i] < 0) {
          throw new IOException("Battle " + label + " rig lacks joint " + name);
        }
        final var pv = bind.getAsJsonArray("source_pivots").get(this.holdJoints[side][i]).getAsJsonArray();
        this.holdPivots[side][i] = new Vector3f(pv.get(0).getAsFloat(), pv.get(1).getAsFloat(), pv.get(2).getAsFloat());
      }
      final Vector3f rf = new Vector3f(this.holdPivots[side][3]).sub(this.holdPivots[side][1]);
      final Vector3f rk = new Vector3f(this.holdPivots[side][4]).sub(this.holdPivots[side][2]);
      if(rf.lengthSquared() > 1e-8f) {
        rf.normalize();
        rk.fma(-rk.dot(rf), rf);
        if(rk.lengthSquared() > 1e-8f) {
          this.restKnuckles[side] = rk.normalize();
        }
      }
    }
    if(held && selfFit) {
      this.palmPoint[0] = HandFit.palmCrease(this.skin, "Right");
      this.palmPoint[1] = HandFit.palmCrease(this.skin, "Left");
      if(this.palmPoint[0] == null || this.palmPoint[1] == null) {
        LOGGER.warn("Imported {} rig has no hand vertices: the HD weapon follows the original weapon part", label);
        this.palmPoint[0] = null;
        this.palmPoint[1] = null;
      }
    } else if(held) {
        final var pt = attach.getAsJsonArray("hand_joint_point");
        this.palmPoint[0] = new Vector3f(pt.get(0).getAsFloat(), pt.get(1).getAsFloat(), pt.get(2).getAsFloat());
        // The left palm point is the right one mirrored through the rig's mid plane (normal = left hand pivot - right hand pivot, through their midpoint): Lavitz mirrors X, Albert Z.
        final Vector3f pr = this.holdPivots[0][1], pl = this.holdPivots[1][1];
        final Vector3f n = new Vector3f(pl).sub(pr).normalize();
        final Vector3f mid = new Vector3f(pl).add(pr).mul(0.5f);
        this.palmPoint[1] = new Vector3f(this.palmPoint[0]).sub(new Vector3f(n).mul(2f * new Vector3f(this.palmPoint[0]).sub(mid).dot(n)));
    }
    this.skin.setReach((rig, model) -> this.reach(model));
    if(curlFists) {
      this.skin.setGrips(new String[] {"RightHand", "LeftHand"}, CURL_FINGERS, CURL_FIST);
    }
    Texture loaded = null;
    Mesh made = null;
    HdBattleProp madeSpear = null;
    try {
      if(spearDir != null) {
        madeSpear = HdBattleProp.preferred(spearDir, manifest.get("native_sha256").getAsString(), propPart, bind.get("scale").getAsFloat());
        if(selfFit && attach.has("guard_x") && !madeSpear.useHiltFrame()) {
          this.palmPoint[0] = null;
          this.palmPoint[1] = null;
        }
      }
      loaded = Texture.filteredPng("Battle " + label + " base color", body.resolve("basecolor.png"));
      made = RENDERER.api().makeMesh("Battle " + label + " HD", VertexOrder.TRIANGLES, legend.game.combat.trellis.HdLighting.vertices(data), data.indices(), true, false, null, BufferUsage.DYNAMIC);
      int offset = 0;
      final int[] sizes = {4, 3, 2, 1, 1, 4, 1};
      for(int i = 0; i < sizes.length; i++) {
        made.attribute(i, offset, sizes[i], 16);
        offset += sizes[i];
      }
      this.object = new MeshObj("Battle " + label + " HD", new Mesh[] {made}, false);
      this.mesh = made;
      this.texture = loaded;
      this.spear = madeSpear;
    } catch(final Throwable t) {
      if(madeSpear != null) {
        madeSpear.delete();
      }
      if(made != null) {
        made.delete();
      }
      if(loaded != null) {
        loaded.delete();
      }
      throw t;
    }
    // Optional Pose Studio corrections (default off): -D<name>.battle.animCorrection=<*.animcorr.json or folder>. Joint rotations run in the rig's final stage, after the production corrector, reach and
    // grip stages. Weapon (WORLD/NATIVE/HAND_RELATIVE) replay is accepted for the rigid props with a declared shaft frame (hammer, spears, axe, rapier; Phase 8.1F.2/3B) and validated against the
    // prop's name and manifest hash; a body without such a prop (bare-handed, bows use another class) rejects weapon data. Any problem keeps the production HD body, corrections and weapon unchanged.
    final BattleAnimationCorrection.WeaponIdentity weaponIdentity = this.spear != null && this.spear.isRigid() ? new BattleAnimationCorrection.WeaponIdentity(this.spear.propName(), this.spear.manifestSha()) : null;
    // Enemy bodies (charId < 0, e.g. Hoax Kongol) never take party corrections or the live bridge.
    BattleAnimationCorrection.Replay installed = charId >= 0
      ? BattleAnimationCorrection.installReplay(this.skin, label, bodySource, manifest.get("native_sha256").getAsString(), weaponIdentity, true, packaged)
      : null;
    if(charId >= 0 && legend.game.devbridge.DevBridge.ON) {
      // Phase 11B (development bridge only): every body gets a replay so a validated live preview can be installed on it later; with nothing submitted it behaves exactly like production.
      installed = (installed == null ? BattleAnimationCorrection.Replay.empty() : installed).enableLive(this.skin);
      this.live = new legend.game.devbridge.LiveTarget(label, charId, 3, this.fingerprint, nativeParts, bodySource, manifest.get("native_sha256").getAsString(), this.spear != null, this.spear != null && this.spear.isRigid(),
        BattleAnimationCorrection.RigSchema.forV3(this.skin), weaponIdentity, installed,
        new legend.game.submap.fieldparty.LivePoseCapture(this.skin, bind)::capture, importedPackageId);
    } else {
      this.live = null;
    }
    this.replay = installed;
  }

  @Override
  public boolean matches(final Model124 model) throws Exception {
    return model.modelParts_00.length == this.nativeParts && HdBattleFiles.fingerprint(model).equals(this.fingerprint);
  }

  @Override
  public long propMask() {
    return this.propPart >= 0 ? 1L << this.propPart : 0L;
  }

  @Override
  public boolean hasProp() {
    return this.spear != null;
  }

  void prepareNativePropPose(final Model124 model) {
    GsGetLw(model.coord2_14, this.root);
    this.skin.apply(model, this.mesh.vertices());
  }

  Vector3f nativePropPalm(final int side) {
    final MV hand = new MV();
    this.skin.jointWorld(this.holdJoints[side][1], this.root, hand);
    final Vector3f fist = new Vector3f(this.holdPivots[side][1]).lerp(this.holdPivots[side][3], 0.65f);
    return hand.transform(fist).add(hand.transfer);
  }

  @Override
  public void queue(final Model124 model, final boolean useScissor, final Rect4i scissor, final boolean propVisible) {
    this.drawing = model;
    final boolean player = this.charId >= 0;
    final boolean traceCorrection = player && BattleAnimationCorrection.TRACE;
    final boolean capture = player && HdBattleCapture.wants(this.charId);
    if(this.live != null) {
      this.live.beginDraw(model);   // Phase 11B: installs a validated preview at the start of the draw (the safe boundary)
    }
    if(player && BattleTimingTrace.ON) {
      BattleTimingTrace.record(this.charId, model);   // Phase 8.1F.3A.1 diagnostic, default off
    }
    if(this.live != null) {
      legend.game.devbridge.BattleDrawPublisher.publish(this.charId, this.label, 3, this.fingerprint, this.nativeParts, model, this.spear != null, this.spear != null && this.spear.isRigid(), this.live);   // Phase 11A read-only snapshot, default off
    }
    GsGetLw(model.coord2_14, this.root);
    if(traceCorrection) {
      BattleAnimationCorrection.recordRoot(this.root);
    }
    this.holding = this.spear != null && propVisible && this.palmPoint[0] != null;
    if(this.holding) {
      this.chooseHolder(model);
    }
    // Authored hand-relative weapon: hands the holder hand's orientation to the Pose Studio authoring (fades out the native-shaft reach for this frame). No replay installed: always 0.
    this.handRelReach = this.replay == null ? 0f : this.replay.handRelativeWeight(model, this.holderHandJoint());
    if(this.selfFit && this.holding) {
      this.skin.setReachTwistShare(this.holdJoints[this.holder][0], this.holdJoints[this.holder][1], 0.5f);
    } else {
      this.skin.setReachTwistShare(-1, -1, 0f);
    }
    final int wanted = this.holding ? this.holder : -1;
    if(!this.fists && wanted != this.curled) {
      if(wanted >= 0) {
        this.skin.setGrip(SIDES[wanted] + "Hand", CURL_FINGERS, CURL);
      } else {
        this.skin.setGrip(SIDES[this.curled] + "Hand", CURL_FINGERS, new float[] {0f, 0f, 0f});
      }
      this.curled = wanted;
    }
    this.skin.apply(model, this.mesh.vertices());
    if(this.live != null) {
      this.live.afterApply();   // Phase 11B: answers a pending pose capture from the pose just rendered
    }
    if(traceCorrection) {
      BattleAnimationCorrection.lastDrawKeyPos = BattleAnimationCorrection.keyPos(model);
      if(this.holding) {
        final MV hand = new MV();
        this.skin.jointWorld(this.holderHandJoint(), this.root, hand);
        BattleAnimationCorrection.recordHolder(this.holder, hand, this.palm());
      } else {
        BattleAnimationCorrection.recordHolder(-1, null, null);
      }
    }
    if(capture) {
      if(this.capturedKeys != model.keyframes_90) {
        this.capturedKeys = model.keyframes_90;
        this.capturedClipFingerprint = this.capturedKeys == null || this.capturedKeys.length == 0 ? "" : BattleAnimationCorrection.fingerprint(this.capturedKeys);
      }
      HdBattleCapture.record(model, this.skin, this.capturedClipFingerprint, this.mesh.vertices());
    }
    if(TELEMETRY && player) {
      this.measure(this.mesh.vertices());
    }
    this.mesh.update();
    this.world.set(this.root).setTranslation(this.root.transfer);
    final var queued = legend.game.combat.trellis.HdLighting.queueStandard(RENDERER, this.object, this.world, this.root).texture(this.texture, 0).depthOffset(HdRenderContext.depthOffset(model));
    if(useScissor) {
      queued.scissor(scissor);
    }
    if(!this.reportedImportedDraw && !this.importedPackageId.isEmpty()) {
      this.reportedImportedDraw = true;
      LOGGER.info("{} battle replacement verified on a submitted HD frame: {}; HD weapon={}; hand fitted={}; native weapon shown by script={}",
        this.label, this.importedPackageId, this.spear != null, this.palmPoint[0] != null, propVisible);
      ReleaseRuntime.recordBattleReplacementDraw(this.importedPackageId);
    }
    if(this.spear != null && propVisible) {
      // Weapon replay runs after the skeleton is final; native script visibility (propVisible) is never overridden.
      this.spear.queueCarried(model, useScissor, scissor, this.holding ? this.palm() : null, this.replay == null ? null : this::replayWeapon);
    }
    if(capture) {
      // Phase 8.1F.3C.2 production-baseline metadata of this draw (default off with the capture): explicit prop visibility, holder, root, drawn weapon matrix, skinning mode, corrections identity.
      final float[] root12 = new float[12], palm3 = {Float.NaN, Float.NaN, Float.NaN};
      for(int r = 0; r < 3; r++) {
        for(int c = 0; c < 3; c++) {
          root12[r * 3 + c] = this.root.get(c, r);
        }
      }
      root12[9] = this.root.transfer.x;
      root12[10] = this.root.transfer.y;
      root12[11] = this.root.transfer.z;
      if(this.holding) {
        final Vector3f p = this.palm();
        palm3[0] = p.x;
        palm3[1] = p.y;
        palm3[2] = p.z;
      }
      final boolean drawn = this.spear != null && propVisible;
      HdBattleCapture.recordMeta(this.label, this.skin.usesDualQuaternion(), this.correctionsIdentity, this.replay == null ? 0 : this.replay.count(), this.skin.calibrationFingerprint(), this.capturedClipFingerprint, model, BattleAnimationCorrection.keyPos(model), propVisible, drawn,
        this.holding ? this.holder : -1, root12, drawn ? this.spear.lastWorld12() : new float[] {Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN}, palm3);
    }
  }

  private void measure(final float[] v) {
    final int n = this.edges.length / 2;
    final boolean first = this.edgeRef == null;
    if(first) {
      this.edgeRef = new float[n];
    }
    float worst = 0f;
    int beyond = 0;
    boolean bad = false;
    for(int e = 0; e < n; e++) {
      final int a = this.edges[e * 2] * 16, b = this.edges[e * 2 + 1] * 16;
      final float dx = v[a] - v[b], dy = v[a + 1] - v[b + 1], dz = v[a + 2] - v[b + 2];
      final float len = (float)Math.sqrt(dx * dx + dy * dy + dz * dz);
      if(!Float.isFinite(len)) {
        bad = true;
        continue;
      }
      if(first) {
        this.edgeRef[e] = len;
      } else if(this.edgeRef[e] >= MIN_EDGE) {
        // Only edges that were at least MIN_EDGE units long in the first (idle) frame: a ratio on near-zero seam edges says nothing.
        final float ratio = len / this.edgeRef[e];
        worst = Math.max(worst, ratio);
        beyond += ratio > 3f ? 1 : 0;
      }
    }
    final double[] row = MESH[this.charId];
    row[0]++;
    row[1] = Math.max(row[1], worst);
    row[2] += beyond > 0 ? 1 : 0;
    row[3] += bad ? 1 : 0;
  }

  /** Per frame: the hand whose native part is closer to the native shaft holds the spear (with hysteresis). Hand centroids come from the native hand parts' own vertices (the part origins are not the palms). */
  private void chooseHolder(final Model124 model) {
    final Matrix4f part = this.spear.partWorld(model);
    final Vector3f axis = this.spear.shaftAxisWorld(model);
    final Vector3f onShaft = this.spear.shaftPointWorld(part);
    final float[] distance = new float[2];
    final MV mv = new MV();
    for(int side = 0; side < 2; side++) {
      if(this.handCentroid[side] == null) {
        final var v = model.modelParts_00[this.nativeHandPart[side]].tmd_08.vert_top_00;
        final Vector3f sum = new Vector3f();
        for(int i = 0; i < v.length; i++) {
          sum.add(v[i].get(0), v[i].get(1), v[i].get(2));
        }
        this.handCentroid[side] = sum.div(Math.max(1, v.length));
      }
      GsGetLw(model.modelParts_00[this.nativeHandPart[side]].coord2_04, mv);
      final Vector3f d = mv.transform(new Vector3f(this.handCentroid[side])).add(mv.transfer).sub(onShaft);
      distance[side] = d.fma(-d.dot(axis), axis).length();
    }
    final int other = 1 - this.holder;
    if(distance[other] + SWITCH_MARGIN < distance[this.holder]) {
      this.holder = other;
    }
    HdBattleProp.noteHolder(this.holder);
  }

  private Vector3f jointPoint(final int slot) {
    final MV joint = new MV();
    this.skin.jointWorld(this.holdJoints[this.holder][slot], this.root, joint);
    return joint.transform(new Vector3f(this.holdPivots[this.holder][slot])).add(joint.transfer);
  }

  /** The HD fist centre in world space after the latest skin pass. */
  private Vector3f palm() {
    final MV joint = new MV();
    this.skin.jointWorld(this.holdJoints[this.holder][1], this.root, joint);
    return joint.transform(new Vector3f(this.palmPoint[this.holder])).add(joint.transfer);
  }

  private static float smooth(final float v, final float a, final float b) {
    final float t = Math.max(0f, Math.min(1f, (v - a) / (b - a)));
    return t * t * (3 - 2 * t);
  }

  private static Matrix3f frame(final Vector3f f, final Vector3f k) {
    final Vector3f c = new Vector3f(f).cross(k);
    return new Matrix3f(f.x, f.y, f.z, k.x, k.y, k.z, c.x, c.y, c.z);
  }

  /**
   * First-pass hook of the rig (native part rotations already applied). Same hand rule as Shana's bow: the HD hand continues the forearm (neutral wrist) with its knuckle
   * line along the spear shaft so the fist wraps it; blended out when the forearm points along the shaft (no defined roll). For self-fit rigs (Dart V3 / imported),
   * resolves the shaft sign against the neutral forearm frame and caps axial wrist roll so leaf-role bind jumps cannot candy-wrapper the wrist.
   */
  private Matrix3f[] reach(final Model124 model) {
    if(!this.holding || this.spear == null) {
      return null;
    }
    final Vector3f axis = this.spear.shaftAxisWorld(model);
    if(axis == null) {
      return null;
    }
    final Vector3f fore = this.jointPoint(0), hand = this.jointPoint(1), index = this.jointPoint(2), middle = this.jointPoint(3), pinky = this.jointPoint(4);
    final Matrix3f foreMap = this.skin.jointMapping(this.holdJoints[this.holder][0]);
    final Matrix3f delta = solveHandReach(fore, hand, index, middle, pinky, axis, new Matrix3f(this.root), this.handRelReach,
      this.selfFit, this.hiltSword, foreMap, this.restKnuckles[this.holder]);
    if(delta == null) {
      return null;
    }
    final Matrix3f[] out = new Matrix3f[this.skin.joints()];
    out[this.holdJoints[this.holder][1]] = delta;
    return out;
  }

  /** Computes the model-space additive wrist rotation for {@link #reach}, or null when blended out. */
  static Matrix3f solveHandReach(final Vector3f fore, final Vector3f hand, final Vector3f index, final Vector3f middle,
      final Vector3f pinky, final Vector3f shaftAxisWorld, final Matrix3f root3, final float handRelReach,
      final boolean selfFit, final boolean hiltSword, final Matrix3f foreMapping, final Vector3f restKnucklesLocal) {
    final Vector3f dir = new Vector3f(hand).sub(fore);
    final Vector3f fingers = new Vector3f(middle).sub(hand);
    final Vector3f knuckles = new Vector3f(pinky).sub(index);
    if(dir.lengthSquared() < 1e-6f || fingers.lengthSquared() < 1e-6f) {
      return null;
    }
    dir.normalize();
    fingers.normalize();
    knuckles.fma(-knuckles.dot(fingers), fingers);
    if(knuckles.lengthSquared() < 1e-8f) {
      return null;
    }
    knuckles.normalize();
    final Vector3f axis = new Vector3f(shaftAxisWorld);
    Vector3f target = new Vector3f(axis).fma(-axis.dot(dir), dir);
    float weight = smooth(target.length(), 0.35f, 0.7f);
    if(handRelReach > 0f) {
      weight *= 1f - Math.min(1f, handRelReach);   // authored hand-relative weapon: the hand keeps the orientation Pose Studio authored against
    }
    if(selfFit && foreMapping != null && restKnucklesLocal != null) {
      final Vector3f neutralKnuckles = new Matrix3f(root3).mul(foreMapping).transform(new Vector3f(restKnucklesLocal));
      neutralKnuckles.fma(-neutralKnuckles.dot(dir), dir);
      if(neutralKnuckles.lengthSquared() <= 1e-8f) {
        return null;
      }
      neutralKnuckles.normalize();
      final float maxRoll = (float)Math.toRadians(hiltSword ? 85.0 : 80.0);
      // Cap the incoming hand's axial twist about dir so fading weight (forearm along sword) never drops back to a 140+ deg bind jump.
      final Vector3f knucklesInDir = new Vector3f(knuckles).fma(-knuckles.dot(dir), dir);
      Vector3f baseKnuckles = knuckles;
      if(knucklesInDir.lengthSquared() > 1e-8f) {
        knucklesInDir.normalize();
        final float inRoll = (float)Math.atan2(dir.dot(new Vector3f(neutralKnuckles).cross(knucklesInDir)), neutralKnuckles.dot(knucklesInDir));
        if(Math.abs(inRoll) > maxRoll) {
          final float clampedIn = Math.max(-maxRoll, Math.min(maxRoll, inRoll));
          baseKnuckles = new Matrix3f().rotation(clampedIn, dir.x, dir.y, dir.z).transform(new Vector3f(neutralKnuckles)).normalize();
        }
      }
      if(weight <= 0f) {
        if(baseKnuckles == knuckles) {
          return null;
        }
        final Matrix3f rotation = new Matrix3f(frame(dir, baseKnuckles)).mul(new Matrix3f(frame(fingers, knuckles)).transpose());
        final Matrix3f inverse = new Matrix3f(root3).invert();
        return new Matrix3f(inverse).mul(rotation).mul(root3);
      }
      target.normalize();
      if(hiltSword) {
        // Sword hilt (+X = blade tip, -X = pommel): keep knuckles (Index -> Pinky) toward the pommel (-target) within 135 deg of neutral forearm.
        final Vector3f pommel = new Vector3f(target).negate();
        if(pommel.dot(neutralKnuckles) > -0.70710677f) {
          target.set(pommel);
        } else if(target.dot(neutralKnuckles) < 0f) {
          target.negate();
        }
      } else if(target.dot(neutralKnuckles) < 0f) {
        target.negate();
      }
      final float roll = (float)Math.atan2(dir.dot(new Vector3f(neutralKnuckles).cross(target)), neutralKnuckles.dot(target));
      final float clamped = Math.max(-maxRoll, Math.min(maxRoll, roll));
      target = new Matrix3f().rotation(clamped, dir.x, dir.y, dir.z).transform(new Vector3f(neutralKnuckles)).normalize();
      final Matrix3f baseRot = baseKnuckles == knuckles
        ? new Matrix3f()
        : new Matrix3f(frame(dir, baseKnuckles)).mul(new Matrix3f(frame(fingers, knuckles)).transpose());
      final Matrix3f fullRot = new Matrix3f(frame(dir, target)).mul(new Matrix3f(frame(fingers, knuckles)).transpose());
      final Matrix3f delta = new Matrix3f(fullRot).mul(new Matrix3f(baseRot).transpose());
      final AxisAngle4f aa = new AxisAngle4f().set(delta);
      aa.angle *= weight;
      final Matrix3f blended = new Matrix3f().rotation(aa).mul(baseRot);
      final Matrix3f inverse = new Matrix3f(root3).invert();
      return new Matrix3f(inverse).mul(blended).mul(root3);
    }
    if(weight <= 0f) {
      return null;
    }
    if(axis.dot(knuckles) < 0f) {
      axis.negate();
    }
    target = new Vector3f(axis).fma(-axis.dot(dir), dir);
    target.normalize();
    final Matrix3f rotation = new Matrix3f(frame(dir, target)).mul(new Matrix3f(frame(fingers, knuckles)).transpose());
    final AxisAngle4f aa = new AxisAngle4f().set(rotation);
    aa.angle *= weight;
    final Matrix3f blended = new Matrix3f().rotation(aa);
    final Matrix3f inverse = new Matrix3f(root3).invert();
    return new Matrix3f(inverse).mul(blended).mul(root3);
  }

  @Override
  public void delete() {
    if(this.live != null) {
      this.live.close();   // Phase 11B: a preview never outlives its character instance
    }
    if(this.spear != null) {
      this.spear.delete();
    }
    this.object.delete();
    this.texture.delete();
  }
}
