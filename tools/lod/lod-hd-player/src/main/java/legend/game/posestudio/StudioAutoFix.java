package legend.game.posestudio;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.joml.Matrix3d;
import org.joml.Matrix3f;
import org.joml.Quaterniond;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Stage 2 single-clip dry-run auto-fix planner and round-trip verifier.
 *
 * <p>Strictly limited to authored correction keys on verified body joints for:
 * <ul>
 *   <li>Recipe A: attributable non-finite authored body-joint Euler values ({@code NONFINITE_POSE}),</li>
 *   <li>Recipe B: correction-only isolated body-joint rotation spikes ({@code ROTATION_SPIKE}).</li>
 * </ul>
 * Never modifies native clip data, weapon, root, or ground channels, never writes files, and never
 * silently mutates layer strength. Contact, floor, body-intersection, hinge/twist, and batch fixes
 * remain out of scope for Stage 2.
 */
final class StudioAutoFix {
  /** Representative body joints verified in EngineReplayAudit (0 failures across 28,704 samples). */
  static final Set<String> VERIFIED_BODY_JOINTS = Set.of(
    "Hips", "Spine", "Spine1",
    "LeftArm", "RightArm", "LeftForeArm", "RightForeArm", "LeftHand", "RightHand",
    "LeftUpLeg", "RightUpLeg", "LeftLeg", "RightLeg", "LeftFoot", "RightFoot"
  );

  private static final double NATIVE_STEP_MAX_DEG = 15.0;
  private static final double OUTER_DIST_MAX_DEG = 15.0;
  private static final double NATIVE_CENTER_MAX_DEG = 5.0;
  private static final double STRENGTH_REPRESENTABLE_MAX_DEG = 170.0;
  private static final double STRENGTH_ROUNDTRIP_TOL_DEG = 0.05;
  private static final double OUTSIDE_SPAN_TOL_DEG = 0.05;
  private static final double OUTSIDE_ROOT_TOL_M = 1e-4;
  private static final double MEASURE_REGRESSION_TOL = 1e-4;

  private StudioAutoFix() { }

  record KeyEdit(
    float keyPos,
    String jointName,
    int jointIndex,
    String recipe,
    String action,
    float[] oldEuler,
    float[] newEuler,
    boolean fenceKey
  ) {
    KeyEdit {
      oldEuler = oldEuler == null ? null : oldEuler.clone();
      newEuler = newEuler == null ? null : newEuler.clone();
    }

    String describe() {
      final String k = Math.abs(this.keyPos - Math.round(this.keyPos)) <= 1e-4f
        ? Integer.toString(Math.round(this.keyPos))
        : String.format(Locale.ROOT, "%.2f", this.keyPos);
      final String oldTxt = formatEuler(this.oldEuler);
      final String newTxt = formatEuler(this.newEuler);
      return "Frame " + k + " · " + this.jointName + " (" + this.recipe + ", " + this.action
        + (this.fenceKey ? ", neutral fence" : "") + "): " + oldTxt + " -> " + newTxt;
    }
  }

  record SkippedItem(String findingId, String code, String jointName, float keyPos, String reason) {
    String describe() {
      final String where = this.keyPos >= 0 ? "frame " + String.format(Locale.ROOT, "%.0f", this.keyPos) : "clip";
      final String who = this.jointName == null || this.jointName.isEmpty() ? "" : " · " + this.jointName;
      return this.code + " (" + where + who + "): " + this.reason;
    }
  }

  record AutoFixPlan(
    String planHash,
    String authoredLayerIdentity,
    String analysisFingerprint,
    String eligibilityProblem,
    List<KeyEdit> edits,
    List<SkippedItem> skipped,
    StudioCorrectionLayer proposedLayer,
    StudioAnimDiagnostics.Result beforeResult,
    StudioAnimDiagnostics.Result afterResult,
    boolean idempotent
  ) {
    boolean eligible() {
      return this.eligibilityProblem == null;
    }

    boolean hasFixes() {
      return this.eligibilityProblem == null
        && !this.edits.isEmpty()
        && this.proposedLayer != null
        && this.afterResult != null
        && this.idempotent;
    }

    String summaryText() {
      final StringBuilder sb = new StringBuilder();
      if(this.eligibilityProblem != null) {
        sb.append("Auto-fix unavailable: ").append(this.eligibilityProblem).append('\n');
      } else if(this.edits.isEmpty()) {
        sb.append("No eligible safe fixes found for this clip.\n");
      } else {
        final int beforeDef = this.beforeResult.count(StudioAnimDiagnostics.Kind.DEFINITE);
        final int beforeWarn = this.beforeResult.count(StudioAnimDiagnostics.Kind.HEURISTIC);
        final int afterDef = this.afterResult.count(StudioAnimDiagnostics.Kind.DEFINITE);
        final int afterWarn = this.afterResult.count(StudioAnimDiagnostics.Kind.HEURISTIC);
        sb.append("Proposed safe fixes: ").append(this.edits.size()).append(" key edit")
          .append(this.edits.size() == 1 ? "" : "s").append('\n');
        sb.append("Before (ReplaySampler): ").append(beforeDef).append(" defects, ").append(beforeWarn).append(" warnings\n");
        sb.append("After  (ReplaySampler): ").append(afterDef).append(" defects, ").append(afterWarn).append(" warnings\n");
        sb.append("Verified: round-trip reload, subframe scan, idempotent=").append(this.idempotent).append('\n');
        sb.append("Plan hash: ").append(this.planHash.substring(0, Math.min(16, this.planHash.length()))).append("\n\n");
        sb.append("Changes to authored correction layer:\n");
        for(final KeyEdit e : this.edits) {
          sb.append("  - ").append(e.describe()).append('\n');
        }
      }
      if(!this.skipped.isEmpty()) {
        sb.append("\nSkipped / out of scope (").append(this.skipped.size()).append("):\n");
        for(final SkippedItem s : this.skipped) {
          sb.append("  - ").append(s.describe()).append('\n');
        }
      }
      return sb.toString().trim();
    }
  }

  /**
   * Builds a deterministic, non-destructive Stage 2 dry-run plan for a single clip.
   * Never mutates {@code clip}, {@code layer}, {@code rig}, or {@code config}.
   */
  static AutoFixPlan plan(
    final StudioAnimDiagnostics.Prepared prep,
    final StudioClip clip,
    final StudioCorrectionLayer layer,
    final StudioWeapon weapon,
    final String clipLabel,
    final StudioAnimDiagnostics.Config config,
    final StudioAnimDiagnostics.Context ctx,
    final String profileIdentity,
    final String expectedAnalysisFingerprint,
    final StudioAnimDiagnostics.Progress progress
  ) {
    return planInternal(prep, clip, layer, weapon, clipLabel, config, ctx, profileIdentity, expectedAnalysisFingerprint, progress, true);
  }

