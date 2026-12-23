package legend.game.posestudio;

import org.joml.Quaterniond;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Hermetic Stage 2 unit tests for StudioAutoFix fail-closed gates, strength solver, and apply guard. */
class StudioAutoFixUnitTest {

  private static StudioAnimDiagnostics.Result cleanResult(final String fp) {
    final var r = new StudioAnimDiagnostics.Result();
    r.complete = true;
    r.analysisFingerprint = fp;
    r.shadow = new ShadowReport();
    r.shadow.coverage.add("REPLAY_EVALUATED");
    return r;
  }

  @Test
  void shadowGatesFailClosedOnEveryDisallowedState() {
    assertNull(StudioAutoFix.checkShadowGates(cleanResult("fp-1"), "fp-1"));
    assertNull(StudioAutoFix.checkShadowGates(cleanResult("fp-1"), null));

    final var noShadow = cleanResult("fp-1");
    noShadow.shadow = null;
    assertNotNull(StudioAutoFix.checkShadowGates(noShadow, "fp-1"));

    final var blankFp = cleanResult("  ");
    assertNotNull(StudioAutoFix.checkShadowGates(blankFp, null));

    final var mismatchFp = cleanResult("fp-2");
    assertNotNull(StudioAutoFix.checkShadowGates(mismatchFp, "fp-1"));

    for(final String flag : List.of("PROJECT_ONLY", "SHADOW_FAILED", "JOINT_CAPS_UNMODELED", "FOOT_PLANT_UNMODELED")) {
      final var r = cleanResult("fp-1");
      r.shadow.coverage.add(flag);
      final String reason = StudioAutoFix.checkShadowGates(r, "fp-1");
      assertNotNull(reason, "Must refuse " + flag);
      assertTrue(reason.contains(flag), reason);
    }

    final var dropped = cleanResult("fp-1");
    dropped.shadow.droppedChannels.add("ground");
    final String dropReason = StudioAutoFix.checkShadowGates(dropped, "fp-1");
    assertNotNull(dropReason);
    assertTrue(dropReason.contains("ground"), dropReason);
  }

  @Test
  void attenuatedStrengthSolverRefusesUnrepresentableTurnsAndNeverForcesFullStrength() {
    final Quaterniond qNat = new Quaterniond().identity();
    // 60 deg turn at weight 0.5 requires 120 deg authored -> representable (<= 170 deg).
    final Quaterniond qTargetOk = new Quaterniond().rotateX(StrictMath.toRadians(60.0));
    final Quaterniond qAuthOk = StudioAutoFix.solveAuthoredForWeight(qNat, qTargetOk, 0.5f);
    assertNotNull(qAuthOk);
    final Quaterniond evalOk = new Quaterniond(qNat).slerp(qAuthOk, 0.5).normalize();
    final double dot = Math.min(1.0, Math.abs(evalOk.x * qTargetOk.x + evalOk.y * qTargetOk.y + evalOk.z * qTargetOk.z + evalOk.w * qTargetOk.w));
    assertTrue(StrictMath.toDegrees(2.0 * StrictMath.acos(dot)) < 1e-4);

    // 60 deg turn at weight 0.25 requires 240 deg authored (> 170 deg) -> must refuse (return null).
    assertNull(StudioAutoFix.solveAuthoredForWeight(qNat, qTargetOk, 0.25f));
    // Zero weight -> must refuse.
    assertNull(StudioAutoFix.solveAuthoredForWeight(qNat, qTargetOk, 0f));
  }

  @Test
  void onlyAnActiveBetweenFrameKeyUsedByTheSampleIsReported() {
    final var layer = new StudioCorrectionLayer();
    final var pose = new StudioPose(2);
    final var start = new StudioCorrectionLayer.CorrectiveKeyframe(0f, pose, 2);
    final var between = new StudioCorrectionLayer.CorrectiveKeyframe(2.25f, pose, 2);
    final var end = new StudioCorrectionLayer.CorrectiveKeyframe(4f, pose, 2);
    start.activeJoints[0] = end.activeJoints[0] = between.activeJoints[0] = true;
    layer.keyframes.addAll(List.of(start, between, end));

    assertTrue(layer.jointUsesBetweenFrameKey(2f, 0));
    assertTrue(layer.jointUsesBetweenFrameKey(3f, 0));
    assertFalse(layer.jointUsesBetweenFrameKey(2f, 1));
    assertFalse(layer.jointUsesBetweenFrameKey(0f, 0));
    assertFalse(layer.jointUsesBetweenFrameKey(4f, 0));
    layer.holdPose = true;
    assertFalse(layer.jointUsesBetweenFrameKey(2f, 0));
    assertTrue(layer.jointUsesBetweenFrameKey(3f, 0));
  }

