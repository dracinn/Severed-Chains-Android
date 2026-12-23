package legend.game.posestudio;

import org.joml.Matrix3d;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Hermetic unit tests for {@link StudioCharacterCalibration} 12B.1-5 true-native-frame derivation:
 * rotated battle Torso/Hips recovery, forearm-inherited Hands, toe-oriented Feet, degeneracy fallbacks,
 * and strict field-mode invariance.
 */
class TrueNativeFrameCalibrationUnitTest {
  private static final String[] JOINTS = {
    "Hips", "Spine1", "Neck",
    "LeftArm", "LeftForeArm", "LeftHand",
    "RightArm", "RightForeArm", "RightHand",
    "LeftUpLeg", "LeftLeg", "LeftFoot",
    "RightUpLeg", "RightLeg", "RightFoot"
  };
  private static final int[] PARENTS = {-1, 0, 1, 1, 3, 4, 1, 6, 7, 0, 9, 10, 0, 12, 13};
  private static final double[][] PIVOTS = {
    {0.00, 0.90, 0.00}, {0.00, 1.25, 0.00}, {0.00, 1.50, 0.00},
    {0.18, 1.40, 0.00}, {0.36, 1.22, 0.00}, {0.52, 1.06, 0.00},
    {-0.18, 1.40, 0.00}, {-0.36, 1.22, 0.00}, {-0.52, 1.06, 0.00},
    {0.10, 0.88, 0.00}, {0.10, 0.48, 0.00}, {0.10, 0.08, 0.00},
    {-0.10, 0.88, 0.00}, {-0.10, 0.48, 0.00}, {-0.10, 0.08, 0.00}
  };

  private static StudioCharacterGlb.Model syntheticHumanoid() {
    final StudioCharacterGlb.Model m = new StudioCharacterGlb.Model();
    m.fileName = "synthetic.glb";
    m.sha256 = "0".repeat(64);
    m.jointCount = JOINTS.length;
    m.jointNames = JOINTS.clone();
    m.parents = PARENTS.clone();
    m.roots = new int[] {0};
    m.pivots = new double[JOINTS.length][3];
    for(int j = 0; j < JOINTS.length; j++) {
      m.pivots[j] = PIVOTS[j].clone();
    }
    m.weightedVertices = new int[JOINTS.length];
    m.weightedVertices[11] = 1;
    m.weightedVertices[14] = 1;
    m.weightedVertices[2] = 1;
    m.weightedVertices[0] = 1;
    m.vertexCount = 4;
    m.triangleCount = 2;
    m.positions = new float[] {
      -0.1f, 0.0f, 0.0f,
      0.1f, 0.0f, 0.0f,
      0.0f, 1.7f, 0.0f,
      0.0f, 0.9f, 0.1f
    };
    m.joints = new int[] {
      11, 0, 0, 0,
      14, 0, 0, 0,
      2, 0, 0, 0,
      0, 0, 0, 0
    };
    m.weights = new float[] {
      1f, 0f, 0f, 0f,
      1f, 0f, 0f, 0f,
      1f, 0f, 0f, 0f,
      1f, 0f, 0f, 0f
    };
    return m;
  }

  private static short[] encodeRot(final int rxDeg, final int ryDeg, final int rzDeg, final double[] tr) {
    return new short[] {
      (short)Math.round(rxDeg * 4096.0 / 360.0),
      (short)Math.round(ryDeg * 4096.0 / 360.0),
      (short)Math.round(rzDeg * 4096.0 / 360.0),
      (short)Math.round(tr[0]),
      (short)Math.round(tr[1]),
      (short)Math.round(tr[2])
    };
  }

  private static double[] mat3dToArray(final Matrix3d m) {
    return new double[] {
      m.m00, m.m10, m.m20,
      m.m01, m.m11, m.m21,
      m.m02, m.m12, m.m22
    };
  }

