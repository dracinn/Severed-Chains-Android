package legend.game.posestudio;

import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Non-destructive corrective animation layer evaluated on top of an immutable {@link StudioClip}.
 * Supports per-joint, per-region, full-body, and weapon corrections, plus Milestone 3 blend ranges and easing.
 */
public final class StudioCorrectionLayer {
  public enum Scope {
    SELECTED_JOINTS("Selected joints only"),
    SELECTED_REGION("Selected body region"),
    FULL_BODY("Full-body correction"),
    WEAPON_ONLY("Weapon-only correction"),
    BODY_AND_WEAPON("Combined body and weapon"),
    /** Phase 8.1G (battle clips): moves the whole figure only. The key carries a root offset and nothing else: no joint (Hips rotation included) and no weapon flag is activated. */
    ROOT_TRANSLATION_ONLY("Root translation only");

    public final String label;

    Scope(final String label) {
      this.label = label;
    }

    @Override
    public String toString() {
      return this.label;
    }
  }

  public enum Easing {
    LINEAR("Linear"),
    SMOOTHSTEP("Smoothstep");

    public final String label;

    Easing(final String label) {
      this.label = label;
    }

    @Override
    public String toString() {
      return this.label;
    }
  }

  public enum WeaponAttachMode {
    NATIVE("Native part"),
    WORLD("Authored world"),
    HAND_RELATIVE("Hand-relative");

    public final String label;

    WeaponAttachMode(final String label) {
      this.label = label;
    }

    @Override
    public String toString() {
      return this.label;
    }
  }

  public static final class CorrectiveKeyframe {
    public float keyPos;
    public final StudioPose pose;
    public final boolean[] activeJoints;
    public boolean hasRootOffset;
    public boolean hasWeaponPos;
    public boolean hasWeaponRot;
    public WeaponAttachMode weaponAttachMode = WeaponAttachMode.WORLD;
    public float[] handRelPos = new float[3];
    public float[] handRelEuler = new float[3];

    public CorrectiveKeyframe(final float keyPos, final StudioPose pose, final int jointCount) {
      this.keyPos = keyPos;
      this.pose = pose.copy();
      this.activeJoints = new boolean[jointCount];
    }

    public CorrectiveKeyframe copy() {
      final CorrectiveKeyframe c = new CorrectiveKeyframe(this.keyPos, this.pose, this.activeJoints.length);
      System.arraycopy(this.activeJoints, 0, c.activeJoints, 0, this.activeJoints.length);
      c.hasRootOffset = this.hasRootOffset;
      c.hasWeaponPos = this.hasWeaponPos;
      c.hasWeaponRot = this.hasWeaponRot;
      c.weaponAttachMode = this.weaponAttachMode;
      c.handRelPos = this.handRelPos.clone();
      c.handRelEuler = this.handRelEuler.clone();
      return c;
    }

    /** Captures the current pose's weapon transform relative to {@code handJointName} in source coordinates. */
    public void captureHandRelative(final StudioRig rig, final String handJointName) {
      final int h = rig.indexOf(handJointName);
      if(h < 0) {
        return;
      }
      final Matrix3f[] rot = rig.rotations(this.pose.euler);
      final Vector3f[] pos = rig.positions(rot);
      final Vector3f shift = this.pose.ground ? computeGroundShift(rig, rot, pos, this.pose.rootOffset) : new Vector3f(this.pose.rootOffset[0], this.pose.rootOffset[1], this.pose.rootOffset[2]);
      final Vector3f handWorldPos = new Vector3f(pos[h]).add(shift);
      final Matrix3f handInv = new Matrix3f(rot[h]).transpose();
      final Vector3f relP = handInv.transform(new Vector3f(this.pose.weaponPos[0], this.pose.weaponPos[1], this.pose.weaponPos[2]).sub(handWorldPos));
      final Matrix3f wRot = StudioRig.eulerMatrix(this.pose.weaponEuler[0], this.pose.weaponEuler[1], this.pose.weaponEuler[2]);
      final Matrix3f relR = new Matrix3f(handInv).mul(wRot);
      this.handRelPos = new float[] {relP.x, relP.y, relP.z};
      this.handRelEuler = StudioRig.eulerAngles(relR);
    }

