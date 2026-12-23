package legend.game.submap.fieldparty;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import legend.game.types.Model124;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Loads an {@code hd-pose-studio} v1 pose JSON and builds a {@link FieldPartyRigSkin.Corrector} that smoothly replaces
 * Kongol's native folded-arms pose with the user-authored Pose Studio arm pose while leaving idle, walk, run, and the
 * rest of his body (hips, legs, torso, head, scene facing) driven by the native animation.
 */
public final class PoseStudioFieldPose {
  public static final int VERSION = 1;

  // Canonical native torso-to-arm rotations (Spine2^T * mappings[j]) for Kongol's folded-arms pose
  // (measured from DRGN23/5 m6 slot 4 final frame; matches all Kongol folded-arms banks to <= 0.5 deg,
  // while all non-folded slots across all 37 Kongol banks stay >= 67.6 deg away).
  private static final float[] FOLD_REF_LEFT_ARM = {-0.0086315f, 0.5788641f, -0.8153783f, 0.177829f, 0.8032998f, 0.5684067f, 0.9840235f, -0.1400918f, -0.1098725f};
  private static final float[] FOLD_REF_LEFT_FORE = {-0.5083433f, 0.8610018f, -0.0162175f, 0.4240319f, 0.2666545f, 0.8655012f, 0.7495226f, 0.433095f, -0.5006442f};
  private static final float[] FOLD_REF_RIGHT_ARM = {-0.0300377f, -0.6213853f, 0.7829292f, -0.4374881f, 0.7124445f, 0.5486593f, -0.8987224f, -0.3260417f, -0.2932489f};
  private static final float[] FOLD_REF_RIGHT_FORE = {-0.5688257f, -0.8131384f, -0.1234635f, -0.6304985f, 0.3347296f, 0.7003055f, -0.5281184f, 0.4761953f, -0.7030853f};

  private static final float[] MERU_HAMMER_REF_LEFT_ARM = {0.4232033f, -0.1142495f, -0.8988029f, 0.7401456f, 0.6157613f, 0.270228f, 0.5225744f, -0.7796061f, 0.3451534f};
  private static final float[] MERU_HAMMER_REF_LEFT_FORE = {-0.0856609f, 0.568402f, -0.8182799f, 0.2019616f, 0.8141543f, 0.5443941f, 0.9756404f, -0.1186278f, -0.1845364f};
  private static final float[] MERU_HAMMER_REF_RIGHT_ARM = {0.5206182f, -0.3064346f, 0.7969034f, -0.3980219f, 0.7386348f, 0.5440567f, -0.755338f, -0.6004306f, 0.262579f};
  private static final float[] MERU_HAMMER_REF_RIGHT_FORE = {-0.9593337f, 0.1408836f, 0.2446046f, -0.1791462f, -0.9735379f, -0.1418838f, 0.2181426f, -0.1799339f, 0.959186f};

  private static final float[] ALBERT_SPEAR_REF_LEFT_ARM = {0.999076f, 0.033392f, -0.027064f, -0.013510f, 0.841704f, 0.539770f, 0.040804f, -0.538906f, 0.841377f};
  private static final float[] ALBERT_SPEAR_REF_LEFT_FORE = {0.954088f, -0.191305f, -0.230476f, 0.295045f, 0.732866f, 0.613071f, 0.051625f, -0.652924f, 0.755662f};
  private static final float[] ALBERT_SPEAR_REF_RIGHT_ARM = {0.970684f, -0.157264f, 0.181775f, 0.207471f, 0.930047f, -0.303262f, -0.121367f, 0.332085f, 0.935409f};
  private static final float[] ALBERT_SPEAR_REF_RIGHT_FORE = {0.345552f, -0.691072f, 0.634833f, 0.936185f, 0.300325f, -0.182654f, -0.064429f, 0.657438f, 0.750749f};

  private static final float[] MIRANDA_BOW_REF_LEFT_ARM = {0.846952f, 0.001618f, 0.531667f, -0.508508f, 0.294402f, 0.809164f, -0.155215f, -0.955680f, 0.250167f};
  private static final float[] MIRANDA_BOW_REF_LEFT_FORE = {0.785308f, 0.168131f, 0.595839f, -0.610808f, 0.367448f, 0.701353f, -0.101021f, -0.914720f, 0.391256f};
  private static final float[] MIRANDA_BOW_REF_RIGHT_ARM = {0.796427f, -0.566361f, 0.211990f, 0.253573f, 0.631005f, 0.733167f, -0.549004f, -0.530159f, 0.646163f};
  private static final float[] MIRANDA_BOW_REF_RIGHT_FORE = {0.326559f, -0.935923f, 0.131938f, -0.023719f, 0.131432f, 0.991041f, -0.944879f, -0.326763f, 0.020722f};