  private static double[][] rotatedFootVerts(final double targetYawDeg, final double[] rotPart0) {
    final double yawRad = Math.toRadians(targetYawDeg);
    // Desired world forward: (-sin(yaw), 0, -cos(yaw))
    final Vector3d fwd = new Vector3d(-Math.sin(yawRad), 0, -Math.cos(yawRad));
    final Vector3d side = new Vector3d(Math.cos(yawRad), 0, -Math.sin(yawRad));
    final double[] rotT = Mat3.transpose(rotPart0);
    final double[][] world = {
      {fwd.x * 80 + side.x * 10, 0, fwd.z * 80 + side.z * 10},
      {fwd.x * 80 - side.x * 10, 0, fwd.z * 80 - side.z * 10},
      {fwd.x * 20 + side.x * 10, 0, fwd.z * 20 + side.z * 10},
      {fwd.x * 20 - side.x * 10, 0, fwd.z * 20 - side.z * 10},
      {-fwd.x * 5, 0, -fwd.z * 5}
    };
    final double[][] local = new double[world.length][];
    for(int i = 0; i < world.length; i++) {
      local[i] = Mat3.mulVec(rotT, world[i]);
    }
    return local;
  }

  @Test
  void recoversRotatedBattleStanceAndPreservesFieldInvariance(@TempDir final Path tmp) {
    final StudioCharacterGlb.Model m = syntheticHumanoid();
    final StudioCharacterMapper.Mapping map = StudioCharacterMapper.map(m, new StudioCharacterMapper.Resolutions());
    assertTrue(map.accepted(), map.issues.toString());

    // Role indices: 0=LFA, 1=RFA, 2=Torso, 3=LFoot, 4=RFoot, 5=LHand, 6=RHand, 7=Neck, 8=Hips, 9=LLeg, 10=RLeg, 11=LArm, 12=RArm, 13=LUpLeg, 14=RUpLeg
    final int[] roleParts = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14};
    final StudioNativeProfiles.Profile battleProfile = new StudioNativeProfiles.Profile(
      "synthetic-battle", "Synthetic Battle", 0, "synthetic", "a".repeat(64), "b".repeat(64), 15, roleParts, 8,
      5, 6, "left_first", "test", List.of(), new StudioNativeProfiles.Weapon("none", new int[0], "right", List.of()), "c".repeat(64));

    // Build clip 0 key 0 (+65 deg chest yaw, +40 deg hip yaw) and clip 1 key 0 (0 deg run yaw)
    final double chestYaw0 = 65.0;
    final double hipYaw0 = 40.0;
    final short[][][] poses = new short[2][15][];
    final double[][] keyYaws = {{chestYaw0, hipYaw0}, {0.0, 0.0}};
    final double[][] expectedSh = new double[2][];
    final double[][] expectedHp = new double[2][];
    for(int k = 0; k < 2; k++) {
      final int ryChest = (int)Math.round(keyYaws[k][0]);
      final int ryHip = (int)Math.round(keyYaws[k][1]);
      final double[] torsoBase = {0, -1200, 0};
      final double[] hipsBase = {0, -900, 0};
      poses[k][2] = encodeRot(20, ryChest, -10, torsoBase); // Torso
      poses[k][8] = encodeRot(-15, ryHip, 5, hipsBase);      // Hips
      final double[] rTk = StudioNativeReference.rotation(poses[k][2][0], poses[k][2][1], poses[k][2][2]);
      final double[] rHk = StudioNativeReference.rotation(poses[k][8][0], poses[k][8][1], poses[k][8][2]);
      final double[] shL = Mat3.add(torsoBase, Mat3.mulVec(rTk, new double[] {150, -200, 0}));
      final double[] shR = Mat3.add(torsoBase, Mat3.mulVec(rTk, new double[] {-150, -200, 0}));
      final double[] hpL = Mat3.add(hipsBase, Mat3.mulVec(rHk, new double[] {90, 20, 0}));
      final double[] hpR = Mat3.add(hipsBase, Mat3.mulVec(rHk, new double[] {-90, 20, 0}));
      expectedSh[k] = Mat3.normalized(Mat3.sub(shL, shR));
      expectedHp[k] = Mat3.normalized(Mat3.sub(hpL, hpR));

      poses[k][7] = encodeRot(5, -25, 0, new double[] {0, -1550, 0});        // Neck/Head
      poses[k][11] = encodeRot(0, ryChest, 0, shL);
      poses[k][12] = encodeRot(0, ryChest, 0, shR);
      poses[k][0] = encodeRot(25, ryChest, 0, new double[] {shL[0], -1120, shL[2]});
      poses[k][1] = encodeRot(-25, ryChest, 0, new double[] {shR[0], -1120, shR[2]});
      poses[k][5] = encodeRot(45, ryChest + 20, -15, new double[] {shL[0], -880, shL[2]});
      poses[k][6] = encodeRot(-60, ryChest - 35, 25, new double[] {shR[0], -880, shR[2]});
      poses[k][13] = encodeRot(0, ryHip, 0, hpL);
      poses[k][14] = encodeRot(0, ryHip, 0, hpR);
      poses[k][9] = encodeRot(0, ryHip, 0, new double[] {hpL[0], -480, hpL[2]});
      poses[k][10] = encodeRot(0, ryHip, 0, new double[] {hpR[0], -480, hpR[2]});
      poses[k][3] = encodeRot(0, 20, 0, new double[] {hpL[0], -80, hpL[2]});
      poses[k][4] = encodeRot(0, 75, 0, new double[] {hpR[0], -80, hpR[2]});
    }

