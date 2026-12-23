package legend.game.posestudio;

import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Reusable analytical two-bone inverse kinematics solver for character limbs in HD Pose Studio.
 * Derives limb chains, rest bone lengths, and local bone-frame math directly from {@link StudioRig}.
 */
public final class StudioIK {
  public enum Limb {
    RIGHT_ARM("Right Arm", "RightArm", "RightForeArm", "RightHand", false),
    LEFT_ARM("Left Arm", "LeftArm", "LeftForeArm", "LeftHand", false),
    RIGHT_LEG("Right Leg", "RightUpLeg", "RightLeg", "RightFoot", true),
    LEFT_LEG("Left Leg", "LeftUpLeg", "LeftLeg", "LeftFoot", true);

    public final String label;
    public final String upperName;
    public final String midName;
    public final String endName;
    public final boolean isLeg;

    Limb(final String label, final String upperName, final String midName, final String endName, final boolean isLeg) {
      this.label = label;
      this.upperName = upperName;
      this.midName = midName;
      this.endName = endName;
      this.isLeg = isLeg;
    }

    @Override
    public String toString() {
      return this.label;
    }
  }

  public static final class Chain {
    public final Limb limb;
    public final int upper;
    public final int mid;
    public final int end;
    public final float len1;
    public final float len2;
    public final Vector3f restDir1;
    public final Vector3f restDir2;

    Chain(final Limb limb, final int upper, final int mid, final int end, final float len1, final float len2, final Vector3f restDir1, final Vector3f restDir2) {
      this.limb = limb;
      this.upper = upper;
      this.mid = mid;
      this.end = end;
      this.len1 = len1;
      this.len2 = len2;
      this.restDir1 = restDir1;
      this.restDir2 = restDir2;
    }
  }

  public static final class SolveResult {
    public boolean solved;
    public boolean reachable;
    public float reachErrorM;
    public final Vector3f targetPos = new Vector3f();
    public final Vector3f actualEndPos = new Vector3f();
    public final Vector3f actualMidPos = new Vector3f();
    public final Vector3f usedPoleDir = new Vector3f();
  }

  private final StudioRig rig;
  private final Chain[] chains = new Chain[Limb.values().length];

  // Reusable scratch math objects (zero-allocation per solve)
  private final Vector3f pUpper = new Vector3f();
  private final Vector3f toTarget = new Vector3f();
  private final Vector3f dir = new Vector3f();
  private final Vector3f bendAxis = new Vector3f();
  private final Vector3f pMidSolved = new Vector3f();
  private final Vector3f effectiveTarget = new Vector3f();
  private final Vector3f u1 = new Vector3f();
  private final Vector3f u2 = new Vector3f();
  private final Vector3f curU1 = new Vector3f();
  private final Vector3f curU2 = new Vector3f();
  private final Vector3f pMidActual = new Vector3f();
  private final Vector3f pEndActual = new Vector3f();
  private final Vector3f tmpVec = new Vector3f();
  private final Matrix3f parentRot = new Matrix3f();
  private final Matrix3f upperFrame = new Matrix3f();
  private final Matrix3f midFrame = new Matrix3f();
  private final Matrix3f endFrame = new Matrix3f();
  private final Matrix3f upperFrameT = new Matrix3f();
  private final Matrix3f midFrameT = new Matrix3f();
  private final Matrix3f endFrameT = new Matrix3f();
  private final Matrix3f curRotUpper = new Matrix3f();
  private final Matrix3f newRotUpper = new Matrix3f();
  private final Matrix3f curRotMid = new Matrix3f();
  private final Matrix3f newRotMid = new Matrix3f();
  private final Matrix3f localMat = new Matrix3f();
  private final Matrix3f qMat = new Matrix3f();
  private final Quaternionf swingQ = new Quaternionf();
  private final Matrix3f swingMat = new Matrix3f();

  public StudioIK(final StudioRig rig) {
    this.rig = rig;
    for(final Limb limb : Limb.values()) {
      final int u = rig.indexOf(limb.upperName);
      final int m = rig.indexOf(limb.midName);
      final int e = rig.indexOf(limb.endName);
      if(u >= 0 && m >= 0 && e >= 0 && rig.parents[m] == u && rig.parents[e] == m) {
        final Vector3f d1 = new Vector3f(rig.pivots[m]).sub(rig.pivots[u]);
        final Vector3f d2 = new Vector3f(rig.pivots[e]).sub(rig.pivots[m]);
        final float l1 = d1.length();
        final float l2 = d2.length();
        if(l1 > 1e-5f && l2 > 1e-5f) {
          this.chains[limb.ordinal()] = new Chain(limb, u, m, e, l1, l2, d1.normalize(), d2.normalize());
        }
      }
    }
  }