    static Vector3f computeGroundShift(final StudioRig rig, final Matrix3f[] rot, final Vector3f[] pos, final float[] rootOffset) {
      final float[] skinPos = new float[rig.vertexCount * 3];
      rig.skin(rot, pos, skinPos, null);
      return groundShift(rig, skinPos, rootOffset);
    }

    /** The same shift from an already skinned pose (Phase 12B.2: diagnostics skin once per sample and reuse it). */
    static Vector3f groundShift(final StudioRig rig, final float[] skinPos, final float[] rootOffset) {
      float restMinY = Float.MAX_VALUE;
      for(int i = 1; i < rig.restPositions.length; i += 3) {
        restMinY = Math.min(restMinY, rig.restPositions[i]);
      }
      float low = Float.MAX_VALUE;
      for(int i = 1; i < skinPos.length; i += 3) {
        low = Math.min(low, skinPos[i]);
      }
      return new Vector3f(rootOffset[0], restMinY - low, rootOffset[2]);
    }

    public boolean hasAnyJointInRegion(final StudioRig rig, final BodyRegion region) {
      for(int j = 0; j < this.activeJoints.length; j++) {
        if(this.activeJoints[j] && region.containsJoint(rig.names[j])) {
          return true;
        }
      }
      if(region == BodyRegion.HIPS_ROOT && this.hasRootOffset) {
        return true;
      }
      if(region == BodyRegion.WEAPON_POS && this.hasWeaponPos) {
        return true;
      }
      if(region == BodyRegion.WEAPON_ROT && this.hasWeaponRot) {
        return true;
      }
      return false;
    }
  }

  public final List<CorrectiveKeyframe> keyframes = new ArrayList<>();

  // Milestone 3 blending parameters (default: 100% strength, hold-pose/full range)
  public float blendInStart = 0f;
  public float blendInEnd = 0f;
  public float blendOutStart = 0f;
  public float blendOutEnd = 0f;
  public float strength = 1.0f;
  public Easing easing = Easing.SMOOTHSTEP;
  public boolean holdPose = false;
  public boolean blendRangeEnabled = false;

  private final Quaternionf q0 = new Quaternionf();
  private final Quaternionf q1 = new Quaternionf();
  private final Matrix3f tmpMat = new Matrix3f();

  public StudioCorrectionLayer copy() {
    final StudioCorrectionLayer c = new StudioCorrectionLayer();
    for(final CorrectiveKeyframe kf : this.keyframes) {
      c.keyframes.add(kf.copy());
    }
    c.blendInStart = this.blendInStart;
    c.blendInEnd = this.blendInEnd;
    c.blendOutStart = this.blendOutStart;
    c.blendOutEnd = this.blendOutEnd;
    c.strength = this.strength;
    c.easing = this.easing;
    c.holdPose = this.holdPose;
    c.blendRangeEnabled = this.blendRangeEnabled;
    return c;
  }

  public void set(final StudioCorrectionLayer other) {
    this.keyframes.clear();
    for(final CorrectiveKeyframe kf : other.keyframes) {
      this.keyframes.add(kf.copy());
    }
    this.blendInStart = other.blendInStart;
    this.blendInEnd = other.blendInEnd;
    this.blendOutStart = other.blendOutStart;
    this.blendOutEnd = other.blendOutEnd;
    this.strength = other.strength;
    this.easing = other.easing;
    this.holdPose = other.holdPose;
    this.blendRangeEnabled = other.blendRangeEnabled;
  }

  public CorrectiveKeyframe findAt(final float keyPos, final float tolerance) {
    CorrectiveKeyframe best = null;
    float bestDist = tolerance;
    for(final CorrectiveKeyframe kf : this.keyframes) {
      final float d = Math.abs(kf.keyPos - keyPos);
      if(d <= bestDist) {
        bestDist = d;
        best = kf;
      }
    }
    return best;
  }

  public CorrectiveKeyframe insertOrUpdate(
    final float keyPos,
    final StudioPose currentPose,
    final StudioPose nativePose,
    final StudioRig rig,
    final Scope scope,
    final BodyRegion region,
    final int selectedJoint
  ) {
    CorrectiveKeyframe kf = this.findAt(keyPos, 0.05f);
    if(kf == null) {
      kf = new CorrectiveKeyframe(keyPos, currentPose, rig.jointCount);
      this.keyframes.add(kf);
      this.keyframes.sort(Comparator.comparingDouble(k -> k.keyPos));
    } else {
      kf.pose.set(currentPose);
    }
    applyScopeFlags(kf, currentPose, nativePose, rig, scope, region, selectedJoint);
    return kf;
  }