  private static AutoFixPlan planInternal(
    final StudioAnimDiagnostics.Prepared prep,
    final StudioClip clip,
    final StudioCorrectionLayer layer,
    final StudioWeapon weapon,
    final String clipLabel,
    final StudioAnimDiagnostics.Config config,
    final StudioAnimDiagnostics.Context ctx,
    final String profileIdentity,
    final String expectedAnalysisFingerprint,
    final StudioAnimDiagnostics.Progress progress,
    final boolean checkIdempotence
  ) {
    final StudioAnimDiagnostics.Progress prog = progress == null ? StudioAnimDiagnostics.Progress.NONE : progress;
    final StudioRig rig = prep == null ? null : prep.rig;
    final StudioAnimDiagnostics.Config cfg = config == null ? new StudioAnimDiagnostics.Config() : config.copy();
    final StudioAnimDiagnostics.Context safeCtx = ctx == null ? StudioAnimDiagnostics.Context.none() : ctx;
    final String label = clipLabel == null || clipLabel.isBlank() ? "clip" : clipLabel;
    final String prof = profileIdentity == null ? "" : profileIdentity;

    if(rig == null || clip == null) {
      return ineligible("", "", "Missing rig or animation clip.", null);
    }
    final StudioClip clipSnap = StudioAnimDiagnostics.snapshot(clip);
    final StudioCorrectionLayer layerSnap = layer == null ? new StudioCorrectionLayer() : layer.copy();
    layerSnap.keyframes.sort(Comparator.comparingDouble(k -> k.keyPos));
    final String layerId = AnalysisFingerprint.layer(layerSnap);

    if(layerSnap.keyframes.isEmpty()) {
      return ineligible(layerId, "", "No authored correction keys to repair.", null);
    }
    if(!Float.isFinite(layerSnap.strength) || !Float.isFinite(layerSnap.blendInStart)
      || !Float.isFinite(layerSnap.blendInEnd) || !Float.isFinite(layerSnap.blendOutStart)
      || !Float.isFinite(layerSnap.blendOutEnd)) {
      return ineligible(layerId, "", "Layer blend settings contain non-finite values.", null);
    }

    final ReplaySampler beforeSampler = new ReplaySampler(rig, clipSnap, layerSnap, weapon);
    final ReplaySampler nativeSampler = new ReplaySampler(rig, clipSnap, null, weapon);
    if(beforeSampler.eligibility != null) {
      return ineligible(layerId, "", "Replay unavailable (PROJECT_ONLY): " + beforeSampler.eligibility, null);
    }
    if(!beforeSampler.dropped.isEmpty()) {
      return ineligible(layerId, "", "Correction layer contains unsupported replay channels: " + String.join(", ", beforeSampler.dropped), null);
    }

    final boolean gripOmitted = StudioDiagnosticsPanel.shouldOmitGrip(true, safeCtx, beforeSampler);
    final StudioAnimDiagnostics.Context evalCtx = gripOmitted
      ? new StudioAnimDiagnostics.Context(safeCtx.unmappedJoint(), null)
      : safeCtx;

    final StudioAnimDiagnostics.Result beforeResult = StudioAnimDiagnostics.analyzeClip(
      prep, clipSnap, beforeSampler, label, "corrected", cfg, evalCtx, prof, prog);
    if(!beforeResult.complete) {
      return ineligible(layerId, "", "Pre-fix replay analysis was cancelled or incomplete.", beforeResult);
    }
    final boolean nonFinitePreFix = beforeResult.count(StudioAnimDiagnostics.Code.NONFINITE_POSE) > 0
      && beforeResult.shadow != null
      && beforeResult.shadow.coverage.contains("INVALID_SAMPLE")
      && !beforeResult.shadow.coverage.contains("SHADOW_FAILED")
      && !beforeResult.shadow.coverage.contains("PROJECT_ONLY")
      && beforeResult.shadow.droppedChannels.isEmpty();

    final StudioAnimDiagnostics.Result nativeResult = StudioAnimDiagnostics.analyzeClip(
      prep, clipSnap, nativeSampler, label, StudioDiagnosticsPanel.REPLAY_BASELINE_VARIANT, cfg, evalCtx, prof, prog);
    if(!nativeResult.complete) {
      return ineligible(layerId, beforeResult.analysisFingerprint, "Native replay baseline analysis was cancelled or incomplete.", beforeResult);
    }

    final String refusal = nonFinitePreFix
      ? checkShadowGates(nativeResult, null)
      : checkShadowGates(beforeResult, expectedAnalysisFingerprint);
    if(refusal != null) {
      return ineligible(layerId, beforeResult.analysisFingerprint, refusal, beforeResult);
    }

    final StudioCorrectionLayer working = layerSnap.copy();
    StudioAnimDiagnostics.Result workingResult = beforeResult;
    final List<KeyEdit> acceptedEdits = new ArrayList<>();
    final List<SkippedItem> skipped = new ArrayList<>();
    final Set<String> handledFindings = new HashSet<>();

    // ---- Recipe A: Attributable invalid authored body-joint Euler values (NONFINITE_POSE) ----
    if(prog.cancelled()) {
      return ineligible(layerId, beforeResult.analysisFingerprint, "Cancelled.", beforeResult);
    }
    final List<StudioAnimDiagnostics.Finding> nonFiniteFindings = beforeResult.findings.stream()
      .filter(f -> f.code() == StudioAnimDiagnostics.Code.NONFINITE_POSE)
      .toList();
    if(!nonFiniteFindings.isEmpty() || hasAuthoredNonFiniteJoint(working)) {
      if(working.holdPose) {
        for(final var f : nonFiniteFindings) {
          handledFindings.add(f.id());
          skipped.add(new SkippedItem(f.id(), f.code().name(), f.jointName(), f.peakKey(),
            "Hold-pose layers are not eligible for automatic non-finite repair."));
        }
      } else if(hasNativeNonFinite(clipSnap)) {
        for(final var f : nonFiniteFindings) {
          handledFindings.add(f.id());
          skipped.add(new SkippedItem(f.id(), f.code().name(), f.jointName(), f.peakKey(), "Native clip baseline contains non-finite values."));
        }
      } else if(hasNonFiniteNonBodyChannel(working)) {
        for(final var f : nonFiniteFindings) {
          handledFindings.add(f.id());
          skipped.add(new SkippedItem(f.id(), f.code().name(), f.jointName(), f.peakKey(), "Non-finite value exists on a non-body channel (root or weapon)."));
        }
      } else {
        final List<int[]> badChannels = findAuthoredNonFiniteBodyJoints(working, rig, skipped);
        if(!badChannels.isEmpty()) {
          final StudioCorrectionLayer trial = working.copy();
          final List<KeyEdit> candidateEdits = new ArrayList<>();
          final List<RepairedChannel> repairedChannels = new ArrayList<>();
          final Set<Integer> candidatePruneIndices = new HashSet<>();
          boolean validCandidate = true;
          for(final int[] pair : badChannels) {
            final int kfIndex = pair[0];
            final int joint = pair[1];
            final var kf = trial.keyframes.get(kfIndex);
            if(!isFiniteAtKeyAndNeighbors(clipSnap, kf.keyPos, joint)) {
              skipped.add(new SkippedItem("NONFINITE_POSE:" + rig.names[joint] + ":" + kf.keyPos,
                StudioAnimDiagnostics.Code.NONFINITE_POSE.name(), rig.names[joint], kf.keyPos,
                "Native baseline is not finite at key or neighbors."));
              validCandidate = false;
              break;
            }
            final StudioPose nat = new StudioPose(rig.jointCount);
            nativeSampler.sample(kf.keyPos, nat);
            final float[] oldVal = kf.pose.euler[joint].clone();
            final float[] newVal = nat.euler[joint].clone();
            final boolean hasNeighborActive = hasNeighborActiveJoint(trial, kfIndex, joint);
            if(hasNeighborActive) {
              // Keep a neutral native guard so neighboring active keys do not interpolate across the gap.
              System.arraycopy(newVal, 0, kf.pose.euler[joint], 0, 3);
              candidateEdits.add(new KeyEdit(kf.keyPos, rig.names[joint], joint, "NONFINITE_POSE",
                "reset to finite native guard", oldVal, newVal, false));
            } else {
              kf.activeJoints[joint] = false;
              System.arraycopy(newVal, 0, kf.pose.euler[joint], 0, 3);
              candidatePruneIndices.add(kfIndex);
              candidateEdits.add(new KeyEdit(kf.keyPos, rig.names[joint], joint, "NONFINITE_POSE",
                "deactivate corrupt joint channel", oldVal, newVal, false));
            }
            repairedChannels.add(new RepairedChannel(kf.keyPos, joint, true));
          }
          if(validCandidate && !candidateEdits.isEmpty()) {
            // Only remove a keyframe if Recipe A itself deactivated its sole remaining active channel (never prune unrelated anchor keys).
            final StudioCorrectionLayer trialPruned = trial.copy();
            final List<Integer> toRemove = candidatePruneIndices.stream()
              .filter(idx -> !hasOtherActiveChannels(trialPruned.keyframes.get(idx), -1))
              .sorted(Comparator.reverseOrder())
              .toList();
            for(final int idx : toRemove) {
              trialPruned.keyframes.remove(idx);
            }
            StudioCorrectionLayer chosenTrial = trialPruned;
            VerificationResult vr = verifyTrial(
              prep, clipSnap, working, workingResult, nativeResult, trialPruned, weapon, label, cfg, evalCtx, prof,
              StudioAnimDiagnostics.Code.NONFINITE_POSE, repairedChannels, prog);
            if(!vr.accepted() && !toRemove.isEmpty()) {
              // Fallback: keep the deactivated keyframe as a finite native guard if removing it broke invariance.
              final StudioCorrectionLayer guardTrial = working.copy();
              final List<KeyEdit> guardEdits = new ArrayList<>();
              for(final int[] pair : badChannels) {
                final var gkf = guardTrial.keyframes.get(pair[0]);
                final int joint = pair[1];
                final StudioPose nat = new StudioPose(rig.jointCount);
                nativeSampler.sample(gkf.keyPos, nat);
                final float[] oldVal = gkf.pose.euler[joint].clone();
                System.arraycopy(nat.euler[joint], 0, gkf.pose.euler[joint], 0, 3);
                guardEdits.add(new KeyEdit(gkf.keyPos, rig.names[joint], joint, "NONFINITE_POSE",
                  "reset to finite native guard", oldVal, nat.euler[joint], false));
              }
              vr = verifyTrial(
                prep, clipSnap, working, workingResult, nativeResult, guardTrial, weapon, label, cfg, evalCtx, prof,
                StudioAnimDiagnostics.Code.NONFINITE_POSE, repairedChannels, prog);
              if(vr.accepted()) {
                chosenTrial = guardTrial;
                candidateEdits.clear();
                candidateEdits.addAll(guardEdits);
              }
            }
            if(vr.accepted()) {
              // Apply unrounded trial edits so untouched manual keys retain exact float precision (M2).
              copyLayerInto(chosenTrial, working);
              workingResult = vr.afterResult();
              acceptedEdits.addAll(candidateEdits);
              for(final var f : nonFiniteFindings) {
                handledFindings.add(f.id());
              }
            } else {
              for(final var f : nonFiniteFindings) {
                handledFindings.add(f.id());
                skipped.add(new SkippedItem(f.id(), f.code().name(), f.jointName(), f.peakKey(),
                  "Round-trip verification rejected Recipe A: " + vr.reason()));
              }
            }
          } else {
            for(final var f : nonFiniteFindings) {
              handledFindings.add(f.id());
            }
          }
        }
      }
    }

    // ---- Recipe B: Correction-only isolated body-joint ROTATION_SPIKE ----
    final List<StudioAnimDiagnostics.Finding> spikes = workingResult.findings.stream()
      .filter(f -> f.code() == StudioAnimDiagnostics.Code.ROTATION_SPIKE)
      .toList();
    for(final var f : spikes) {
      if(prog.cancelled()) {
        return ineligible(layerId, beforeResult.analysisFingerprint, "Cancelled.", beforeResult);
      }
      handledFindings.add(f.id());
      final String jointName = f.jointName();
      final int joint = f.joint();
      // Re-verify the spike still exists in the evolving workingResult (B3).
      final boolean stillActive = workingResult.findings.stream().anyMatch(cur ->
        cur.id().equals(f.id())
          || (cur.code() == StudioAnimDiagnostics.Code.ROTATION_SPIKE
            && cur.joint() == joint
            && Math.abs(cur.peakKey() - f.peakKey()) <= 0.5f));
      if(!stillActive) {
        continue;
      }
      if(workingResult.shadow != null && workingResult.shadow.sources.containsKey(f.id())) {
        skipped.add(new SkippedItem(f.id(), f.code().name(), jointName, f.peakKey(),
          "Native-supported or review-only angular event (" + workingResult.shadow.sources.get(f.id()) + ")."));
        continue;
      }
      if(joint < 0 || joint >= rig.jointCount || !VERIFIED_BODY_JOINTS.contains(jointName)) {
        skipped.add(new SkippedItem(f.id(), f.code().name(), jointName, f.peakKey(),
          "Joint is not in the Stage 2 verified parity body-joint set."));
        continue;
      }
      if(working.holdPose) {
        skipped.add(new SkippedItem(f.id(), f.code().name(), jointName, f.peakKey(),
          "Hold-pose layers are not eligible for automatic spike repair."));
        continue;
      }
      final int k = Math.round(f.peakKey());
      if(Math.abs(f.peakKey() - k) > 1e-4f || k <= 0 || k >= clipSnap.keyframeCount() - 1) {
        skipped.add(new SkippedItem(f.id(), f.code().name(), jointName, f.peakKey(),
          "Spike is not on a single interior integer key."));
        continue;
      }
      // Require no native matching spike on this joint at k.
      final boolean nativeHasSpike = nativeResult.findings.stream().anyMatch(nf ->
        nf.code() == StudioAnimDiagnostics.Code.ROTATION_SPIKE
          && nf.joint() == joint
          && Math.abs(nf.peakKey() - k) <= 1.0f);
      if(nativeHasSpike) {
        skipped.add(new SkippedItem(f.id(), f.code().name(), jointName, k,
          "Native baseline also contains a rotation spike near this key."));
        continue;
      }
      // Verify finite native neighbors and quiet native motion (<=15 deg steps, <=5 deg center deviation).
      if(!isFiniteAtKeyAndNeighbors(clipSnap, k, joint)) {
        skipped.add(new SkippedItem(f.id(), f.code().name(), jointName, k,
          "Native baseline is not finite at k-1, k, k+1."));
        continue;
      }
      final Quaterniond qNatPrev = localQuat(nativeSampler, rig.jointCount, k - 1, joint);
      final Quaterniond qNatMid = localQuat(nativeSampler, rig.jointCount, k, joint);
      final Quaterniond qNatNext = localQuat(nativeSampler, rig.jointCount, k + 1, joint);
      final double natStep1 = geodesicDeg(qNatPrev, qNatMid);
      final double natStep2 = geodesicDeg(qNatMid, qNatNext);
      final Quaterniond qNatSlerp = new Quaterniond(qNatPrev).slerp(qNatNext, 0.5);
      final double natCenterErr = geodesicDeg(qNatMid, qNatSlerp);
      if(natStep1 > NATIVE_STEP_MAX_DEG || natStep2 > NATIVE_STEP_MAX_DEG || natCenterErr > NATIVE_CENTER_MAX_DEG) {
        skipped.add(new SkippedItem(f.id(), f.code().name(), jointName, k,
          String.format(Locale.ROOT, "Native motion is not quiet (steps %.1f°/%.1f°, center %.1f°).", natStep1, natStep2, natCenterErr)));
        continue;
      }
      // Verify evaluated outer neighbors have geodesic distance <= 15 deg.
      final ReplaySampler currentSampler = new ReplaySampler(rig, clipSnap, working, weapon);
      final Quaterniond qPrev = localQuat(currentSampler, rig.jointCount, k - 1, joint);
      final Quaterniond qNext = localQuat(currentSampler, rig.jointCount, k + 1, joint);
      final double outerDist = geodesicDeg(qPrev, qNext);
      if(outerDist > OUTER_DIST_MAX_DEG) {
        skipped.add(new SkippedItem(f.id(), f.code().name(), jointName, k,
          String.format(Locale.ROOT, "Evaluated outer neighbors differ by %.1f° (limit %.1f°).", outerDist, OUTER_DIST_MAX_DEG)));
        continue;
      }
      // Locate the single authored keyframe at k with activeJoints[joint].
      final int kfIndex = findKeyframeAt(working, k);
      if(kfIndex < 0 || !working.keyframes.get(kfIndex).activeJoints[joint]) {
        final String reason = working.jointUsesBetweenFrameKey(k, joint)
          ? "This joint uses a correction key between native frames. Safe Fix requires an active key on frame " + k
            + ". Inspect the between-frame correction on the timeline."
          : "Safe Fix requires an active correction key for this joint on frame " + k + ".";
        skipped.add(new SkippedItem(f.id(), f.code().name(), jointName, k, reason));
        continue;
      }
      // Ensure isolated single-key spike (no adjacent spike on the same joint; compare by ID, not identity — B3).
      final boolean adjacentSpike = workingResult.findings.stream().anyMatch(other ->
        !other.id().equals(f.id())
          && other.code() == StudioAnimDiagnostics.Code.ROTATION_SPIKE
          && other.joint() == joint
          && Math.abs(other.peakKey() - k) <= 1.5f);
      if(adjacentSpike) {
        skipped.add(new SkippedItem(f.id(), f.code().name(), jointName, k,
          "Adjacent rotation spike on the same joint; multi-key defect requires manual review."));
        continue;
      }
      final float weight = working.blendWeightAt(k);
      if(weight <= 1e-4f) {
        skipped.add(new SkippedItem(f.id(), f.code().name(), jointName, k,
          "Layer blend weight is zero at frame " + k + "."));
        continue;
      }

      final float[] oldEuler = working.keyframes.get(kfIndex).pose.euler[joint].clone();
      final StudioPose natMidPose = new StudioPose(rig.jointCount);
      nativeSampler.sample(k, natMidPose);
      final List<RepairedChannel> spikeSpan = List.of(new RepairedChannel(k, joint, false));

      // Try 1: remove the offending joint override first.
      VerificationResult acceptedVr = null;
      StudioCorrectionLayer acceptedTrial = null;
      List<KeyEdit> acceptedCandidateEdits = null;

      final StudioCorrectionLayer removeTrial = working.copy();
      final List<KeyEdit> removeEdits = new ArrayList<>();
      final var remKf = removeTrial.keyframes.get(kfIndex);
      final boolean hadOtherActive = hasOtherActiveChannels(remKf, joint);
      final boolean hadNeighborActive = hasNeighborActiveJoint(removeTrial, kfIndex, joint);
      if(!hadNeighborActive) {
        remKf.activeJoints[joint] = false;
        System.arraycopy(natMidPose.euler[joint], 0, remKf.pose.euler[joint], 0, 3);
        if(!hadOtherActive) {
          removeTrial.keyframes.remove(kfIndex);
        }
        removeEdits.add(new KeyEdit(k, jointName, joint, "ROTATION_SPIKE",
          hadOtherActive ? "remove joint override" : "remove single-joint spike key",
          oldEuler, natMidPose.euler[joint], false));
        final VerificationResult vr = verifyTrial(
          prep, clipSnap, working, workingResult, nativeResult, removeTrial, weapon, label, cfg, evalCtx, prof,
          StudioAnimDiagnostics.Code.ROTATION_SPIKE, spikeSpan, prog);
        if(vr.accepted()) {
          acceptedVr = vr;
          acceptedTrial = removeTrial;
          acceptedCandidateEdits = removeEdits;
        }
      }

      // Try 2: SLERP verified neighboring local quaternions in double precision, honoring existing strength.
      if(acceptedVr == null) {
        final Quaterniond qTarget = new Quaterniond(qPrev).slerp(qNext, 0.5).normalize();
        final Quaterniond qAuth = solveAuthoredForWeight(qNatMid, qTarget, weight);
        if(qAuth == null) {
          skipped.add(new SkippedItem(f.id(), f.code().name(), jointName, k,
            String.format(Locale.ROOT, "Cannot represent SLERP repair at current layer strength (%.2f).", weight)));
          continue;
        }
        final float[] newEuler = new float[3];
        ReplaySampler.toEuler(qAuth, newEuler);
        // Verify round-trip at current weight meets tolerance before running full verification (M1: ReplaySampler.eulerMatrix).
        final Quaterniond qCheckAuth = new Quaterniond().setFromNormalized(ReplaySampler.eulerMatrix(newEuler[0], newEuler[1], newEuler[2])).normalize();
        final Quaterniond qCheckEval = weight >= 1f - 1e-4f ? qCheckAuth : new Quaterniond(qNatMid).slerp(qCheckAuth, weight).normalize();
        if(geodesicDeg(qCheckEval, qTarget) > STRENGTH_ROUNDTRIP_TOL_DEG) {
          skipped.add(new SkippedItem(f.id(), f.code().name(), jointName, k,
            String.format(Locale.ROOT, "Euler round-trip at layer strength %.2f exceeds tolerance.", weight)));
          continue;
        }

        final StudioCorrectionLayer slerpTrial = working.copy();
        final List<KeyEdit> slerpEdits = new ArrayList<>();
        final var skf = slerpTrial.keyframes.get(kfIndex);
        System.arraycopy(newEuler, 0, skf.pose.euler[joint], 0, 3);
        slerpEdits.add(new KeyEdit(k, jointName, joint, "ROTATION_SPIKE",
          "SLERP neighbor midpoint", oldEuler, newEuler, false));

        // Add neutral fence keys at k-1 / k+1 if editing k would otherwise leak via keySpan endpoint holding.
        addNeutralFenceIfNeeded(slerpTrial, currentSampler, rig, k - 1, joint, true, slerpEdits);
        addNeutralFenceIfNeeded(slerpTrial, currentSampler, rig, k + 1, joint, false, slerpEdits);
        slerpTrial.keyframes.sort(Comparator.comparingDouble(kf -> kf.keyPos));

        final VerificationResult vr = verifyTrial(
          prep, clipSnap, working, workingResult, nativeResult, slerpTrial, weapon, label, cfg, evalCtx, prof,
          StudioAnimDiagnostics.Code.ROTATION_SPIKE, spikeSpan, prog);
        if(vr.accepted()) {
          acceptedVr = vr;
          acceptedTrial = slerpTrial;
          acceptedCandidateEdits = slerpEdits;
        } else {
          skipped.add(new SkippedItem(f.id(), f.code().name(), jointName, k,
            "Round-trip verification rejected Recipe B: " + vr.reason()));
          continue;
        }
      }

      // Apply unrounded trial edits so untouched manual keys retain exact float precision (M2).
      copyLayerInto(acceptedTrial, working);
      workingResult = acceptedVr.afterResult();
      acceptedEdits.addAll(acceptedCandidateEdits);
    }

    // Record all remaining out-of-scope findings explicitly so nothing is silently ignored.
    for(final var f : beforeResult.findings) {
      if(!handledFindings.contains(f.id())) {
        skipped.add(new SkippedItem(f.id(), f.code().name(), f.jointName(), f.peakKey(),
          "Out of scope for Stage 2 (advisory/manual only)."));
      }
    }

    if(acceptedEdits.isEmpty()) {
      final String hash = hashPlan(layerId, beforeResult.analysisFingerprint, acceptedEdits, skipped, layerId);
      return new AutoFixPlan(hash, layerId, beforeResult.analysisFingerprint, null,
        List.of(), List.copyOf(skipped), null, beforeResult, beforeResult, true);
    }

    // Idempotence verification: a second dry-run on the proposed layer must be eligible and propose 0 edits.
    boolean idempotent = true;
    if(checkIdempotence) {
      if(working.keyframes.isEmpty()) {
        idempotent = true;
      } else {
        final AutoFixPlan second = planInternal(
          prep, clipSnap, working, weapon, label, cfg, evalCtx, prof, null, prog, false);
        idempotent = second.eligible() && second.edits().isEmpty();
      }
    }
    if(!idempotent) {
      skipped.add(new SkippedItem("IDEMPOTENCE", "VERIFICATION", "", -1,
        "Second dry-run was not idempotent; trial discarded."));
      final String hash = hashPlan(layerId, beforeResult.analysisFingerprint, List.of(), skipped, layerId);
      return new AutoFixPlan(hash, layerId, beforeResult.analysisFingerprint, null,
        List.of(), List.copyOf(skipped), null, beforeResult, beforeResult, false);
    }

    // Keep plan.analysisFingerprint tied to the pre-fix input fingerprint (afterResult holds the post-fix fingerprint).
    final String proposedId = AnalysisFingerprint.layer(working);
    final String hash = hashPlan(layerId, beforeResult.analysisFingerprint, acceptedEdits, skipped, proposedId);
    return new AutoFixPlan(hash, layerId, beforeResult.analysisFingerprint, null,
      List.copyOf(acceptedEdits), List.copyOf(skipped), working.copy(), beforeResult, workingResult, true);
  }