  private static final float[] KONGOL96_AXE_REF_LEFT_ARM = {0.995434f, 0.015231f, 0.094225f, -0.001282f, 0.989231f, -0.146360f, -0.095440f, 0.145571f, 0.984734f};
  private static final float[] KONGOL96_AXE_REF_LEFT_FORE = {0.936186f, 0.348956f, -0.042260f, -0.346196f, 0.936174f, 0.061053f, 0.060867f, -0.042527f, 0.997240f};
  private static final float[] KONGOL96_AXE_REF_RIGHT_ARM = {0.940136f, 0.277027f, 0.198493f, -0.314438f, 0.929711f, 0.191742f, -0.131423f, -0.242678f, 0.961164f};
  private static final float[] KONGOL96_AXE_REF_RIGHT_FORE = {0.669342f, -0.734984f, -0.108531f, 0.673628f, 0.538757f, 0.505930f, -0.313379f, -0.411750f, 0.855719f};

  private static final float[] KONGOL96_SLOT3_REF_LEFT_ARM = {0.994918f, 0.010219f, 0.100169f, 0.005811f, 0.987351f, -0.158446f, -0.100521f, 0.158223f, 0.982273f};
  private static final float[] KONGOL96_SLOT3_REF_LEFT_FORE = {0.966996f, 0.252123f, 0.036787f, -0.246720f, 0.962603f, -0.111910f, -0.063627f, 0.099140f, 0.993037f};
  private static final float[] KONGOL96_SLOT3_REF_RIGHT_ARM = {0.952700f, -0.079592f, 0.293306f, -0.191292f, 0.592893f, 0.782231f, -0.236158f, -0.801339f, 0.549623f};
  private static final float[] KONGOL96_SLOT3_REF_RIGHT_FORE = {0.908392f, -0.142557f, -0.393067f, 0.402659f, 0.551538f, 0.730529f, 0.112649f, -0.821878f, 0.558414f};

  private static final float[] KONGOL96_SLOT8_REF_LEFT_ARM = {0.980403f, 0.160609f, 0.114082f, -0.159034f, 0.987009f, -0.022836f, -0.116267f, 0.004245f, 0.993209f};
  private static final float[] KONGOL96_SLOT8_REF_LEFT_FORE = {0.870372f, 0.492392f, 0.001787f, -0.479101f, 0.846029f, 0.233872f, 0.113645f, -0.204412f, 0.972266f};
  private static final float[] KONGOL96_SLOT8_REF_RIGHT_ARM = {0.973024f, 0.228116f, -0.034462f, -0.196058f, 0.896355f, 0.397629f, 0.121596f, -0.380146f, 0.916899f};
  private static final float[] KONGOL96_SLOT8_REF_RIGHT_FORE = {0.504100f, -0.812015f, -0.294135f, 0.694737f, 0.178947f, 0.696649f, -0.513054f, -0.555527f, 0.654344f};

  private static final float BLEND_START_DEG = 65f;
  private static final float BLEND_FULL_DEG = 25f;
  private static final float MERU_BLEND_FULL_DEG = 20f;
  private static final float ALBERT_BLEND_START_DEG = 18f;
  private static final float ALBERT_BLEND_FULL_DEG = 5f;
  private static final float KONGOL96_SLOT3_BLEND_START_DEG = 45f;
  private static final float KONGOL96_SLOT8_BLEND_START_DEG = 14f;

  public record WeaponPose(float[] euler, float[] posM, boolean visible) { }

  private final float[][] euler;
  private final WeaponPose weapon;
  private final Vector3f rootOffset;
  private final boolean ground;
  private int weaponHandJoint = -1;
  private Matrix3f weaponHandRelRot;
  private Vector3f weaponHandRelPosM;

  private PoseStudioFieldPose(final float[][] euler, final WeaponPose weapon, final Vector3f rootOffset, final boolean ground) {
    this.euler = euler;
    this.weapon = weapon;
    this.rootOffset = rootOffset;
    this.ground = ground;
  }

  public WeaponPose weapon() {
    return this.weapon;
  }

  public int weaponHandJoint() {
    return this.weaponHandJoint;
  }