  private static void applyScopeFlags(
    final CorrectiveKeyframe kf,
    final StudioPose currentPose,
    final StudioPose nativePose,
    final StudioRig rig,
    final Scope scope,
    final BodyRegion region,
    final int selectedJoint
  ) {
    switch(scope) {
      case SELECTED_JOINTS -> {
        if(selectedJoint == PoseStudioView.WEAPON) {
          kf.hasWeaponPos = true;
          kf.hasWeaponRot = true;
        } else if(selectedJoint >= 0 && selectedJoint < rig.jointCount) {
          kf.activeJoints[selectedJoint] = true;
        }
        // Also capture any other joints that differ from nativePose
        for(int j = 0; j < rig.jointCount; j++) {
          if(differs(currentPose.euler[j], nativePose.euler[j])) {
            kf.activeJoints[j] = true;
          }
        }
      }
      case SELECTED_REGION -> {
        if(region == BodyRegion.WEAPON_POS) {
          kf.hasWeaponPos = true;
        } else if(region == BodyRegion.WEAPON_ROT) {
          kf.hasWeaponRot = true;
        } else {
          for(int j = 0; j < rig.jointCount; j++) {
            if(region.containsJoint(rig.names[j])) {
              kf.activeJoints[j] = true;
            }
          }
          if(region == BodyRegion.HIPS_ROOT) {
            kf.hasRootOffset = true;
          }
        }
      }
      case FULL_BODY -> {
        java.util.Arrays.fill(kf.activeJoints, true);
        kf.hasRootOffset = true;
      }
      case WEAPON_ONLY -> {
        kf.hasWeaponPos = true;
        kf.hasWeaponRot = true;
      }
      case BODY_AND_WEAPON -> {
        java.util.Arrays.fill(kf.activeJoints, true);
        kf.hasRootOffset = true;
        kf.hasWeaponPos = true;
        kf.hasWeaponRot = true;
      }
      case ROOT_TRANSLATION_ONLY -> kf.hasRootOffset = true;   // no joint, no weapon flag: only the root offset is authored
    }
  }

  private static boolean differs(final float[] a, final float[] b) {
    return Math.abs(a[0] - b[0]) > 1e-2f || Math.abs(a[1] - b[1]) > 1e-2f || Math.abs(a[2] - b[2]) > 1e-2f;
  }

  /**
   * Phase 8.1F.3A (battle domain only): Bake Grips records the whole solved pose as a FULL_BODY / root-offset key, which replays as "every joint is authored" and carries a root offset the battle
   * runtime does not replay. For a battle clip the baked key is narrowed to what the grip solve actually changed: only joints whose solved rotation differs from the native clip are active (every other joint
   * stays production in the game) and the root-offset flag is dropped when the solve left the root where the native clip has it. Field clips keep the unnarrowed behaviour.
   */
  public static void narrowBakedBattleKey(final CorrectiveKeyframe kf, final StudioPose solved, final StudioPose nativePose) {
    for(int j = 0; j < kf.activeJoints.length; j++) {
      kf.activeJoints[j] = differs(solved.euler[j], nativePose.euler[j]);
    }
    final float[] a = solved.rootOffset, b = nativePose.rootOffset;
    if(Math.abs(a[0] - b[0]) <= 1e-5f && Math.abs(a[1] - b[1]) <= 1e-5f && Math.abs(a[2] - b[2]) <= 1e-5f) {
      kf.hasRootOffset = false;
    }
    // Phase 8.1F.3C.2: an unedited weapon is not an override either (on a production baseline a flagged weapon would freeze the production carry as an absolute pose). A solved weapon that differs from
    // the baseline weapon keeps its flags exactly as before.
    final boolean posSame = Math.abs(solved.weaponPos[0] - nativePose.weaponPos[0]) <= 1e-5f && Math.abs(solved.weaponPos[1] - nativePose.weaponPos[1]) <= 1e-5f && Math.abs(solved.weaponPos[2] - nativePose.weaponPos[2]) <= 1e-5f;
    final boolean rotSame = !differs(solved.weaponEuler, nativePose.weaponEuler);
    if(posSame && rotSame) {
      kf.hasWeaponPos = false;
      kf.hasWeaponRot = false;
    }
  }