  /**
   * Re-verifies the live layer's identity against {@code plan.authoredLayerIdentity()} before
   * applying the plan so intervening manual edits cannot be overwritten.
   */
  static boolean applyPlan(final StudioCorrectionLayer liveLayer, final AutoFixPlan plan) {
    if(liveLayer == null || plan == null || !plan.hasFixes()) {
      return false;
    }
    if(!AnalysisFingerprint.layer(liveLayer).equals(plan.authoredLayerIdentity())) {
      return false;
    }
    copyLayerInto(plan.proposedLayer(), liveLayer);
    return true;
  }

  record RepairedChannel(float keyPos, int joint, boolean wasNonFinite) { }

  private record VerificationResult(boolean accepted, String reason, StudioCorrectionLayer reloadedLayer, StudioAnimDiagnostics.Result afterResult) { }

  private static VerificationResult verifyTrial(
    final StudioAnimDiagnostics.Prepared prep,
    final StudioClip clipSnap,
    final StudioCorrectionLayer beforeLayer,
    final StudioAnimDiagnostics.Result beforeResult,
    final StudioAnimDiagnostics.Result nativeResult,
    final StudioCorrectionLayer trialLayer,
    final StudioWeapon weapon,
    final String label,
    final StudioAnimDiagnostics.Config cfg,
    final StudioAnimDiagnostics.Context evalCtx,
    final String profileIdentity,
    final StudioAnimDiagnostics.Code targetCode,
    final List<RepairedChannel> repairedChannels,
    final StudioAnimDiagnostics.Progress progress
  ) {
    final StudioRig rig = prep.rig;
    final StudioCorrectionLayer reloaded;
    try {
      if(trialLayer.keyframes.isEmpty()) {
        reloaded = trialLayer.copy();
      } else {
        final ReplaySampler probe = new ReplaySampler(rig, clipSnap, trialLayer, weapon);
        final StudioWeapon exportWeapon = probe.support.weapon() ? weapon : null;
        final JsonObject pkg = StudioProjectIO.buildCorrectionPackage(
          rig, clipSnap, trialLayer, exportWeapon, StudioCorrectionLayer.Scope.SELECTED_JOINTS);
        final String jsonText = pkg.toString();
        final JsonObject parsed = JsonParser.parseString(jsonText).getAsJsonObject();
        reloaded = StudioProjectIO.parseCorrectionFile(rig, clipSnap, parsed, Path.of("stage2-trial.animcorr.json"));
      }
    } catch(final IOException | RuntimeException e) {
      return new VerificationResult(false, "Serialization round-trip failed: " + e.getMessage(), null, null);
    }

    final ReplaySampler afterSampler = new ReplaySampler(rig, clipSnap, reloaded, weapon);
    if(afterSampler.eligibility != null) {
      return new VerificationResult(false, "Reloaded trial failed replay eligibility: " + afterSampler.eligibility, null, null);
    }
    if(!afterSampler.dropped.isEmpty()) {
      return new VerificationResult(false, "Reloaded trial has dropped channels: " + afterSampler.dropped, null, null);
    }

    // Evaluate with identical config as beforeResult for strict apples-to-apples comparison.
    final StudioAnimDiagnostics.Result afterResult = StudioAnimDiagnostics.analyzeClip(
      prep, clipSnap, afterSampler, label, "corrected", cfg, evalCtx, profileIdentity, progress);
    if(!afterResult.complete) {
      return new VerificationResult(false, "Post-fix replay analysis did not complete.", null, null);
    }
    if(afterResult.shadow == null || afterResult.shadow.coverage.contains("SHADOW_FAILED")
      || afterResult.shadow.coverage.contains("PROJECT_ONLY")
      || afterResult.shadow.coverage.contains("JOINT_CAPS_UNMODELED")
      || afterResult.shadow.coverage.contains("FOOT_PLANT_UNMODELED")
      || !afterResult.shadow.droppedChannels.isEmpty()
      || afterResult.analysisFingerprint == null || afterResult.analysisFingerprint.isBlank()) {
      return new VerificationResult(false, "Post-fix shadow coverage or analysis fingerprint degraded.", null, null);
    }

    // Also run a denser subframe verification (quarter-keys, samplesPerKey >= 4) to catch between-key regressions.
    final StudioAnimDiagnostics.Config subCfg = cfg.copy();
    subCfg.samplesPerKey = Math.max(cfg.samplesPerKey, 4);
    final StudioAnimDiagnostics.Result subBefore = cfg.samplesPerKey >= 4 ? beforeResult
      : StudioAnimDiagnostics.analyzeClip(prep, clipSnap, new ReplaySampler(rig, clipSnap, beforeLayer, weapon),
        label, "corrected", subCfg, evalCtx, profileIdentity, progress);
    final StudioAnimDiagnostics.Result subAfter = cfg.samplesPerKey >= 4 ? afterResult
      : StudioAnimDiagnostics.analyzeClip(prep, clipSnap, afterSampler,
        label, "corrected", subCfg, evalCtx, profileIdentity, progress);
    if(!subBefore.complete || !subAfter.complete) {
      return new VerificationResult(false, "Subframe verification did not complete.", null, null);
    }

    // Target finding must strictly improve.
    if(targetCode == StudioAnimDiagnostics.Code.NONFINITE_POSE) {
      if(afterResult.count(StudioAnimDiagnostics.Code.NONFINITE_POSE) >= beforeResult.count(StudioAnimDiagnostics.Code.NONFINITE_POSE)
        && beforeResult.count(StudioAnimDiagnostics.Code.NONFINITE_POSE) > 0) {
        return new VerificationResult(false, "NONFINITE_POSE count did not decrease.", null, null);
      }
      if(afterResult.count(StudioAnimDiagnostics.Code.NONFINITE_POSE) > 0) {
        return new VerificationResult(false, "NONFINITE_POSE still present after repair.", null, null);
      }
    } else if(targetCode == StudioAnimDiagnostics.Code.ROTATION_SPIKE) {
      for(final RepairedChannel rc : repairedChannels) {
        final boolean stillPresent = afterResult.findings.stream().anyMatch(f ->
          f.code() == StudioAnimDiagnostics.Code.ROTATION_SPIKE
            && f.joint() == rc.joint()
            && Math.abs(f.peakKey() - rc.keyPos()) <= 0.5f);
        if(stillPresent) {
          return new VerificationResult(false, "Target ROTATION_SPIKE still present after repair.", null, null);
        }
      }
    }

    // Zero new DEFINITE findings and zero new HEURISTIC findings (both standard and subframe).
    if(afterResult.count(StudioAnimDiagnostics.Kind.DEFINITE) > beforeResult.count(StudioAnimDiagnostics.Kind.DEFINITE)) {
      return new VerificationResult(false, "Introduced new DEFINITE defect.", null, null);
    }
    if(subAfter.count(StudioAnimDiagnostics.Kind.DEFINITE) > subBefore.count(StudioAnimDiagnostics.Kind.DEFINITE)) {
      return new VerificationResult(false, "Introduced new DEFINITE defect at subframes.", null, null);
    }
    final var cmp = StudioAnimDiagnostics.compare(beforeResult, afterResult);
    if(!cmp.introduced().isEmpty()) {
      return new VerificationResult(false, "Introduced new finding(s): " + cmp.introduced().getFirst().code(), null, null);
    }
    final var subCmp = StudioAnimDiagnostics.compare(subBefore, subAfter);
    if(!subCmp.introduced().isEmpty()) {
      return new VerificationResult(false, "Introduced new subframe finding(s): " + subCmp.introduced().getFirst().code(), null, null);
    }

    // No regression on legacy scalar error metrics. When beforeResult had NONFINITE_POSE (skipping invalid samples,
    // which hid valid sibling edits on those frames), enforce monotonicity on structural metrics while relying on
    // zero new DEFINITE/HEURISTIC findings + full subframe invariance for newly visible per-sample maxima (B2).
    final boolean hadNonFinite = beforeResult.count(StudioAnimDiagnostics.Code.NONFINITE_POSE) > 0;
    for(final var entry : afterResult.measures.entrySet()) {
      final String key = entry.getKey();
      if("usual_grip_distance_body_heights".equals(key)) {
        continue;
      }
      final double afterVal = entry.getValue();
      if(!Double.isFinite(afterVal)) {
        return new VerificationResult(false, "Post-fix metric is non-finite: " + key, null, null);
      }
      final Double beforeVal = beforeResult.measures.get(key);
      if(!hadNonFinite) {
        if(beforeVal == null || !Double.isFinite(beforeVal)) {
          continue;
        }
        if(afterVal > beforeVal + MEASURE_REGRESSION_TOL) {
          return new VerificationResult(false, "Metric regressed: " + key + " (" + beforeVal + " -> " + afterVal + ")", null, null);
        }
      } else if("worst_weight_sum_error".equals(key) || "max_bone_length_deviation".equals(key) || "constant_stretched_edges".equals(key)) {
        final Double nativeVal = nativeResult == null ? null : nativeResult.measures.get(key);
        double ceiling = Double.NEGATIVE_INFINITY;
        if(beforeVal != null && Double.isFinite(beforeVal)) ceiling = Math.max(ceiling, beforeVal);
        if(nativeVal != null && Double.isFinite(nativeVal)) ceiling = Math.max(ceiling, nativeVal);
        if(Double.isFinite(ceiling) && afterVal > ceiling + MEASURE_REGRESSION_TOL) {
          return new VerificationResult(false, "Structural metric regressed: " + key + " (" + ceiling + " -> " + afterVal + ")", null, null);
        }
      }
    }

    // Complete quarter-key subframe invariance check across joints, root, ground, and weapon channels (B2 & M3).
    final ReplaySampler beforeSampler = new ReplaySampler(rig, clipSnap, beforeLayer, weapon);
    final String invErr = checkInvariance(rig.names, beforeSampler, afterSampler, repairedChannels);
    if(invErr != null) {
      return new VerificationResult(false, invErr, null, null);
    }

    return new VerificationResult(true, null, reloaded, afterResult);
  }