  public Matrix3f weaponHandRelRot() {
    return this.weaponHandRelRot;
  }

  public Vector3f weaponHandRelPosM() {
    return this.weaponHandRelPosM;
  }

  public static PoseStudioFieldPose load(final Path file, final FieldPartyRigSkin rig, final String expectedSourceSha) throws IOException {
    return parse(Files.readString(file), file.toString(), rig, expectedSourceSha);
  }

  static PoseStudioFieldPose parse(final String json, final String label, final FieldPartyRigSkin rig, final String expectedSourceSha) throws IOException {
    final JsonObject o = JsonParser.parseString(json).getAsJsonObject();
    if(o.get("version").getAsInt() != VERSION || !"hd-pose-studio".equals(o.get("format").getAsString())) {
      throw new IOException("Not an HD Pose Studio v1 file: " + label);
    }
    if(!expectedSourceSha.equals(o.get("source_sha256").getAsString())) {
      throw new IOException("Pose source_sha256 mismatch: " + label);
    }
    final float[][] euler = new float[rig.joints()][3];
    for(final var entry : o.getAsJsonObject("joints").entrySet()) {
      final int j = rig.jointIndex(entry.getKey());
      if(j < 0) {
        throw new IOException("Unknown joint in pose file: " + entry.getKey());
      }
      final JsonArray a = entry.getValue().getAsJsonArray();
      for(int k = 0; k < 3; k++) {
        final float v = a.get(k).getAsFloat();
        if(!Float.isFinite(v) || Math.abs(v) > 180.001f) {
          throw new IOException("Angle out of range on " + entry.getKey());
        }
        euler[j][k] = v;
      }
    }
    WeaponPose weapon = null;
    if(o.has("weapon") && o.get("weapon").isJsonObject()) {
      final JsonObject w = o.getAsJsonObject("weapon");
      final float[] we = readVec3(w.getAsJsonArray("euler"));
      final float[] wp = readVec3(w.getAsJsonArray("pos_m"));
      final boolean vis = !w.has("visible") || w.get("visible").getAsBoolean();
      weapon = new WeaponPose(we, wp, vis);
    }
    final Vector3f rootOffset = o.has("root_offset_m") ? new Vector3f(readVec3(o.getAsJsonArray("root_offset_m"))) : new Vector3f();
    final boolean ground = !o.has("ground") || o.get("ground").getAsBoolean();
    return new PoseStudioFieldPose(euler, weapon, rootOffset, ground);
  }

  Vector3f rootOffset() {
    return new Vector3f(this.rootOffset);
  }

  Matrix3f[] localRotations(final Matrix3f[] frames) {
    final Matrix3f[] local = new Matrix3f[frames.length];
    for(int j = 0; j < frames.length; j++) {
      final Matrix3f q = eulerMatrix(this.euler[j][0], this.euler[j][1], this.euler[j][2]);
      local[j] = new Matrix3f(frames[j]).mul(q).mul(new Matrix3f(frames[j]).transpose());
    }
    return local;
  }

  FieldPartyRigSkin.Corrector fullPoseCorrector(final FieldPartyRigSkin rig) {
    return blendedFullPoseCorrector(rig, () -> 1.0);
  }

  public FieldPartyRigSkin.Corrector blendedFullPoseCorrector(final FieldPartyRigSkin rig, final java.util.function.DoubleSupplier weight) {
    final int[] order = rig.jointOrder();
    final Matrix3f[] rotations = this.localRotations(buildFrames(rig, order));
    for(final int j : order) {
      final int parent = rig.parentOf(j);
      if(parent >= 0) {
        rotations[parent].mul(rotations[j], rotations[j]);
      } else {
        // Pose Studio uses Y-up, while native field model space uses Y-down and reversed Z.
        rotations[j].rotateLocalX((float)Math.PI);
      }
    }
    final Quaternionf[] studioQ = new Quaternionf[rotations.length];
    for(int j = 0; j < rotations.length; j++) {
      studioQ[j] = new Quaternionf().setFromNormalized(rotations[j]);
    }
    final Quaternionf nativeQ = new Quaternionf();
    return (skin, mappings, model) -> {
      final float w = (float)Math.max(0.0, Math.min(1.0, weight.getAsDouble()));
      if(w <= 0f) return;
      for(final int j : order) {
        if(w >= 1f) {
          mappings[j].set(rotations[j]);
        } else {
          nativeQ.setFromNormalized(mappings[j]).slerp(studioQ[j], w);
          mappings[j].set(nativeQ);
        }
      }
    };
  }