  @Test
  void applyPlanRefusesInterveningManualEdits() {
    final var pose = new StudioPose(2);
    final var live = new StudioCorrectionLayer();
    final var kf = new StudioCorrectionLayer.CorrectiveKeyframe(1f, pose, 2);
    kf.activeJoints[0] = true;
    kf.pose.euler[0] = new float[]{10f, 0f, 0f};
    live.keyframes.add(kf);
    final String beforeId = AnalysisFingerprint.layer(live);

    final var proposed = live.copy();
    proposed.keyframes.getFirst().pose.euler[0] = new float[]{0f, 0f, 0f};
    final var res = cleanResult("fp-1");
    final var edit = new StudioAutoFix.KeyEdit(1f, "Hips", 0, "ROTATION_SPIKE", "SLERP",
      new float[]{10f, 0f, 0f}, new float[]{0f, 0f, 0f}, false);
    final var plan = new StudioAutoFix.AutoFixPlan("hash", beforeId, "fp-1", null,
      List.of(edit), List.of(), proposed, res, res, true);

    // Simulate an intervening manual edit before Apply is clicked.
    live.keyframes.getFirst().pose.euler[0][1] = 5f;
    assertFalse(StudioAutoFix.applyPlan(live, plan), "Must refuse to overwrite intervening manual edit");
    assertEquals(5f, live.keyframes.getFirst().pose.euler[0][1], 1e-6f);

    // Revert the intervening edit -> Apply succeeds.
    live.keyframes.getFirst().pose.euler[0][1] = 0f;
    assertTrue(StudioAutoFix.applyPlan(live, plan));
    assertEquals(0f, live.keyframes.getFirst().pose.euler[0][0], 1e-6f);
  }

  @Test
  void verifiedBodyJointAllowlistCoversExactlyFifteenParityJoints() {
    assertEquals(15, StudioAutoFix.VERIFIED_BODY_JOINTS.size());
    assertTrue(StudioAutoFix.VERIFIED_BODY_JOINTS.containsAll(List.of(
      "Hips", "Spine", "Spine1",
      "LeftArm", "RightArm", "LeftForeArm", "RightForeArm", "LeftHand", "RightHand",
      "LeftUpLeg", "RightUpLeg", "LeftLeg", "RightLeg", "LeftFoot", "RightFoot"
    )));
  }