  /**
   * Verifies quarter-key subframe invariance across all joints, root, ground, and weapon channels,
   * exempting only repaired target channels inside their {@code (keyPos - 1, keyPos + 1)} span
   * (or non-finite pre-fix samples for Recipe A repaired joints).
   */
  static String checkInvariance(
    final String[] jointNames,
    final StudioAnimDiagnostics.PoseSource beforeSampler,
    final StudioAnimDiagnostics.PoseSource afterSampler,
    final List<RepairedChannel> repairedChannels
  ) {
    final int jointCount = jointNames.length;
    final int keyCount = beforeSampler.keyCount();
    final int totalSteps = Math.max(0, (keyCount - 1) * 4);
    final StudioPose pBefore = new StudioPose(jointCount);
    final StudioPose pAfter = new StudioPose(jointCount);
    for(int step = 0; step <= totalSteps; step++) {
      final float sampleKey = step * 0.25f;
      beforeSampler.sample(sampleKey, pBefore);
      afterSampler.sample(sampleKey, pAfter);
      if(pBefore.ground != pAfter.ground) {
        return "Ground flag changed at frame " + sampleKey;
      }
      for(int c = 0; c < 3; c++) {
        if(Math.abs(pBefore.rootOffset[c] - pAfter.rootOffset[c]) > OUTSIDE_ROOT_TOL_M) {
          return "Root offset changed at frame " + sampleKey;
        }
      }
      if(pBefore.weaponVisible != pAfter.weaponVisible) {
        return "Weapon visibility changed at frame " + sampleKey;
      }
      for(int c = 0; c < 3; c++) {
        if(Float.isFinite(pBefore.weaponPos[c]) && !Float.isFinite(pAfter.weaponPos[c])) {
          return "Weapon position became non-finite at frame " + sampleKey;
        }
        if(Float.isFinite(pBefore.weaponPos[c]) && Float.isFinite(pAfter.weaponPos[c])
          && Math.abs(pBefore.weaponPos[c] - pAfter.weaponPos[c]) > OUTSIDE_ROOT_TOL_M) {
          return "Weapon position changed at frame " + sampleKey;
        }
      }
      if(isFiniteVec3(pBefore.weaponEuler) && !isFiniteVec3(pAfter.weaponEuler)) {
        return "Weapon rotation became non-finite at frame " + sampleKey;
      }
      if(isFiniteVec3(pBefore.weaponEuler) && isFiniteVec3(pAfter.weaponEuler)) {
        final double wDiff = eulerGeodesicDeg(pBefore.weaponEuler, pAfter.weaponEuler);
        if(wDiff > OUTSIDE_SPAN_TOL_DEG) {
          return "Weapon rotation changed by " + String.format(Locale.ROOT, "%.3f°", wDiff) + " at frame " + sampleKey;
        }
      }
      for(int j = 0; j < jointCount; j++) {
        if(!isFiniteVec3(pAfter.euler[j])) {
          return "Joint " + jointNames[j] + " became non-finite at frame " + sampleKey;
        }
        boolean exempt = false;
        for(final RepairedChannel rc : repairedChannels) {
          if(rc.joint() == j) {
            if(Math.abs(sampleKey - rc.keyPos()) < 1f - 1e-4f) {
              exempt = true;
              break;
            }
            if(rc.wasNonFinite() && !isFiniteVec3(pBefore.euler[j])) {
              exempt = true;
              break;
            }
          }
        }
        if(exempt) {
          continue;
        }
        if(!isFiniteVec3(pBefore.euler[j])) {
          return "Unrepaired non-finite joint " + jointNames[j] + " at frame " + sampleKey;
        }
        final double diff = eulerGeodesicDeg(pBefore.euler[j], pAfter.euler[j]);
        if(diff > OUTSIDE_SPAN_TOL_DEG) {
          return "Unrelated joint " + jointNames[j] + " changed by "
            + String.format(Locale.ROOT, "%.3f°", diff) + " at frame " + sampleKey;
        }
      }
    }
    return null;
  }