    final double[][][] verts = new double[15][][];
    for(int p = 0; p < 15; p++) {
      verts[p] = new double[][] {{0, 0, 0}, {0, -100, 0}, {0, -1700, 0}};
    }
    final double[] rLFoot0 = StudioNativeReference.rotation(poses[0][3][0], poses[0][3][1], poses[0][3][2]);
    final double[] rRFoot0 = StudioNativeReference.rotation(poses[0][4][0], poses[0][4][1], poses[0][4][2]);
    verts[3] = rotatedFootVerts(20.0, rLFoot0);
    verts[4] = rotatedFootVerts(75.0, rRFoot0);

    final StudioNativeReference.NativeClip clip = new StudioNativeReference.NativeClip();
    clip.name = "combat/0";
    clip.partCount = 15;
    clip.totalFrames = 4;
    clip.poses = poses;

    final StudioNativeReference.Spec spec = new StudioNativeReference.Spec("synthetic-battle", "default", new int[] {2, 3, 4}, List.of("0"), "unit");
    final StudioNativeReference ref = StudioNativeReference.forTest(battleProfile, spec, tmp, verts, "a".repeat(64), "b".repeat(64));
    ref.calibrationClips.add(clip);

    final var res = StudioCharacterCalibration.calibrate(m, map, battleProfile, ref, StudioCharacterCalibration.Options.preserve());
    assertTrue(res.ok(), res.issues.toString());
    assertEquals("12B.1-8", StudioCharacterCalibration.VERSION);
    assertEquals("true_native_battle_v1", res.bind.getAsJsonObject("calibration").get("frame_mode").getAsString());

    // Check Torso world lateral at k0 and k1 aligns to native shoulder line (+65 deg, then 0 deg)
    final double[] modelLat = StudioCharacterCalibration.modelAxes(m, map)[0];
    final int iTorso = 1, iHips = 0, iRFA = 7, iRH = 8, iLFoot = 11, iRFoot = 14;
    for(int k = 0; k < 2; k++) {
      final double[] rT = StudioNativeReference.rotation(poses[k][2][0], poses[k][2][1], poses[k][2][2]);
      final double[] latT = Mat3.mulVec(Mat3.mul(rT, res.bases[iTorso]), modelLat);
      assertTrue(Mat3.dot(latT, expectedSh[k]) > 0.9999, "Torso shoulder vector at key " + k);
      final double yawT = Math.toDegrees(Math.atan2(-latT[2], latT[0]));
      final double expYawT = Math.toDegrees(Math.atan2(-expectedSh[k][2], expectedSh[k][0]));
      assertEquals(expYawT, yawT, 0.25, "Torso shoulder yaw at key " + k);

      final double[] rH = StudioNativeReference.rotation(poses[k][8][0], poses[k][8][1], poses[k][8][2]);
      final double[] latH = Mat3.mulVec(Mat3.mul(rH, res.bases[iHips]), modelLat);
      assertTrue(Mat3.dot(latH, expectedHp[k]) > 0.9999, "Hips thigh vector at key " + k);
      final double yawH = Math.toDegrees(Math.atan2(-latH[2], latH[0]));
      final double expYawH = Math.toDegrees(Math.atan2(-expectedHp[k][2], expectedHp[k][0]));
      assertEquals(expYawH, yawH, 0.25, "Hips thigh yaw at key " + k);
    }