  private static float[] readVec3(final JsonArray a) throws IOException {
    final float[] out = new float[3];
    for(int k = 0; k < 3; k++) {
      final float v = a.get(k).getAsFloat();
      if(!Float.isFinite(v)) {
        throw new IOException("Non-finite weapon vector value");
      }
      out[k] = v;
    }
    return out;
  }

  /**
   * Builds a {@link FieldPartyRigSkin.Corrector} that replaces {@code LeftArm}/{@code RightArm} subtrees with the
   * authored Pose Studio rotations whenever Kongol's native arm pose approaches the folded-arms configuration.
   */
  public FieldPartyRigSkin.Corrector foldedArmsCorrector(final FieldPartyRigSkin rig) {
    final float[][] refs = {FOLD_REF_LEFT_ARM, FOLD_REF_LEFT_FORE, FOLD_REF_RIGHT_ARM, FOLD_REF_RIGHT_FORE};
    return armsCorrector(rig, refs, false, BLEND_START_DEG, BLEND_FULL_DEG, null);
  }

  /**
   * Builds a {@link FieldPartyRigSkin.Corrector} that smoothly blends Meru's shoulders, arms, and fingers into the
   * authored Cut 381 hammer-hold pose as her native animation approaches that hold frame.
   */
  public FieldPartyRigSkin.Corrector meruHammerCorrector(final FieldPartyRigSkin rig, final float[] lastBlendOut) {
    final float[][] refs = {MERU_HAMMER_REF_LEFT_ARM, MERU_HAMMER_REF_LEFT_FORE, MERU_HAMMER_REF_RIGHT_ARM, MERU_HAMMER_REF_RIGHT_FORE};
    return armsCorrector(rig, refs, true, BLEND_START_DEG, MERU_BLEND_FULL_DEG, lastBlendOut);
  }

  /**
   * Builds a {@link FieldPartyRigSkin.Corrector} that smoothly blends armed Albert's shoulders, arms, and fingers into
   * the authored Cut 423 spear-idle pose while leaving walk (min 23.8 deg) and run (min 48.4 deg) native-driven.
   */
  public FieldPartyRigSkin.Corrector albertSpearCorrector(final FieldPartyRigSkin rig, final float[] lastBlendOut) {
    final float[][] refs = {ALBERT_SPEAR_REF_LEFT_ARM, ALBERT_SPEAR_REF_LEFT_FORE, ALBERT_SPEAR_REF_RIGHT_ARM, ALBERT_SPEAR_REF_RIGHT_FORE};
    return armsCorrector(rig, refs, true, ALBERT_BLEND_START_DEG, ALBERT_BLEND_FULL_DEG, lastBlendOut);
  }

  /**
   * Builds a {@link FieldPartyRigSkin.Corrector} that smoothly blends armed Miranda's shoulders, arms, and fingers into
   * the authored Cut 423 bow-drawn pose as her native animation approaches or leaves that pose.
   */
  public FieldPartyRigSkin.Corrector mirandaBowCorrector(final FieldPartyRigSkin rig, final float[] lastBlendOut) {
    final float[][] refs = {MIRANDA_BOW_REF_LEFT_ARM, MIRANDA_BOW_REF_LEFT_FORE, MIRANDA_BOW_REF_RIGHT_ARM, MIRANDA_BOW_REF_RIGHT_FORE};
    return armsCorrector(rig, refs, true, BLEND_START_DEG, MERU_BLEND_FULL_DEG, lastBlendOut);
  }