  static String checkShadowGates(final StudioAnimDiagnostics.Result result, final String expectedAnalysisFingerprint) {
    if(result.shadow == null) {
      return "Shadow diagnostics missing.";
    }
    if(result.analysisFingerprint == null || result.analysisFingerprint.isBlank()) {
      return "Analysis fingerprint is missing or uncacheable.";
    }
    if(expectedAnalysisFingerprint != null && !expectedAnalysisFingerprint.isBlank()
      && !expectedAnalysisFingerprint.equals(result.analysisFingerprint)) {
      return "Analysis fingerprint changed since the report was inspected; re-analyze first.";
    }
    if(result.shadow.coverage.contains("PROJECT_ONLY")) {
      return "Target is PROJECT_ONLY (game replay unavailable).";
    }
    if(result.shadow.coverage.contains("SHADOW_FAILED")) {
      return "Shadow analysis failed (SHADOW_FAILED).";
    }
    if(result.shadow.coverage.contains("JOINT_CAPS_UNMODELED")) {
      return "Rig declares unmodeled joint caps (JOINT_CAPS_UNMODELED).";
    }
    if(result.shadow.coverage.contains("FOOT_PLANT_UNMODELED")) {
      return "Rig declares unmodeled foot-plant constraints (FOOT_PLANT_UNMODELED).";
    }
    if(!result.shadow.droppedChannels.isEmpty()) {
      return "Replay dropped channels: " + String.join(", ", result.shadow.droppedChannels);
    }
    return null;
  }