  @Test
  void invarianceCheckRejectsUnexpectedWeaponAndSubframeShifts() {
    final String[] joints = {"Hips", "RightArm"};
    final StudioAnimDiagnostics.PoseSource base = new StudioAnimDiagnostics.PoseSource() {
      public String mode() { return "battle-replay"; }
      public String layerIdentity() { return "base"; }
      public int keyCount() { return 3; }
      public float fps() { return 15f; }
      public void sample(float key, StudioPose out) {
        out.euler[0] = new float[]{0, 0, 0};
        out.euler[1] = new float[]{0, 0, 0};
        out.rootOffset = new float[]{0, 0, 0};
        out.ground = false;
        out.weaponVisible = true;
        out.weaponPos = new float[]{0.1f, 0.2f, 0.3f};
        out.weaponEuler = new float[]{0, 0, 0};
      }
    };
    // Identical source passes.
    assertNull(StudioAutoFix.checkInvariance(joints, base, base, List.of()));

    // Subframe-only joint shift at key=0.25 must be caught and rejected (M3).
    final StudioAnimDiagnostics.PoseSource subframeShift = new StudioAnimDiagnostics.PoseSource() {
      public String mode() { return "battle-replay"; }
      public String layerIdentity() { return "sub"; }
      public int keyCount() { return 3; }
      public float fps() { return 15f; }
      public void sample(float key, StudioPose out) {
        base.sample(key, out);
        if(Math.abs(key - 0.25f) < 1e-4f) out.euler[1][0] = 5f;
      }
    };
    final String subErr = StudioAutoFix.checkInvariance(joints, base, subframeShift, List.of());
    assertNotNull(subErr);
    assertTrue(subErr.contains("RightArm") && subErr.contains("0.25"), subErr);

    // Weapon position shift at key=1.5 must be caught and rejected (M3).
    final StudioAnimDiagnostics.PoseSource weaponPosShift = new StudioAnimDiagnostics.PoseSource() {
      public String mode() { return "battle-replay"; }
      public String layerIdentity() { return "wpos"; }
      public int keyCount() { return 3; }
      public float fps() { return 15f; }
      public void sample(float key, StudioPose out) {
        base.sample(key, out);
        if(Math.abs(key - 1.5f) < 1e-4f) out.weaponPos[0] += 0.01f;
      }
    };
    final String wPosErr = StudioAutoFix.checkInvariance(joints, base, weaponPosShift, List.of());
    assertNotNull(wPosErr);
    assertTrue(wPosErr.contains("Weapon position"), wPosErr);

    // Weapon visibility flip must be caught and rejected (M3).
    final StudioAnimDiagnostics.PoseSource weaponVisShift = new StudioAnimDiagnostics.PoseSource() {
      public String mode() { return "battle-replay"; }
      public String layerIdentity() { return "wvis"; }
      public int keyCount() { return 3; }
      public float fps() { return 15f; }
      public void sample(float key, StudioPose out) {
        base.sample(key, out);
        if(Math.abs(key - 1.0f) < 1e-4f) out.weaponVisible = false;
      }
    };
    final String wVisErr = StudioAutoFix.checkInvariance(joints, base, weaponVisShift, List.of());
    assertNotNull(wVisErr);
    assertTrue(wVisErr.contains("Weapon visibility"), wVisErr);

    // A weapon value that becomes non-finite after the fix is rejected, not skipped (Stage 2 follow-up).
    final StudioAnimDiagnostics.PoseSource weaponPosNaN = new StudioAnimDiagnostics.PoseSource() {
      public String mode() { return "battle-replay"; }
      public String layerIdentity() { return "wnan"; }
      public int keyCount() { return 3; }
      public float fps() { return 15f; }
      public void sample(float key, StudioPose out) {
        base.sample(key, out);
        if(Math.abs(key - 0.5f) < 1e-4f) out.weaponPos[1] = Float.NaN;
      }
    };
    final String wNanErr = StudioAutoFix.checkInvariance(joints, base, weaponPosNaN, List.of());
    assertNotNull(wNanErr);
    assertTrue(wNanErr.contains("Weapon position became non-finite"), wNanErr);

    final StudioAnimDiagnostics.PoseSource weaponRotNaN = new StudioAnimDiagnostics.PoseSource() {
      public String mode() { return "battle-replay"; }
      public String layerIdentity() { return "wrnan"; }
      public int keyCount() { return 3; }
      public float fps() { return 15f; }
      public void sample(float key, StudioPose out) {
        base.sample(key, out);
        if(Math.abs(key - 1.25f) < 1e-4f) out.weaponEuler[2] = Float.POSITIVE_INFINITY;
      }
    };
    final String wRotErr = StudioAutoFix.checkInvariance(joints, base, weaponRotNaN, List.of());
    assertNotNull(wRotErr);
    assertTrue(wRotErr.contains("Weapon rotation became non-finite"), wRotErr);

    // A weapon channel that was already non-finite before the fix is not a regression introduced by it.
    final StudioAnimDiagnostics.PoseSource nanBase = new StudioAnimDiagnostics.PoseSource() {
      public String mode() { return "battle-replay"; }
      public String layerIdentity() { return "nanbase"; }
      public int keyCount() { return 3; }
      public float fps() { return 15f; }
      public void sample(float key, StudioPose out) {
        base.sample(key, out);
        out.weaponPos[1] = Float.NaN;
      }
    };
    assertNull(StudioAutoFix.checkInvariance(joints, nanBase, nanBase, List.of()));
  }

  private static final int RIGHT_ARM = 1;
  private static final int LEFT_ARM = 2;

  @Test
  void removesTheKeyWhenItContainsOnlyAnInvalidChannel(@TempDir final Path directory) throws IOException {
    final StudioRig rig = rig(directory);
    final StudioCorrectionLayer layer = new StudioCorrectionLayer();
    layer.keyframes.add(key(2f, RIGHT_ARM, Float.NaN));

    final var plan = plan(rig, layer);

    assertTrue(plan.hasFixes(), plan.summaryText());
    assertTrue(plan.idempotent(), plan.summaryText());
    assertTrue(plan.proposedLayer().keyframes.isEmpty());
    assertTrue(Float.isNaN(layer.keyframes.getFirst().pose.euler[RIGHT_ARM][0]), "Planning must not edit the live layer");
  }