  /**
   * Precomputes the authored weapon's rotation and position relative to {@code handJointName} in HD Pose Studio space,
   * including studio grounding ({@code ground}) and {@code root_offset_m}.
   */
  public void enableHandRelativeWeapon(final FieldPartyRigSkin rig, final String handJointName) {
    if(this.weapon == null) {
      return;
    }
    final int hand = requireJoint(rig, handJointName);
    final int[] order = rig.jointOrder();
    final Matrix3f[] studioRot = this.localRotations(buildFrames(rig, order));
    for(final int j : order) {
      final int parent = rig.parentOf(j);
      if(parent >= 0) {
        studioRot[parent].mul(studioRot[j], studioRot[j]);
      }
    }
    final Vector3f[] studioPivots = new Vector3f[rig.joints()];
    final Vector3f[] studioPos = new Vector3f[rig.joints()];
    for(int j = 0; j < rig.joints(); j++) {
      studioPivots[j] = rig.pivotOf(j);
    }
    for(final int j : order) {
      final int parent = rig.parentOf(j);
      if(parent < 0) {
        studioPos[j] = new Vector3f(studioPivots[j]);
      } else {
        final Vector3f d = new Vector3f(studioPivots[j]).sub(studioPivots[parent]);
        studioRot[parent].transform(d);
        studioPos[j] = new Vector3f(studioPos[parent]).add(d);
      }
    }
    float shiftY = this.rootOffset.y;
    if(this.ground) {
      float restMinY = Float.POSITIVE_INFINITY;
      float posedMinY = Float.POSITIVE_INFINITY;
      final int vCount = rig.vertexCount();
      final Vector3f vStudio = new Vector3f();
      final Vector3f d = new Vector3f();
      for(int v = 0; v < vCount; v++) {
        vStudio.set(rig.sourceVertex(v));
        restMinY = Math.min(restMinY, vStudio.y);
        float py = 0f;
        for(int k = 0; k < 4; k++) {
          final float w = rig.weightOf(v, k);
          if(w == 0f) {
            continue;
          }
          final int j = rig.influenceOf(v, k);
          d.set(vStudio).sub(studioPivots[j]);
          studioRot[j].transform(d).add(studioPos[j]);
          py += w * d.y;
        }
        posedMinY = Math.min(posedMinY, py);
      }
      shiftY = restMinY - posedMinY;
    }
    final Vector3f handPosStudio = new Vector3f(studioPos[hand]).add(this.rootOffset.x, shiftY, this.rootOffset.z);
    final Matrix3f rWeaponStudio = eulerMatrix(this.weapon.euler()[0], this.weapon.euler()[1], this.weapon.euler()[2]);
    final Matrix3f flip = new Matrix3f().scaling(1f, -1f, -1f);
    this.weaponHandJoint = hand;
    this.weaponHandRelRot = new Matrix3f(studioRot[hand]).transpose().mul(rWeaponStudio).mul(flip);
    final Vector3f deltaStudio = new Vector3f(this.weapon.posM()[0], this.weapon.posM()[1], this.weapon.posM()[2]).sub(handPosStudio);
    this.weaponHandRelPosM = new Matrix3f(studioRot[hand]).transpose().transform(deltaStudio);
  }

  /**
   * Builds a {@link FieldPartyRigSkin.Corrector} that smoothly blends armed Kongol's full authored pose (hips, legs,
   * torso, arms, and fingers) into the Cut 581 axe-hold pose while leaving walk (min 28.2 deg) native-driven.
   */
  public FieldPartyRigSkin.Corrector kongol96AxeCorrector(final FieldPartyRigSkin rig, final float[] lastBlendOut) {
    return kongol96AxeCorrector(rig, null, null, null, lastBlendOut);
  }

  public FieldPartyRigSkin.Corrector kongol96AxeCorrector(
    final FieldPartyRigSkin rig,
    final PoseStudioFieldPose slot3Pose,
    final PoseStudioFieldPose[] activePoseOut,
    final float[] lastBlendOut
  ) {
    return kongol96AxeCorrector(rig, slot3Pose, null, activePoseOut, lastBlendOut);
  }