  private static AutoFixPlan ineligible(final String layerId, final String analysisFp, final String reason, final StudioAnimDiagnostics.Result before) {
    final String hash = hashPlan(layerId, analysisFp, List.of(), List.of(), layerId);
    return new AutoFixPlan(hash, layerId, analysisFp, reason, List.of(), List.of(), null, before, null, false);
  }

  private static boolean hasAuthoredNonFiniteJoint(final StudioCorrectionLayer layer) {
    for(final var kf : layer.keyframes) {
      for(int j = 0; j < kf.activeJoints.length; j++) {
        if(kf.activeJoints[j] && !isFiniteVec3(kf.pose.euler[j])) {
          return true;
        }
      }
    }
    return false;
  }

  private static boolean hasNonFiniteNonBodyChannel(final StudioCorrectionLayer layer) {
    for(final var kf : layer.keyframes) {
      if(!Float.isFinite(kf.keyPos)) {
        return true;
      }
      if(kf.hasRootOffset && !isFiniteVec3(kf.pose.rootOffset)) {
        return true;
      }
      if(kf.hasWeaponPos && !isFiniteVec3(kf.pose.weaponPos)) {
        return true;
      }
      if(kf.hasWeaponRot && !isFiniteVec3(kf.pose.weaponEuler)) {
        return true;
      }
      if(kf.weaponAttachMode == StudioCorrectionLayer.WeaponAttachMode.HAND_RELATIVE
        && (!isFiniteVec3(kf.handRelPos) || !isFiniteVec3(kf.handRelEuler))) {
        return true;
      }
    }
    return false;
  }