  public boolean removeAt(final float keyPos, final float tolerance) {
    final CorrectiveKeyframe kf = this.findAt(keyPos, tolerance);
    return kf != null && this.keyframes.remove(kf);
  }

  public void sort() {
    this.keyframes.sort(Comparator.comparingDouble(k -> k.keyPos));
  }

  /** Computes the blend weight [0..1] at {@code keyPos} using strength, blend-in/out ranges, and easing. */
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
   * Evaluates the correction layer onto {@code outPose} (which initially holds {@code nativePose}),
   * interpolating between corrective keyframes and blending by {@code weight}.
   */
  public void evaluate(final float keyPos, final StudioPose nativePose, final StudioPose outPose, final float weight) {
    this.evaluate(keyPos, nativePose, outPose, weight, null, "RightHand");
  }

  /**
   * Evaluates the correction layer onto {@code outPose}, including persistent {@link WeaponAttachMode#HAND_RELATIVE}
   * reconstruction against the final evaluated HD hand transform when {@code rig} is provided.
   */
  public void evaluate(final float keyPos, final StudioPose nativePose, final StudioPose outPose, final float weight, final StudioRig rig, final String handJointName) {
    this.evaluate(keyPos, nativePose, outPose, weight, rig, handJointName, null, null, false, false);
  }

  /** Blended battle playback uses the independent weapon track written to the v1 correction. */
  void evaluateBattle(final float keyPos, final StudioClip clip, final StudioPose baseline, final StudioPose outPose,
                      final float weight, final StudioRig rig, final StudioWeapon weapon) {
    evaluateBattle(keyPos,clip,baseline,outPose,weight,rig,weapon,false);
  }

  void evaluateBattle(float keyPos,StudioClip clip,StudioPose baseline,StudioPose outPose,float weight,
                      StudioRig rig,StudioWeapon weapon,boolean diagnostic) {
    this.evaluate(keyPos, baseline, outPose, weight, rig, weapon == null ? "RightHand" : weapon.handJoint, clip, weapon, false, diagnostic);
  }

  /** Field v1 adds a visual displacement to the native hips and grounds only an active root track. */
  void evaluateField(final float keyPos, final StudioPose baseline, final StudioPose outPose,
                     final float weight, final StudioRig rig, final String handJointName) {
    evaluateField(keyPos,baseline,outPose,weight,rig,handJointName,false);
  }

  void evaluateField(float keyPos,StudioPose baseline,StudioPose outPose,float weight,
                     StudioRig rig,String handJointName,boolean diagnostic) {
    this.evaluate(keyPos, baseline, outPose, weight, rig, handJointName, null, null, true, diagnostic);
  }

  boolean jointUsesBetweenFrameKey(final float frame, final int joint) {
    if(this.keyframes.isEmpty() || this.blendWeightAt(frame) <= 1e-4f) {
      return false;
    }
    this.sort();
    final KeySpan span = this.keySpan(this.keyframes, frame);
    return span.fraction() < 1f && isActiveBetweenFrames(span.first(), joint)
      || span.fraction() > 0f && isActiveBetweenFrames(span.last(), joint);
  }

  private static boolean isActiveBetweenFrames(final CorrectiveKeyframe key, final int joint) {
    return key.activeJoints[joint] && Math.abs(key.keyPos - Math.round(key.keyPos)) > 1e-4f;
  }

  private record KeySpan(CorrectiveKeyframe first, CorrectiveKeyframe last, float fraction) { }