  public Chain chain(final Limb limb) {
    return limb == null ? null : this.chains[limb.ordinal()];
  }

  /** Returns the limb whose end effector (hand/foot) is joint {@code j}, or {@code null}. */
  public Limb limbForEndJoint(final int j) {
    for(final Chain c : this.chains) {
      if(c != null && c.end == j) {
        return c.limb;
      }
    }
    return null;
  }

  /** Returns the limb containing joint {@code j} (upper, mid, or end), or {@code null}. */
  public Limb limbForAnyJoint(final int j) {
    for(final Chain c : this.chains) {
      if(c != null && (c.upper == j || c.mid == j || c.end == j)) {
        return c.limb;
      }
    }
    return null;
  }

  /** Computes a stable initial pole direction from the current pose, falling back to anatomical forward/back. */
  public Vector3f inferPoleDirection(final Limb limb, final Vector3f[] modelPositions) {
    final Chain c = this.chain(limb);
    if(c == null) {
      return new Vector3f(0, 0, limb != null && limb.isLeg ? 1 : -1);
    }
    final Vector3f u = modelPositions[c.upper];
    final Vector3f m = modelPositions[c.mid];
    final Vector3f e = modelPositions[c.end];
    final Vector3f ue = new Vector3f(e).sub(u);
    final Vector3f um = new Vector3f(m).sub(u);
    final float ueLen2 = ue.lengthSquared();
    if(ueLen2 > 1e-6f) {
      final float proj = um.dot(ue) / ueLen2;
      um.fma(-proj, ue);
      if(um.lengthSquared() > 1e-5f) {
        return um.normalize();
      }
    }
    final Vector3f fallback = new Vector3f(this.rig.forward);
    if(!limb.isLeg) {
      fallback.negate();
    }
    if(fallback.lengthSquared() < 1e-6f) {
      fallback.set(0, 0, limb.isLeg ? 1 : -1);
    }
    return fallback.normalize();
  }