  /**
   * Builds a {@link FieldPartyRigSkin.Corrector} that smoothly blends armed Kongol's full authored pose (hips, legs,
   * torso, arms, and fingers) into the matching Cut 581 pose (slot 0, optional slot 3, or optional slot 8) while
   * leaving walk (min 28.2 deg) native-driven.
   */
  public FieldPartyRigSkin.Corrector kongol96AxeCorrector(
    final FieldPartyRigSkin rig,
    final PoseStudioFieldPose slot3Pose,
    final PoseStudioFieldPose slot8Pose,
    final PoseStudioFieldPose[] activePoseOut,
    final float[] lastBlendOut
  ) {
    final int[] order = rig.jointOrder();
    final List<PoseStudioFieldPose> poses = new ArrayList<>();
    final List<Matrix3f[][]> allRefs = new ArrayList<>(); // unused; flat below
    poses.add(this);
    if(slot3Pose != null) poses.add(slot3Pose);
    if(slot8Pose != null) poses.add(slot8Pose);

    final int count = poses.size();
    final Matrix3f[][] rotTable = new Matrix3f[count][];
    final Quaternionf[][] qTable = new Quaternionf[count][];
    final Matrix3f[][] refTable = new Matrix3f[count][];
    final float[] startDegTable = new float[count];
    final Matrix3f[] frames = buildFrames(rig, order);
    for(int idx = 0; idx < count; idx++) {
      final PoseStudioFieldPose p = poses.get(idx);
      final Matrix3f[] rots = p.localRotations(frames);
      for(final int j : order) {
        final int parent = rig.parentOf(j);
        if(parent >= 0) {
          rots[parent].mul(rots[j], rots[j]);
        } else {
          rots[j].rotateLocalX((float)Math.PI);
        }
      }
      final Quaternionf[] qs = new Quaternionf[rots.length];
      for(int j = 0; j < rots.length; j++) {
        qs[j] = new Quaternionf().setFromNormalized(rots[j]);
      }
      rotTable[idx] = rots;
      qTable[idx] = qs;
      if(p == this) {
        refTable[idx] = new Matrix3f[]{
          rowMajor(KONGOL96_AXE_REF_LEFT_ARM), rowMajor(KONGOL96_AXE_REF_LEFT_FORE),
          rowMajor(KONGOL96_AXE_REF_RIGHT_ARM), rowMajor(KONGOL96_AXE_REF_RIGHT_FORE)
        };
        startDegTable[idx] = ALBERT_BLEND_START_DEG;
      } else if(p == slot3Pose) {
        refTable[idx] = new Matrix3f[]{
          rowMajor(KONGOL96_SLOT3_REF_LEFT_ARM), rowMajor(KONGOL96_SLOT3_REF_LEFT_FORE),
          rowMajor(KONGOL96_SLOT3_REF_RIGHT_ARM), rowMajor(KONGOL96_SLOT3_REF_RIGHT_FORE)
        };
        startDegTable[idx] = KONGOL96_SLOT3_BLEND_START_DEG;
      } else {
        refTable[idx] = new Matrix3f[]{
          rowMajor(KONGOL96_SLOT8_REF_LEFT_ARM), rowMajor(KONGOL96_SLOT8_REF_LEFT_FORE),
          rowMajor(KONGOL96_SLOT8_REF_RIGHT_ARM), rowMajor(KONGOL96_SLOT8_REF_RIGHT_FORE)
        };
        startDegTable[idx] = KONGOL96_SLOT8_BLEND_START_DEG;
      }
    }

    final int spine2 = requireJoint(rig, "Spine2");
    final int[] checkJoints = {
      requireJoint(rig, "LeftArm"),
      requireJoint(rig, "LeftForeArm"),
      requireJoint(rig, "RightArm"),
      requireJoint(rig, "RightForeArm")
    };
    final Matrix3f spineT = new Matrix3f();
    final Matrix3f rel = new Matrix3f();
    final Matrix3f diff = new Matrix3f();
    final Quaternionf nativeQ = new Quaternionf();
    return (final FieldPartyRigSkin r, final Matrix3f[] mappings, final Model124 model) -> {
      mappings[spine2].transpose(spineT);
      int bestIdx = 0;
      float bestT = 0f;
      for(int idx = 0; idx < count; idx++) {
        final float w = blendWeight(mappings, checkJoints, refTable[idx], spineT, rel, diff, startDegTable[idx], ALBERT_BLEND_FULL_DEG);
        if(w > bestT) {
          bestT = w;
          bestIdx = idx;
        }
      }
      if(activePoseOut != null) {
        activePoseOut[0] = poses.get(bestIdx);
      }
      if(lastBlendOut != null) {
        lastBlendOut[0] = bestT;
      }
      if(bestT <= 0f) {
        return;
      }
      final Matrix3f[] targetRot = rotTable[bestIdx];
      final Quaternionf[] targetQ = qTable[bestIdx];
      for(final int j : order) {
        if(bestT >= 1f - 1e-6f) {
          mappings[j].set(targetRot[j]);
        } else {
          nativeQ.setFromNormalized(mappings[j]).slerp(targetQ[j], bestT);
          mappings[j].set(nativeQ);
        }
      }
    };
  }