  @Test
  void keepsFiniteGuardWhenPruningWouldChangeAnUnrelatedArm(@TempDir final Path directory) throws IOException {
    final StudioRig rig = rig(directory);
    final StudioCorrectionLayer layer = new StudioCorrectionLayer();
    layer.keyframes.add(key(0f, LEFT_ARM, 15f));
    layer.keyframes.add(key(2f, RIGHT_ARM, Float.NaN));
    layer.keyframes.add(key(4f, LEFT_ARM, 20f));

    final var plan = plan(rig, layer);

    assertTrue(plan.hasFixes(), plan.summaryText());
    assertTrue(plan.idempotent(), plan.summaryText());
    assertEquals(1, plan.edits().size(), plan.summaryText());
    assertTrue(plan.summaryText().contains("reset to finite native guard"), plan.summaryText());
    final var repaired = plan.proposedLayer().keyframes;
    assertEquals(3, repaired.size());
    assertEquals(2f, repaired.get(1).keyPos);
    assertEquals(0f, repaired.get(1).pose.euler[RIGHT_ARM][0]);
    assertEquals(15f, repaired.getFirst().pose.euler[LEFT_ARM][0]);
    assertEquals(20f, repaired.getLast().pose.euler[LEFT_ARM][0]);

    final StudioClip clip = clip(rig);
    final StudioCorrectionLayer pruned = layer.copy();
    pruned.keyframes.remove(1);
    final var repair = List.of(new StudioAutoFix.RepairedChannel(2f, RIGHT_ARM, true));
    final var before = new ReplaySampler(rig, clip, layer, null);
    final String refusal = StudioAutoFix.checkInvariance(rig.names, before, new ReplaySampler(rig, clip, pruned, null), repair);
    assertNotNull(refusal);
    assertTrue(refusal.startsWith("Unrelated joint LeftArm changed"), refusal);
    assertNull(StudioAutoFix.checkInvariance(rig.names, before, new ReplaySampler(rig, clip, plan.proposedLayer(), null), repair));
  }

  private static StudioAutoFix.AutoFixPlan plan(final StudioRig rig, final StudioCorrectionLayer layer) {
    return StudioAutoFix.plan(new StudioAnimDiagnostics.Prepared(rig), clip(rig), layer, null, "synthetic idle",
      new StudioAnimDiagnostics.Config(), StudioAnimDiagnostics.Context.none(), "", null, null);
  }

  static StudioClip clip(final StudioRig rig) {
    final List<StudioClip.Keyframe> keys = new ArrayList<>();
    for(int i = 0; i < 5; i++) {
      keys.add(new StudioClip.Keyframe(i, i / 10f, new StudioPose(rig.jointCount), false));
    }
    return new StudioClip(rig.character, rig.sourceSha, "2".repeat(64), rig.nativeModelSha, "", "",
      -1, -1, -1, keys.size(), 10f, keys);
  }

  private static StudioCorrectionLayer.CorrectiveKeyframe key(final float frame, final int joint, final float angle) {
    final var key = new StudioCorrectionLayer.CorrectiveKeyframe(frame, new StudioPose(3), 3);
    key.activeJoints[joint] = true;
    key.pose.euler[joint][0] = angle;
    return key;
  }

  static StudioRig rig(final Path directory) throws IOException {
    Files.writeString(directory.resolve("bind.json"), """
      {"version":3,"mode":"source_rig_preserve_lengths","source_sha256":"%s","native_sha256":"%s",
       "joint_names":["Hips","RightArm","LeftArm"],"parents":[-1,0,0],
       "source_pivots":[[0,0,0],[0.5,1,0],[-0.5,1,0]]}
      """.formatted("0".repeat(64), "1".repeat(64)));
    final int vertices = 3;
    final ByteBuffer mesh = ByteBuffer.allocate(16 + vertices * 32 + 12).order(ByteOrder.LITTLE_ENDIAN);
    mesh.putInt(0x534c5254).putInt(1).putInt(vertices).putInt(3);
    mesh.putFloat(0f).putFloat(0f).putFloat(0f);
    mesh.putFloat(0.5f).putFloat(1f).putFloat(0f);
    mesh.putFloat(-0.5f).putFloat(1f).putFloat(0f);
    for(int i = 0; i < vertices; i++) {
      mesh.putFloat(0f).putFloat(0f).putFloat(1f);
    }
    for(int i = 0; i < vertices; i++) {
      mesh.putFloat(0f).putFloat(0f);
    }
    mesh.putInt(0).putInt(1).putInt(2);
    Files.write(directory.resolve("mesh.trls"), mesh.array());
    final ByteBuffer weights = ByteBuffer.allocate(20 + vertices * 32).order(ByteOrder.LITTLE_ENDIAN);
    weights.putInt(0x52574754).putInt(1).putInt(vertices).putInt(4).putInt(3);
    for(int i = 0; i < vertices; i++) {
      weights.putInt(i).putInt(0).putInt(0).putInt(0);
    }
    for(int i = 0; i < vertices; i++) {
      weights.putFloat(1f).putFloat(0f).putFloat(0f).putFloat(0f);
    }
    Files.write(directory.resolve("native-weights.bin"), weights.array());
    return new StudioRig(directory, "synthetic");
  }
}