  /**
   * Solves two-bone analytical IK for {@code limb} in model coordinates (+Y up, metres, before ground/root shift)
   * and writes the resulting Euler angles into {@code pose.euler}.
   *
   * @param targetModelPos target position for the end joint in model coordinates (without ground/root shift)
   * @param poleDir desired bend direction for the middle joint in model coordinates
   * @param respectLimits clamp solved Euler angles to {@link StudioRig} anatomical limits
   * @param maintainOrientation if non-null, preserve this model-space rotation for the end joint
   */
  public void solveModelSpace(
    final Limb limb,
    final StudioPose pose,
    final Vector3f targetModelPos,
    final Vector3f poleDir,
    final boolean respectLimits,
    final Matrix3f maintainOrientation,
    final SolveResult out
  ) {
    out.solved = false;
    final Chain c = this.chain(limb);
    if(c == null) {
      return;
    }

    final Matrix3f[] rot = this.rig.rotations(pose.euler);
    final Vector3f[] pos = this.rig.positions(rot);
    this.pUpper.set(pos[c.upper]);
    out.targetPos.set(targetModelPos);

    final int pIdx = this.rig.parents[c.upper];
    if(pIdx >= 0) {
      this.parentRot.set(rot[pIdx]);
    } else {
      this.parentRot.identity();
    }

    this.toTarget.set(targetModelPos).sub(this.pUpper);
    final float d = this.toTarget.length();
    final float minReach = Math.abs(c.len1 - c.len2) + 1e-4f;
    final float maxReach = (c.len1 + c.len2) - 1e-4f;
    final boolean withinDist = d >= minReach && d <= maxReach;
    final float dClamped = Math.max(minReach, Math.min(maxReach, d));

    if(d > 1e-6f) {
      this.dir.set(this.toTarget).div(d);
    } else {
      this.parentRot.transform(c.restDir1, this.dir);
      if(this.dir.lengthSquared() < 1e-6f) {
        this.dir.set(0, -1, 0);
      } else {
        this.dir.normalize();
      }
    }
    this.effectiveTarget.set(this.pUpper).fma(dClamped, this.dir);

    // Orthogonalize pole direction against target direction
    if(poleDir != null && poleDir.lengthSquared() > 1e-6f) {
      this.bendAxis.set(poleDir).normalize();
    } else {
      this.bendAxis.set(this.rig.forward);
      if(!limb.isLeg) {
        this.bendAxis.negate();
      }
    }
    final float proj = this.bendAxis.dot(this.dir);
    this.bendAxis.fma(-proj, this.dir);
    if(this.bendAxis.lengthSquared() < 1e-6f) {
      this.bendAxis.set(0, 0, limb.isLeg ? 1 : -1);
      this.bendAxis.fma(-this.bendAxis.dot(this.dir), this.dir);
      if(this.bendAxis.lengthSquared() < 1e-6f) {
        this.bendAxis.set(1, 0, 0);
        this.bendAxis.fma(-this.bendAxis.dot(this.dir), this.dir);
      }
    }
    this.bendAxis.normalize();
    out.usedPoleDir.set(this.bendAxis);

    // Law of cosines for upper bone angle relative to target ray
    final double cosAlpha = Math.max(-1.0, Math.min(1.0,
      (c.len1 * (double) c.len1 + dClamped * (double) dClamped - c.len2 * (double) c.len2) / (2.0 * c.len1 * dClamped)));
    final float sinAlpha = (float) Math.sqrt(Math.max(0.0, 1.0 - cosAlpha * cosAlpha));
    this.pMidSolved.set(this.pUpper)
      .fma(c.len1 * (float) cosAlpha, this.dir)
      .fma(c.len1 * sinAlpha, this.bendAxis);

    this.u1.set(this.pMidSolved).sub(this.pUpper).normalize();

    // Rotate upper joint by minimal swing from current upper bone direction to u1
    this.curRotUpper.set(rot[c.upper]);
    this.curRotUpper.transform(c.restDir1, this.curU1).normalize();
    this.swingQ.rotationTo(this.curU1, this.u1);
    this.swingMat.set(this.swingQ);
    this.newRotUpper.set(this.swingMat).mul(this.curRotUpper);

    // Twist upper joint about u1 so the mid hinge axis (midFrame.X) is perpendicular to u2 (zero mid-joint Z bend)
    this.u2.set(this.effectiveTarget).sub(this.pMidSolved);
    if(this.u2.lengthSquared() > 1e-8f) {
      this.u2.normalize();
      this.midFrame.set(this.rig.frame(c.mid));
      final Vector3f midHingeLocal = this.midFrame.getColumn(0, new Vector3f());
      final Vector3f h0 = this.newRotUpper.transform(midHingeLocal, new Vector3f());
      final float hDotU1 = h0.dot(this.u1);
      final Vector3f hPar = new Vector3f(this.u1).mul(hDotU1);
      final Vector3f hPerp = new Vector3f(h0).sub(hPar);
      final float hpLen2 = hPerp.lengthSquared();
      if(hpLen2 > 1e-8f) {
        final Vector3f u1xHp = new Vector3f(this.u1).cross(hPerp);
        final float a = hPerp.dot(this.u2);
        final float b = u1xHp.dot(this.u2);
        final float cVal = -hPar.dot(this.u2);
        final float r = (float) Math.hypot(a, b);
        if(r > 1e-6f) {
          final float ratio = Math.max(-1f, Math.min(1f, cVal / r));
          final float base = (float) Math.atan2(b, a);
          final float delta = (float) Math.acos(ratio);
          final float phi1 = base + delta;
          final float phi2 = base - delta;
          final Vector3f desiredNormal = new Vector3f(this.u1).cross(this.u2);
          final boolean preferPosHinge = Math.abs(this.rig.limitHigh(c.mid, 0)) >= Math.abs(this.rig.limitLow(c.mid, 0));
          if(!preferPosHinge) {
            desiredNormal.negate();
          }
          final Vector3f h1 = new Vector3f(hPar).fma((float) Math.cos(phi1), hPerp).fma((float) Math.sin(phi1), u1xHp);
          final Vector3f h2 = new Vector3f(hPar).fma((float) Math.cos(phi2), hPerp).fma((float) Math.sin(phi2), u1xHp);
          final float phi = h1.dot(desiredNormal) >= h2.dot(desiredNormal) ? phi1 : phi2;
          this.swingQ.fromAxisAngleRad(this.u1, phi);
          this.swingMat.set(this.swingQ);
          this.localMat.set(this.newRotUpper);
          this.newRotUpper.set(this.swingMat).mul(this.localMat);
        }
      }
    }

    this.upperFrame.set(this.rig.frame(c.upper));
    this.upperFrameT.set(this.upperFrame).transpose();
    this.localMat.set(this.parentRot).transpose().mul(this.newRotUpper);
    this.qMat.set(this.upperFrameT).mul(this.localMat).mul(this.upperFrame);
    float[] upperEuler = StudioRig.eulerAngles(this.qMat);
    if(respectLimits) {
      upperEuler = this.rig.clamp(c.upper, upperEuler);
    }
    pose.euler[c.upper][0] = upperEuler[0];
    pose.euler[c.upper][1] = upperEuler[1];
    pose.euler[c.upper][2] = upperEuler[2];

    // Recompute actual upper rotation and mid position after any limit clamp
    this.localMat.set(this.upperFrame)
      .mul(StudioRig.eulerMatrix(upperEuler[0], upperEuler[1], upperEuler[2]))
      .mul(this.upperFrameT);
    this.newRotUpper.set(this.parentRot).mul(this.localMat);
    this.tmpVec.set(this.rig.pivots[c.mid]).sub(this.rig.pivots[c.upper]);
    this.newRotUpper.transform(this.tmpVec);
    this.pMidActual.set(this.pUpper).add(this.tmpVec);

    // Solve mid joint from actual mid position toward effectiveTarget (or targetModelPos when clamped)
    this.u2.set(withinDist ? targetModelPos : this.effectiveTarget).sub(this.pMidActual);
    if(this.u2.lengthSquared() < 1e-8f) {
      this.u2.set(this.u1);
    } else {
      this.u2.normalize();
    }

    this.midFrame.set(this.rig.frame(c.mid));
    this.midFrameT.set(this.midFrame).transpose();
    this.localMat.set(this.midFrame)
      .mul(StudioRig.eulerMatrix(pose.euler[c.mid][0], pose.euler[c.mid][1], pose.euler[c.mid][2]))
      .mul(this.midFrameT);
    this.curRotMid.set(this.newRotUpper).mul(this.localMat);
    this.curRotMid.transform(c.restDir2, this.curU2).normalize();
    this.swingQ.rotationTo(this.curU2, this.u2);
    this.swingMat.set(this.swingQ);
    this.newRotMid.set(this.swingMat).mul(this.curRotMid);

    this.localMat.set(this.newRotUpper).transpose().mul(this.newRotMid);
    this.qMat.set(this.midFrameT).mul(this.localMat).mul(this.midFrame);
    float[] midEuler = StudioRig.eulerAngles(this.qMat);
    if(respectLimits) {
      midEuler = this.rig.clamp(c.mid, midEuler);
    }
    pose.euler[c.mid][0] = midEuler[0];
    pose.euler[c.mid][1] = midEuler[1];
    pose.euler[c.mid][2] = midEuler[2];

    // Recompute actual mid rotation and end position
    this.localMat.set(this.midFrame)
      .mul(StudioRig.eulerMatrix(midEuler[0], midEuler[1], midEuler[2]))
      .mul(this.midFrameT);
    this.newRotMid.set(this.newRotUpper).mul(this.localMat);
    this.tmpVec.set(this.rig.pivots[c.end]).sub(this.rig.pivots[c.mid]);
    this.newRotMid.transform(this.tmpVec);
    this.pEndActual.set(this.pMidActual).add(this.tmpVec);

    // Optional end-effector orientation preservation
    if(maintainOrientation != null) {
      this.endFrame.set(this.rig.frame(c.end));
      this.endFrameT.set(this.endFrame).transpose();
      this.localMat.set(this.newRotMid).transpose().mul(maintainOrientation);
      this.qMat.set(this.endFrameT).mul(this.localMat).mul(this.endFrame);
      float[] endEuler = StudioRig.eulerAngles(this.qMat);
      if(respectLimits) {
        endEuler = this.rig.clamp(c.end, endEuler);
      }
      pose.euler[c.end][0] = endEuler[0];
      pose.euler[c.end][1] = endEuler[1];
      pose.euler[c.end][2] = endEuler[2];
    }

    out.actualMidPos.set(this.pMidActual);
    out.actualEndPos.set(this.pEndActual);
    out.reachErrorM = this.pEndActual.distance(targetModelPos);
    out.reachable = withinDist && out.reachErrorM <= 5e-3f;
    out.solved = true;
  }
}