    // Check ForeArm -> Hand continuity at k0 is 0.0 deg
    final double[] rFA0 = StudioNativeReference.rotation(poses[0][1][0], poses[0][1][1], poses[0][1][2]);
    final double[] rHa0 = StudioNativeReference.rotation(poses[0][6][0], poses[0][6][1], poses[0][6][2]);
    final double[] mFA0 = Mat3.mul(rFA0, res.bases[iRFA]);
    final double[] mHa0 = Mat3.mul(rHa0, res.bases[iRH]);
    final double[] relHand = Mat3.mul(Mat3.transpose(mFA0), mHa0);
    final double wristDeg0 = Math.toDegrees(Math.acos(Math.max(-1.0, Math.min(1.0, (relHand[0] + relHand[4] + relHand[8] - 1.0) * 0.5))));
    assertEquals(0.0, wristDeg0, 1e-4, "Hand must inherit calibrated ForeArm at k0");

    // Check Foot forward axes recover +20 deg (L) and +75 deg (R)
    final double[] modelFwd = StudioCharacterCalibration.modelAxes(m, map)[2];
    final double[] fwdLFoot = Mat3.mulVec(Mat3.mul(rLFoot0, res.bases[iLFoot]), modelFwd);
    final double[] fwdRFoot = Mat3.mulVec(Mat3.mul(rRFoot0, res.bases[iRFoot]), modelFwd);
    assertEquals(20.0, Math.toDegrees(Math.atan2(-fwdLFoot[0], -fwdLFoot[2])), 0.25);
    assertEquals(75.0, Math.toDegrees(Math.atan2(-fwdRFoot[0], -fwdRFoot[2])), 0.25);

    // Check Neck stays straight ahead (-Z) at k0
    final double[] rNeck0 = StudioNativeReference.rotation(poses[0][7][0], poses[0][7][1], poses[0][7][2]);
    final double[] fwdNeck = Mat3.mulVec(Mat3.mul(rNeck0, res.bases[2]), modelFwd);
    assertEquals(0.0, Math.toDegrees(Math.atan2(-fwdNeck[0], -fwdNeck[2])), 0.1);

    // Check degeneracy fallback (isotropic foot + collapsed shoulder/hip positions) never throws or produces NaN
    verts[3] = new double[][] {{10, 0, 10}, {-10, 0, -10}, {10, 0, -10}, {-10, 0, 10}};
    for(int k = 0; k < 2; k++) {
      poses[k][11][3] = 0; poses[k][12][3] = 0;
      poses[k][11][5] = 0; poses[k][12][5] = 0;
    }
    final var fallbackRes = StudioCharacterCalibration.calibrate(m, map, battleProfile, ref, StudioCharacterCalibration.Options.preserve());
    assertTrue(fallbackRes.ok(), fallbackRes.issues.toString());
    for(final double[] b : fallbackRes.bases) {
      for(final double v : b) assertTrue(Double.isFinite(v));
      assertEquals(1.0, Mat3.det(b), 1e-6);
    }

    // Check field profile preserves 12B.1-4 invariance (no frame_mode)
    final StudioNativeProfiles.Profile fieldProfile = StudioNativeProfiles.byId("dart-native");
    assertNotNull(fieldProfile);
    assertTrue(StudioNativeProfiles.isField(fieldProfile));
    final StudioNativeProfiles.Profile fieldSpy = new StudioNativeProfiles.Profile(
      fieldProfile.id(), fieldProfile.displayName(), fieldProfile.charId(), fieldProfile.nativeFile(),
      "a".repeat(64), "b".repeat(64), 15, roleParts, 8, 5, 6, "left_first", "test",
      List.of(), new StudioNativeProfiles.Weapon("none", new int[0], "right", List.of()), "c".repeat(64));
    final var fieldSpec = new StudioNativeReference.Spec(fieldProfile.id(), "default", new int[] {2, 3, 4}, List.of("0"), "725");
    final StudioNativeReference fieldRef = StudioNativeReference.forTest(fieldSpy, fieldSpec, tmp, verts, "a".repeat(64), "b".repeat(64));
    fieldRef.calibrationClips.add(clip);
    final var fieldRes = StudioCharacterCalibration.calibrate(m, map, fieldSpy, fieldRef, StudioCharacterCalibration.Options.preserve());
    assertTrue(fieldRes.ok(), fieldRes.issues.toString());
    assertFalse(fieldRes.bind.getAsJsonObject("calibration").has("frame_mode"), "Field calibration must not enable battle frame_mode");
  }
}