  private static boolean hasNativeNonFinite(final StudioClip clip) {
    for(final var kf : clip.keyframes) {
      if(!isFiniteVec3(kf.pose.rootOffset) || !isFiniteVec3(kf.pose.weaponPos) || !isFiniteVec3(kf.pose.weaponEuler)) {
        return true;
      }
      for(final float[] e : kf.pose.euler) {
        if(!isFiniteVec3(e)) {
          return true;
        }
      }
    }
    return false;
  }

  private static List<int[]> findAuthoredNonFiniteBodyJoints(
    final StudioCorrectionLayer layer,
    final StudioRig rig,
    final List<SkippedItem> skipped
  ) {
    final List<int[]> out = new ArrayList<>();
    for(int idx = 0; idx < layer.keyframes.size(); idx++) {
      final var kf = layer.keyframes.get(idx);
      for(int j = 0; j < kf.activeJoints.length && j < rig.jointCount; j++) {
        if(kf.activeJoints[j] && !isFiniteVec3(kf.pose.euler[j])) {
          if(VERIFIED_BODY_JOINTS.contains(rig.names[j])) {
            out.add(new int[]{idx, j});
          } else {
            skipped.add(new SkippedItem("NONFINITE_POSE:" + rig.names[j] + ":" + kf.keyPos,
              StudioAnimDiagnostics.Code.NONFINITE_POSE.name(), rig.names[j], kf.keyPos,
              "Non-finite authored joint is outside the Stage 2 verified parity body-joint set."));
          }
        }
      }
    }
    return out;
  }

  private static boolean isFiniteAtKeyAndNeighbors(final StudioClip clip, final float keyPos, final int joint) {
    final int k = Math.clamp(Math.round(keyPos), 0, clip.keyframeCount() - 1);
    final int lo = Math.max(0, k - 1);
    final int hi = Math.min(clip.keyframeCount() - 1, k + 1);
    for(int i = lo; i <= hi; i++) {
      if(!isFiniteVec3(clip.keyframes.get(i).pose.euler[joint])) {
        return false;
      }
    }
    return true;
  }

  private static boolean isFiniteVec3(final float[] v) {
    return v != null && v.length >= 3 && Float.isFinite(v[0]) && Float.isFinite(v[1]) && Float.isFinite(v[2]);
  }

  private static boolean hasOtherActiveChannels(final StudioCorrectionLayer.CorrectiveKeyframe kf, final int excludedJoint) {
    if(kf.hasRootOffset || kf.hasWeaponPos || kf.hasWeaponRot
      || kf.weaponAttachMode == StudioCorrectionLayer.WeaponAttachMode.HAND_RELATIVE) {
      return true;
    }
    for(int j = 0; j < kf.activeJoints.length; j++) {
      if(j != excludedJoint && kf.activeJoints[j]) {
        return true;
      }
    }
    return false;
  }

