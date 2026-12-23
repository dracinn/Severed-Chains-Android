package legend.game.posestudio;

import org.joml.Matrix3f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * Phase 10: Apply Contacts to Keyframes. For each chosen key position the corrected pose at that position is evaluated, the held contacts are enforced on it ({@link StudioContacts#enforce}: the same
 * {@link StudioIK} chains, never a stretched limb or a moved character), and the joints of the held limbs that changed are written into the existing correction channels as ordinary active joints.
 * Nothing else is authored: no root offset, no weapon flag, no other joint of an existing key. A key whose contact cannot be reached is left as it is and counted, never written stretched.
 * The result is the existing correction format; no contact data is exported and the game needs no IK.
 */
public final class StudioContactApply {
  /** What a run did (or, for a dry run, would do). */
  public record Plan(List<Float> changedExisting, List<Float> newKeys, int alreadyHeld, int unreachable, int skippedNoKey, String firstUnreachableReason) {
    public int affected() {
      return this.changedExisting.size() + this.newKeys.size();
    }
  }

  private static final float ANGLE_EPS_DEG = 1e-2f;

  private StudioContactApply() { }

  /** Key positions of a playback range: every whole key from {@code start} to {@code end} (inclusive). */
  public static List<Float> rangePositions(final int start, final int end) {
    final List<Float> out = new ArrayList<>();
    for(int k = Math.min(start, end); k <= Math.max(start, end); k++) {
      out.add((float) k);
    }
    return out;
  }

  /**
   * Dry run when {@code layer} is a copy; applies to {@code layer} otherwise. {@code allowNewKeys} is false for "selected existing keys": a position with no key is then skipped and counted.
   */
  public static Plan run(
    final StudioRig rig,
    final StudioIK ik,
    final StudioClip clip,
    final StudioCorrectionLayer layer,
    final StudioContacts contacts,
    final List<Float> positions,
    final boolean allowNewKeys,
    final boolean respectLimits,
    final String handJoint
  ) {
    final List<Float> changedExisting = new ArrayList<>();
    final List<Float> newKeys = new ArrayList<>();
    int held = 0;
    int bad = 0;
    int skipped = 0;
    String why = "";
    final List<StudioContacts.Contact> active = contacts.locked();
    final StudioPose nat = new StudioPose(rig.jointCount);
    final StudioPose work = new StudioPose(rig.jointCount);
    final StudioPose before = new StudioPose(rig.jointCount);
    for(final float kp : positions) {
      final StudioCorrectionLayer.CorrectiveKeyframe existing = layer.findAt(kp, StudioKeyOps.COLLISION);
      if(existing == null && !allowNewKeys) {
        skipped++;
        continue;
      }
      clip.sample(kp, nat);
      layer.evaluate(kp, nat, work, 1.0f, rig, handJoint);
      before.set(work);
      final StudioContacts trial = contacts.copy();
      final StudioContacts.Outcome out = trial.enforce(rig, ik, work, p -> shiftOf(rig, p), respectLimits);
      if(out.unreachable() > 0) {
        bad++;
        if(why.isEmpty()) {
          for(final StudioContacts.Contact c : trial.locked()) {
            if(!c.reachable) {
              why = String.format("%s %.1f cm short at key %.1f (%s)", c.limb.label, c.errorM * 100f, kp, c.reason);
              break;
            }
          }
        }
        continue;
      }
      final boolean[] changed = new boolean[rig.jointCount];
      boolean any = false;
      for(final StudioContacts.Contact c : active) {
        final StudioIK.Chain ch = ik.chain(c.limb);
        for(final int j : new int[] {ch.upper, ch.mid, ch.end}) {
          if(differs(work.euler[j], before.euler[j])) {
            changed[j] = true;
            any = true;
          }
        }
      }
      if(!any) {
        held++;
        continue;
      }
      final StudioCorrectionLayer.CorrectiveKeyframe kf;
      if(existing != null) {
        kf = existing;
        changedExisting.add(kp);
      } else {
        kf = new StudioCorrectionLayer.CorrectiveKeyframe(kp, work, rig.jointCount);
        layer.keyframes.add(kf);
        newKeys.add(kp);
      }
      for(int j = 0; j < rig.jointCount; j++) {
        if(changed[j]) {
          kf.pose.euler[j][0] = work.euler[j][0];
          kf.pose.euler[j][1] = work.euler[j][1];
          kf.pose.euler[j][2] = work.euler[j][2];
          kf.activeJoints[j] = true;
        }
      }
    }
    layer.sort();
    return new Plan(changedExisting, newKeys, held, bad, skipped, why);
  }

  /** The scene shift of a pose: root offset, with the floor-lock height when the pose uses floor lock (same rule as the editor and the game's grounding). */
  static Vector3f shiftOf(final StudioRig rig, final StudioPose p) {
    if(p.ground) {
      final Matrix3f[] r = rig.rotations(p.euler);
      return StudioCorrectionLayer.CorrectiveKeyframe.computeGroundShift(rig, r, rig.positions(r), p.rootOffset);
    }
    return new Vector3f(p.rootOffset[0], p.rootOffset[1], p.rootOffset[2]);
  }

  private static boolean differs(final float[] a, final float[] b) {
    return Math.abs(a[0] - b[0]) > ANGLE_EPS_DEG || Math.abs(a[1] - b[1]) > ANGLE_EPS_DEG || Math.abs(a[2] - b[2]) > ANGLE_EPS_DEG;
  }
}