  private static float blendWeight(
    final Matrix3f[] mappings,
    final int[] checkJoints,
    final Matrix3f[] checkRefs,
    final Matrix3f spineT,
    final Matrix3f rel,
    final Matrix3f diff,
    final float blendStartDeg,
    final float blendFullDeg
  ) {
    float maxDeg = 0f;
    for(int k = 0; k < checkJoints.length; k++) {
      spineT.mul(mappings[checkJoints[k]], rel);
      checkRefs[k].transpose(diff).mul(rel);
      final float cos = Math.max(-1f, Math.min(1f, (diff.m00() + diff.m11() + diff.m22() - 1f) * 0.5f));
      final float deg = (float)Math.toDegrees(Math.acos(cos));
      if(deg > maxDeg) {
        maxDeg = deg;
      }
    }
    if(maxDeg >= blendStartDeg) {
      return 0f;
    }
    final float u = Math.max(0f, Math.min(1f, (blendStartDeg - maxDeg) / (blendStartDeg - blendFullDeg)));
    return u * u * (3f - 2f * u);
  }

  private FieldPartyRigSkin.Corrector armsCorrector(
    final FieldPartyRigSkin rig,
    final float[][] refArrays,
    final boolean includeShoulders,
    final float blendStartDeg,
    final float blendFullDeg,
    final float[] lastBlendOut
  ) {
    final int joints = rig.joints();
    final int[] order = rig.jointOrder();
    final Matrix3f[] targetLocal = this.localRotations(buildFrames(rig, order));

    final int spine2 = requireJoint(rig, "Spine2");
    final int leftRoot = requireJoint(rig, includeShoulders ? "LeftShoulder" : "LeftArm");
    final int rightRoot = requireJoint(rig, includeShoulders ? "RightShoulder" : "RightArm");
    final int leftArm = requireJoint(rig, "LeftArm");
    final int leftFore = requireJoint(rig, "LeftForeArm");
    final int rightArm = requireJoint(rig, "RightArm");
    final int rightFore = requireJoint(rig, "RightForeArm");

    final int[] checkJoints = {leftArm, leftFore, rightArm, rightFore};
    final Matrix3f[] checkRefs = {
      rowMajor(refArrays[0]),
      rowMajor(refArrays[1]),
      rowMajor(refArrays[2]),
      rowMajor(refArrays[3])
    };

    // Topological list of joints in Left/Right arm subtrees (every child follows its parent).
    final boolean[] inArms = new boolean[joints];
    final List<Integer> armOrderList = new ArrayList<>();
    for(final int j : order) {
      if(j == leftRoot || j == rightRoot || (rig.parentOf(j) >= 0 && inArms[rig.parentOf(j)])) {
        inArms[j] = true;
        armOrderList.add(j);
      }
    }
    final int[] armOrder = armOrderList.stream().mapToInt(Integer::intValue).toArray();

    final Matrix3f spineT = new Matrix3f();
    final Matrix3f rel = new Matrix3f();
    final Matrix3f diff = new Matrix3f();
    final Matrix3f[] origRel = new Matrix3f[joints];
    for(final int j : armOrder) {
      origRel[j] = new Matrix3f();
    }
    final Quaternionf qNative = new Quaternionf();
    final Quaternionf qTarget = new Quaternionf();
    final Matrix3f blended = new Matrix3f();

    return (final FieldPartyRigSkin r, final Matrix3f[] mappings, final Model124 model) -> {
      mappings[spine2].transpose(spineT);
      float maxDeg = 0f;
      for(int k = 0; k < checkJoints.length; k++) {
        spineT.mul(mappings[checkJoints[k]], rel);
        checkRefs[k].transpose(diff).mul(rel);
        final float cos = Math.max(-1f, Math.min(1f, (diff.m00() + diff.m11() + diff.m22() - 1f) * 0.5f));
        final float deg = (float)Math.toDegrees(Math.acos(cos));
        if(deg > maxDeg) {
          maxDeg = deg;
        }
      }
      if(maxDeg >= blendStartDeg) {
        if(lastBlendOut != null) {
          lastBlendOut[0] = 0f;
        }
        return;
      }
      final float u = Math.max(0f, Math.min(1f, (blendStartDeg - maxDeg) / (blendStartDeg - blendFullDeg)));
      final float t = u * u * (3f - 2f * u);
      if(lastBlendOut != null) {
        lastBlendOut[0] = t;
      }

      // Snapshot original parent->child rotations before mutating mappings.
      for(final int j : armOrder) {
        final int p = r.parentOf(j);
        mappings[p].transpose(origRel[j]).mul(mappings[j]);
      }
      for(final int j : armOrder) {
        final int p = r.parentOf(j);
        if(t >= 1f - 1e-6f) {
          mappings[p].mul(targetLocal[j], mappings[j]);
        } else {
          qNative.setFromNormalized(origRel[j]);
          qTarget.setFromNormalized(targetLocal[j]);
          qNative.slerp(qTarget, t);
          blended.set(qNative);
          mappings[p].mul(blended, mappings[j]);
        }
      }
    };
  }