  private KeySpan keySpan(final List<CorrectiveKeyframe> track, final float keyPos) {
    final int n = track.size();
    CorrectiveKeyframe k0 = track.get(0);
    CorrectiveKeyframe k1 = track.get(n - 1);
    float t = 0f;
    if(keyPos <= k0.keyPos) {
      k1 = k0;
    } else if(keyPos >= k1.keyPos) {
      k0 = k1;
    } else {
      for(int i = 0; i < n - 1; i++) {
        final CorrectiveKeyframe a = track.get(i);
        final CorrectiveKeyframe b = track.get(i + 1);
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
    return new KeySpan(k0, k1, t);
  }

  private void evaluate(final float keyPos, final StudioPose nativePose, final StudioPose outPose, final float weight,
                        final StudioRig rig, final String handJointName, final StudioClip battleClip, final StudioWeapon battleWeapon,
                        final boolean fieldReplay, final boolean diagnostic) {
    outPose.set(nativePose);
    if(fieldReplay) {
      outPose.ground = false;
    }
    if(this.keyframes.isEmpty() || weight <= 1e-4f) {
      return;
    }
    this.sort();
    final KeySpan body = this.keySpan(this.keyframes, keyPos);
    final CorrectiveKeyframe k0 = body.first(), k1 = body.last();
    final float t = body.fraction();

    final float[] corrEuler = new float[3];
    for(int j = 0; j < outPose.euler.length; j++) {
      final boolean a0 = k0.activeJoints[j];
      final boolean a1 = k1.activeJoints[j];
      if(!a0 && !a1) {
        continue;
      }
      final float[] e0 = a0 ? k0.pose.euler[j] : nativePose.euler[j];
      final float[] e1 = a1 ? k1.pose.euler[j] : nativePose.euler[j];
      if(diagnostic) {
        slerpDiagnosticBlend(nativePose.euler[j], e0, e1, t, weight, outPose.euler[j]);
      } else {
        slerpEuler(e0, e1, t, corrEuler);
        if(weight >= 1f - 1e-4f) {
          outPose.euler[j][0] = corrEuler[0];
          outPose.euler[j][1] = corrEuler[1];
          outPose.euler[j][2] = corrEuler[2];
        } else {
          slerpEuler(nativePose.euler[j], corrEuler, weight, outPose.euler[j]);
        }
      }
    }

    if(fieldReplay && (k0.hasRootOffset || k1.hasRootOffset)) {
      for(int k = 0; k < 3; k++) {
        final float r0 = k0.hasRootOffset ? k0.pose.rootOffset[k] : 0f;
        final float r1 = k1.hasRootOffset ? k1.pose.rootOffset[k] : 0f;
        outPose.rootOffset[k] += (r0 + (r1 - r0) * t) * weight;
      }
      outPose.ground = weight >= 0.5f && (t < 0.5f ? k0.pose.ground : k1.pose.ground);
    } else if(k0.hasRootOffset || k1.hasRootOffset) {
      final float[] r0 = k0.hasRootOffset ? k0.pose.rootOffset : nativePose.rootOffset;
      final float[] r1 = k1.hasRootOffset ? k1.pose.rootOffset : nativePose.rootOffset;
      for(int k = 0; k < 3; k++) {
        final float c = r0[k] + (r1[k] - r0[k]) * t;
        outPose.rootOffset[k] = nativePose.rootOffset[k] + (c - nativePose.rootOffset[k]) * weight;
      }
      outPose.ground = weight >= 0.5f ? (t < 0.5f ? k0.pose.ground : k1.pose.ground) : nativePose.ground;
    }

    final boolean battle = battleClip != null;
    final String holder = battle ? ProductionBaseline.capturedHolderAt(battleClip, keyPos) : null;
    if(holder != null && !holder.isEmpty() && battleWeapon != null && nativePose.weaponVisible) {
      previewNativeCarry(rig, battleWeapon, holder, nativePose, outPose);
    }
    final List<CorrectiveKeyframe> track = battle ? this.keyframes.stream().filter(k -> k.hasWeaponPos || k.hasWeaponRot).toList() : List.of();
    final KeySpan weaponSpan = battle ? (track.isEmpty() ? null : this.keySpan(track, keyPos)) : body;
    if(weaponSpan == null) {
      return;
    }
    final CorrectiveKeyframe w0 = weaponSpan.first(), w1 = weaponSpan.last();
    final boolean pos = affectsWeapon(w0, w0.hasWeaponPos, battle) || affectsWeapon(w1, w1.hasWeaponPos, battle);
    final boolean rot = affectsWeapon(w0, w0.hasWeaponRot, battle) || affectsWeapon(w1, w1.hasWeaponRot, battle);
    if(!pos && !rot) {
      if(!battle && !fieldReplay) {
        for(int k = 0; k < 3; k++) {
          outPose.weaponPos[k] = nativePose.weaponPos[k] + (outPose.rootOffset[k] - nativePose.rootOffset[k]);
        }
      }
      return;
    }
    if(holder != null && !holder.equals(handJointName)
      && (w0.weaponAttachMode == WeaponAttachMode.HAND_RELATIVE || w1.weaponAttachMode == WeaponAttachMode.HAND_RELATIVE)) {
      return;
    }
    final float weaponT = weaponSpan.fraction();
    final float[] wp0 = new float[3], wr0 = new float[3], wp1 = new float[3], wr1 = new float[3];
    resolveWeaponTarget(w0, outPose.weaponPos, nativePose.weaponEuler, outPose, rig, handJointName, fieldReplay, wp0, wr0);
    resolveWeaponTarget(w1, outPose.weaponPos, nativePose.weaponEuler, outPose, rig, handJointName, fieldReplay, wp1, wr1);
    if(pos) {
      for(int k = 0; k < 3; k++) {
        final float c = wp0[k] + (wp1[k] - wp0[k]) * weaponT;
        outPose.weaponPos[k] += (c - outPose.weaponPos[k]) * weight;
      }
      if(!battle && !fieldReplay) {
        outPose.weaponVisible = weight >= 0.5f ? (weaponT < 0.5f ? w0.pose.weaponVisible : w1.pose.weaponVisible) : nativePose.weaponVisible;
      }
    }
    if(rot) {
      if(diagnostic) {
        slerpDiagnosticBlend(nativePose.weaponEuler, wr0, wr1, weaponT, weight, outPose.weaponEuler);
      } else {
        slerpEuler(wr0, wr1, weaponT, corrEuler);
        slerpEuler(nativePose.weaponEuler, corrEuler, weight, outPose.weaponEuler);
      }
    }
    if(fieldReplay && weight >= 0.5f) {
      outPose.weaponVisible &= weaponT < 0.5f ? w0.pose.weaponVisible : w1.pose.weaponVisible;
    }
  }

  private static boolean affectsWeapon(final CorrectiveKeyframe key, final boolean component, final boolean battle) {
    return (!battle || key.weaponAttachMode != WeaponAttachMode.NATIVE) && (component || key.weaponAttachMode == WeaponAttachMode.HAND_RELATIVE);
  }

  /** The retained carried matrix supplies the shaft's orientation and position. Native travel along it is preserved. */
  private static void previewNativeCarry(final StudioRig rig, final StudioWeapon weapon, final String holder,
                                         final StudioPose baseline, final StudioPose outPose) {
    final int right = rig.indexOf("RightHand"), left = rig.indexOf("LeftHand");
    if(right < 0 || left < 0) {
      return;
    }
    final int hand = "RightHand".equals(holder) ? right : left;
    final Vector3f palm = new Vector3f(weapon.handPoint);
    if(hand == left) {
      final Vector3f normal = new Vector3f(rig.pivots[left]).sub(rig.pivots[right]).normalize();
      final Vector3f mid = new Vector3f(rig.pivots[right]).add(rig.pivots[left]).mul(0.5f);
      palm.fma(-2f * new Vector3f(palm).sub(mid).dot(normal), normal);
    }
    palm.sub(rig.pivots[hand]);
    final Matrix3f[] baseRot = rig.rotations(baseline.euler), outRot = rig.rotations(outPose.euler);
    final Vector3f before = baseRot[hand].transform(new Vector3f(palm)).add(rig.positions(baseRot)[hand]).add(new Vector3f(baseline.rootOffset));
    final Vector3f delta = outRot[hand].transform(palm).add(rig.positions(outRot)[hand]).add(new Vector3f(outPose.rootOffset)).sub(before);
    final float[] e = baseline.weaponEuler;
    final Vector3f axis = StudioRig.eulerMatrix(e[0], e[1], e[2]).transform(new Vector3f(weapon.shaftAxisSource)).normalize();
    delta.fma(-delta.dot(axis), axis);
    outPose.weaponPos[0] += delta.x;
    outPose.weaponPos[1] += delta.y;
    outPose.weaponPos[2] += delta.z;
  }

  private static void resolveWeaponTarget(
    final CorrectiveKeyframe kf,
    final float[] nativePos,
    final float[] nativeEuler,
    final StudioPose evaluatedBodyPose,
    final StudioRig rig,
    final String handJointName,
    final boolean fieldReplay,
    final float[] outPos,
    final float[] outEuler
  ) {
    if(kf.weaponAttachMode == WeaponAttachMode.NATIVE) {
      System.arraycopy(nativePos, 0, outPos, 0, 3);
      System.arraycopy(nativeEuler, 0, outEuler, 0, 3);
      return;
    }
    if(kf.weaponAttachMode == WeaponAttachMode.HAND_RELATIVE && rig != null) {
      final int h = rig.indexOf(handJointName);
      if(h >= 0) {
        final Matrix3f[] rot = rig.rotations(evaluatedBodyPose.euler);
        final Vector3f[] pos = rig.positions(rot);
        final Vector3f shift = evaluatedBodyPose.ground
          ? CorrectiveKeyframe.computeGroundShift(rig, rot, pos, evaluatedBodyPose.rootOffset)
          : new Vector3f(evaluatedBodyPose.rootOffset[0], evaluatedBodyPose.rootOffset[1], evaluatedBodyPose.rootOffset[2]);
        final Vector3f handWorldPos = new Vector3f(pos[h]).add(shift);
        final Vector3f wp = rot[h].transform(new Vector3f(kf.handRelPos[0], kf.handRelPos[1], kf.handRelPos[2])).add(handWorldPos);
        final Matrix3f wr = new Matrix3f(rot[h]).mul(StudioRig.eulerMatrix(kf.handRelEuler[0], kf.handRelEuler[1], kf.handRelEuler[2]));
        final float[] we = StudioRig.eulerAngles(wr);
        outPos[0] = wp.x; outPos[1] = wp.y; outPos[2] = wp.z;
        outEuler[0] = we[0]; outEuler[1] = we[1]; outEuler[2] = we[2];
        return;
      }
    }
    System.arraycopy(fieldReplay || kf.hasWeaponPos ? kf.pose.weaponPos : nativePos, 0, outPos, 0, 3);
    System.arraycopy(fieldReplay || kf.hasWeaponRot ? kf.pose.weaponEuler : nativeEuler, 0, outEuler, 0, 3);
  }

  private static void slerpDiagnosticBlend(final float[] nativeEuler, final float[] a, final float[] b,
                                           final float t, final float weight, final float[] out) {
    final org.joml.Quaterniond qa = new org.joml.Quaterniond().setFromNormalized(StudioRig.eulerMatrix(a[0], a[1], a[2])).normalize();
    final org.joml.Quaterniond corr;
    if(t <= 1e-4f || (a[0] == b[0] && a[1] == b[1] && a[2] == b[2])) {
      corr = qa;
    } else if(t >= 1f - 1e-4f) {
      corr = new org.joml.Quaterniond().setFromNormalized(StudioRig.eulerMatrix(b[0], b[1], b[2])).normalize();
    } else {
      final org.joml.Quaterniond qb = new org.joml.Quaterniond().setFromNormalized(StudioRig.eulerMatrix(b[0], b[1], b[2])).normalize();
      corr = qa.slerp(qb, t);
    }
    if(weight >= 1f - 1e-4f) {
      ReplaySampler.toEuler(corr, out);
      return;
    }
    if(weight <= 1e-4f) {
      out[0] = nativeEuler[0];
      out[1] = nativeEuler[1];
      out[2] = nativeEuler[2];
      return;
    }
    final org.joml.Quaterniond qn = new org.joml.Quaterniond().setFromNormalized(StudioRig.eulerMatrix(nativeEuler[0], nativeEuler[1], nativeEuler[2])).normalize();
    ReplaySampler.toEuler(qn.slerp(corr, weight), out);
  }

  private void slerpEuler(final float[] a, final float[] b, final float t, final float[] out) {
    if(t <= 1e-4f || (a[0] == b[0] && a[1] == b[1] && a[2] == b[2])) {
      out[0] = a[0];
      out[1] = a[1];
      out[2] = a[2];
      return;
    }
    if(t >= 1f - 1e-4f) {
      out[0] = b[0];
      out[1] = b[1];
      out[2] = b[2];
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
}