  private static boolean hasNeighborActiveJoint(final StudioCorrectionLayer layer, final int kfIndex, final int joint) {
    for(int i = 0; i < layer.keyframes.size(); i++) {
      if(i != kfIndex && layer.keyframes.get(i).activeJoints[joint]) {
        return true;
      }
    }
    return false;
  }

  private static int findKeyframeAt(final StudioCorrectionLayer layer, final float keyPos) {
    for(int i = 0; i < layer.keyframes.size(); i++) {
      if(Math.abs(layer.keyframes.get(i).keyPos - keyPos) <= 1e-4f) {
        return i;
      }
    }
    return -1;
  }

  private static void addNeutralFenceIfNeeded(
    final StudioCorrectionLayer trial,
    final ReplaySampler beforeSampler,
    final StudioRig rig,
    final int fenceKey,
    final int joint,
    final boolean beforeSide,
    final List<KeyEdit> edits
  ) {
    if(fenceKey < 0 || fenceKey >= beforeSampler.keyCount()) {
      return;
    }
    // Only add a fence if there is no existing keyframe at or beyond fenceKey on this side.
    for(final var kf : trial.keyframes) {
      if(beforeSide ? kf.keyPos <= fenceKey + 1e-4f : kf.keyPos >= fenceKey - 1e-4f) {
        return;
      }
    }
    final StudioPose p = new StudioPose(rig.jointCount);
    beforeSampler.sample(fenceKey, p);
    final var fence = new StudioCorrectionLayer.CorrectiveKeyframe(fenceKey, p, rig.jointCount);
    fence.activeJoints[joint] = true;
    trial.keyframes.add(fence);
    edits.add(new KeyEdit(fenceKey, rig.names[joint], joint, "ROTATION_SPIKE",
      "insert neutral fence key", p.euler[joint], p.euler[joint], true));
  }

  /**
   * Solves for an authored quaternion {@code Q_auth} such that {@code slerp(qNative, Q_auth, weight) == qTarget}.
   * Returns {@code null} if {@code Q_auth} would require turning past {@value #STRENGTH_REPRESENTABLE_MAX_DEG}°.
   */
  static Quaterniond solveAuthoredForWeight(final Quaterniond qNative, final Quaterniond qTarget, final float weight) {
    if(weight >= 1f - 1e-4f) {
      return new Quaterniond(qTarget).normalize();
    }
    if(weight <= 1e-4f) {
      return null;
    }
    // Delta = qNative^-1 * qTarget, canonicalized to shortest hemisphere (w >= 0).
    final Quaterniond delta = new Quaterniond(qNative).conjugate().mul(qTarget).normalize();
    if(delta.w < 0) {
      delta.set(-delta.x, -delta.y, -delta.z, -delta.w);
    }
    final double sinHalf = StrictMath.sqrt(delta.x * delta.x + delta.y * delta.y + delta.z * delta.z);
    final double angleRad = 2.0 * StrictMath.atan2(sinHalf, delta.w);
    final double requiredDeg = StrictMath.toDegrees(angleRad) / weight;
    if(!Double.isFinite(requiredDeg) || requiredDeg > STRENGTH_REPRESENTABLE_MAX_DEG) {
      return null;
    }
    if(sinHalf < 1e-12) {
      return new Quaterniond(qNative).normalize();
    }
    final double halfAuth = (angleRad / weight) * 0.5;
    final double s = StrictMath.sin(halfAuth) / sinHalf;
    final Quaterniond deltaAuth = new Quaterniond(delta.x * s, delta.y * s, delta.z * s, StrictMath.cos(halfAuth)).normalize();
    return new Quaterniond(qNative).mul(deltaAuth).normalize();
  }

  private static Quaterniond localQuat(final ReplaySampler sampler, final int jointCount, final float keyPos, final int joint) {
    final StudioPose pose = new StudioPose(jointCount);
    sampler.sample(keyPos, pose);
    final float[] e = pose.euler[joint];
    return new Quaterniond().setFromNormalized(ReplaySampler.eulerMatrix(e[0], e[1], e[2])).normalize();
  }

  private static double eulerGeodesicDeg(final float[] a, final float[] b) {
    final Quaterniond qa = new Quaterniond().setFromNormalized(ReplaySampler.eulerMatrix(a[0], a[1], a[2])).normalize();
    final Quaterniond qb = new Quaterniond().setFromNormalized(ReplaySampler.eulerMatrix(b[0], b[1], b[2])).normalize();
    return geodesicDeg(qa, qb);
  }

  private static double geodesicDeg(final Quaterniond a, final Quaterniond b) {
    final double dot = Math.min(1.0, Math.abs(a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w));
    return StrictMath.toDegrees(2.0 * StrictMath.acos(dot));
  }

  private static void copyLayerInto(final StudioCorrectionLayer src, final StudioCorrectionLayer dst) {
    final StudioCorrectionLayer copy = src.copy();
    dst.keyframes.clear();
    dst.keyframes.addAll(copy.keyframes);
    dst.strength = copy.strength;
    dst.holdPose = copy.holdPose;
    dst.blendRangeEnabled = copy.blendRangeEnabled;
    dst.blendInStart = copy.blendInStart;
    dst.blendInEnd = copy.blendInEnd;
    dst.blendOutStart = copy.blendOutStart;
    dst.blendOutEnd = copy.blendOutEnd;
    dst.easing = copy.easing;
  }

  private static String formatEuler(final float[] e) {
    if(e == null || e.length < 3) {
      return "(none)";
    }
    return String.format(Locale.ROOT, "[%.2f°, %.2f°, %.2f°]", e[0], e[1], e[2]);
  }

  private static String hashPlan(
    final String layerId,
    final String analysisFp,
    final List<KeyEdit> edits,
    final List<SkippedItem> skipped,
    final String proposedId
  ) {
    try {
      final MessageDigest md = MessageDigest.getInstance("SHA-256");
      putHash(md, "stage2-autofix-plan-v1");
      putHash(md, layerId);
      putHash(md, analysisFp);
      putHash(md, proposedId);
      putHash(md, Integer.toString(edits.size()));
      for(final KeyEdit e : edits) {
        putHash(md, e.recipe());
        putHash(md, e.action());
        putHash(md, e.jointName());
        putHash(md, Float.toString(e.keyPos()));
        putHash(md, Boolean.toString(e.fenceKey()));
        putHash(md, Arrays.toString(e.oldEuler()));
        putHash(md, Arrays.toString(e.newEuler()));
      }
      putHash(md, Integer.toString(skipped.size()));
      for(final SkippedItem s : skipped) {
        putHash(md, s.findingId());
        putHash(md, s.code());
        putHash(md, s.reason());
      }
      final byte[] digest = md.digest();
      final StringBuilder sb = new StringBuilder(digest.length * 2);
      for(final byte b : digest) {
        sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
      }
      return sb.toString();
    } catch(final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void putHash(final MessageDigest md, final String value) {
    final byte[] bytes = (value == null ? "" : value).getBytes(StandardCharsets.UTF_8);
    md.update(Integer.toString(bytes.length).getBytes(StandardCharsets.UTF_8));
    md.update((byte)':');
    md.update(bytes);
    md.update((byte)'\n');
  }
}