  /** Exact match to {@code StudioRig.buildFrames}: Y toward primary child, X nearest model left-right, Z = X x Y. */
  static Matrix3f[] buildFrames(final FieldPartyRigSkin rig, final int[] order) {
    final int joints = rig.joints();
    @SuppressWarnings("unchecked")
    final List<Integer>[] children = new List[joints];
    for(int j = 0; j < joints; j++) {
      children[j] = new ArrayList<>();
    }
    for(int j = 0; j < joints; j++) {
      final int p = rig.parentOf(j);
      if(p >= 0) {
        children[p].add(j);
      }
    }
    final Vector3f[] pivots = new Vector3f[joints];
    for(int j = 0; j < joints; j++) {
      pivots[j] = rig.pivotOf(j);
    }

    final Vector3f[] dir = new Vector3f[joints];
    final Matrix3f[] frames = new Matrix3f[joints];
    for(final int j : order) {
      final int parent = rig.parentOf(j);
      final Vector3f parentDir = parent < 0 ? new Vector3f(0, 1, 0) : dir[parent];
      Vector3f best = null;
      float bestDot = -2f;
      for(final int c : children[j]) {
        if("neutral_bone".equals(rig.jointName(c))) {
          continue;
        }
        final Vector3f d = new Vector3f(pivots[c]).sub(pivots[j]);
        if(d.lengthSquared() < 1e-12f) {
          continue;
        }
        d.normalize();
        final float dot = d.dot(parentDir);
        if(dot > bestDot) {
          bestDot = dot;
          best = d;
        }
      }
      if(best == null && parent >= 0) {
        final Vector3f d = new Vector3f(pivots[j]).sub(pivots[parent]);
        best = d.lengthSquared() < 1e-12f ? new Vector3f(parentDir) : d.normalize();
      }
      dir[j] = best != null ? best : new Vector3f(parentDir);
      final Vector3f y = dir[j];
      Vector3f reference = new Vector3f(1, 0, 0);
      if(Math.abs(y.dot(reference)) > 0.85f) {
        reference = new Vector3f(0, 0, 1);
      }
      final Vector3f x = new Vector3f(reference).fma(-reference.dot(y), y).normalize();
      final Vector3f z = new Vector3f(x).cross(y).normalize();
      final Matrix3f b = new Matrix3f();
      b.setColumn(0, x);
      b.setColumn(1, y);
      b.setColumn(2, z);
      frames[j] = b;
    }
    return frames;
  }

  static Matrix3f eulerMatrix(final float xDeg, final float yDeg, final float zDeg) {
    final Matrix3f rx = new Matrix3f().rotationX((float)Math.toRadians(xDeg));
    final Matrix3f ry = new Matrix3f().rotationY((float)Math.toRadians(yDeg));
    final Matrix3f rz = new Matrix3f().rotationZ((float)Math.toRadians(zDeg));
    return rx.mul(ry).mul(rz);
  }

  private static Matrix3f rowMajor(final float[] m) {
    final Matrix3f out = new Matrix3f();
    for(int r = 0; r < 3; r++) {
      for(int c = 0; c < 3; c++) {
        out.set(c, r, m[r * 3 + c]);
      }
    }
    return out;
  }

  private static int requireJoint(final FieldPartyRigSkin rig, final String name) {
    final int j = rig.jointIndex(name);
    if(j < 0) {
      throw new IllegalArgumentException("Required joint missing from rig: " + name);
    }
    return j;
  }

  /**
   * Opt-in engine replay for {@code hd-pose-studio-correction} v1 ({@code *.animcorr.json}).
   * Evaluates multi-keyframe corrective poses, blend ranges, easing, root offsets, and grounding.
   */
  public static FieldPartyRigSkin.Corrector loadAnimationCorrection(final Path animCorrFile, final FieldPartyRigSkin rig, final String expectedSourceSha) throws IOException {
    final FieldAnimationCorrection corr = FieldAnimationCorrection.load(animCorrFile, rig, expectedSourceSha);
    return (skin, mappings, model) -> corr.evaluate(FieldAnimationCorrection.keyPosForModel(model), skin, mappings);
  }
}
