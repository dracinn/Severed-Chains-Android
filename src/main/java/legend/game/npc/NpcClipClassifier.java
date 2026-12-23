package legend.game.npc;

import legend.game.types.Keyframe0c;
import legend.game.types.TmdAnimationFile;
import org.joml.Quaternionfc;
import org.joml.Vector3d;
import org.joml.Vector3fc;

import java.util.List;
import java.util.Objects;

/** Classifies native actor-local poses without relying on an animation slot or script. */
public final class NpcClipClassifier {
  private static final List<String> UPPER = List.of("Hips", "Spine1", "Neck", "LeftArm", "LeftForeArm", "LeftHand",
    "RightArm", "RightForeArm", "RightHand");

  public enum ClipClass { STAND_IDLE, LOCOMOTION_CYCLE, GESTURE_OR_STORY }

  /** Distances are in native units, angles in degrees, and Z correlation in [-1, 1]. */
  public record Metrics(int keyCount, boolean valid, boolean upright, double height, double leftFootTravel,
                        double rightFootTravel, double leftFootZSpan, double rightFootZSpan, double footZCorrelation,
                        double endpointFootDistance, double maxInteriorFootStep, double endpointRotationDeg, double maxInteriorRotationDeg,
                        double maxUpperRotationDeg) { }

  public record Analysis(ClipClass clipClass, Metrics metrics) { }

  private NpcClipClassifier() { }

  public static ClipClass classify(final NpcAnalysisProfile profile, final TmdAnimationFile clip) {
    return classify(profile, Objects.requireNonNull(clip).partTransforms_10);
  }

  public static ClipClass classify(final NpcAnalysisProfile profile, final Keyframe0c[][] keys) {
    return analyze(profile, keys).clipClass;
  }

  public static Analysis analyze(final NpcAnalysisProfile profile, final Keyframe0c[][] keys) {
    Objects.requireNonNull(profile);
    Objects.requireNonNull(keys);
    if(keys.length == 0) return invalid(keys.length);

    final var drivers = profile.drivers();
    final int hipsPart = drivers.get("Hips");
    final int neckPart = drivers.get("Neck");
    final int leftThigh = drivers.get("LeftUpLeg"), rightThigh = drivers.get("RightUpLeg");
    final int leftKnee = drivers.get("LeftLeg"), rightKnee = drivers.get("RightLeg");
    final int leftFoot = drivers.get("LeftFoot"), rightFoot = drivers.get("RightFoot");
    final int[] parts = drivers.values().stream().mapToInt(Integer::intValue).toArray();
    final int[] upper = UPPER.stream().mapToInt(drivers::get).toArray();
    final var left = new FootMotion();
    final var right = new FootMotion();
    boolean upright = true;
    double heightSum = 0, maxUpperRotation = 0, maxInteriorRotation = 0;
    double leftMean = 0, rightMean = 0, leftVariance = 0, rightVariance = 0, covariance = 0;
    for(int i = 0; i < keys.length; i++) {
      final Keyframe0c[] pose = keys[i];
      if(pose == null || pose.length != profile.partCount()) return invalid(keys.length);
      for(final int part : parts) {
        if(pose[part] == null || !pose[part].translate_06.isFinite() || !pose[part].quat.isFinite()
          || !(normSquared(pose[part].quat) > 0)) return invalid(keys.length);
        if(i > 0) maxInteriorRotation = Math.max(maxInteriorRotation, angle(keys[i - 1][part].quat, pose[part].quat));
      }
      final var hips = pose[hipsPart].translate_06;
      final var neck = pose[neckPart].translate_06;
      final var lThigh = pose[leftThigh].translate_06;
      final var rThigh = pose[rightThigh].translate_06;
      final var lFoot = pose[leftFoot].translate_06;
      final var rFoot = pose[rightFoot].translate_06;
      final double torso = distance(hips, neck);
      final double lLeg = distance(lThigh, pose[leftKnee].translate_06) + distance(pose[leftKnee].translate_06, lFoot);
      final double rLeg = distance(rThigh, pose[rightKnee].translate_06) + distance(pose[rightKnee].translate_06, rFoot);
      heightSum += torso + Math.max(lLeg, rLeg);
      // Match NpcFieldBinding.upright: native +Y is down, with at least one extended leg.
      upright &= (double)hips.y - neck.y > 0.7 * torso
        && ((double)lFoot.y - lThigh.y > 0.8 * lLeg || (double)rFoot.y - rThigh.y > 0.8 * rLeg);
      left.add(lFoot, hips, i);
      right.add(rFoot, hips, i);
      final double l = left.last.z - leftMean, r = right.last.z - rightMean;
      leftMean += l / (i + 1);
      rightMean += r / (i + 1);
      leftVariance += l * (left.last.z - leftMean);
      rightVariance += r * (right.last.z - rightMean);
      covariance += l * (right.last.z - rightMean);
      for(final int part : upper) {
        maxUpperRotation = Math.max(maxUpperRotation, angle(keys[0][part].quat, pose[part].quat));
      }
    }

    final double height = heightSum / keys.length;
    if(!(height > 0)) return invalid(keys.length);
    final double correlation = leftVariance > 0 && rightVariance > 0
      ? Math.clamp(covariance / Math.sqrt(leftVariance * rightVariance), -1.0, 1.0) : 0;
    double endpointRotation = 0;
    for(final int part : parts) {
      endpointRotation = Math.max(endpointRotation, angle(keys[0][part].quat, keys[keys.length - 1][part].quat));
    }
    final Metrics metrics = new Metrics(keys.length, true, upright, height, left.min.distance(left.max),
      right.min.distance(right.max), left.max.z - left.min.z, right.max.z - right.min.z, correlation,
      Math.max(left.first.distance(left.last), right.first.distance(right.last)), Math.max(left.maxStep, right.maxStep),
      endpointRotation, maxInteriorRotation, maxUpperRotation);
    return new Analysis(decide(metrics), metrics);
  }

  private static ClipClass decide(final Metrics m) {
    if(!m.upright) return ClipClass.GESTURE_OR_STORY;
    if(m.leftFootTravel < 0.03 * m.height && m.rightFootTravel < 0.03 * m.height && m.maxUpperRotationDeg < 20) {
      return ClipClass.STAND_IDLE;
    }
    // Native loops may omit a duplicated end key. The seam must be comparable to an interior step.
    if(m.keyCount >= 4 && m.leftFootZSpan >= 0.10 * m.height && m.rightFootZSpan >= 0.10 * m.height
      && m.footZCorrelation <= -0.65 && m.endpointFootDistance <= Math.min(0.45 * m.height, 1.25 * m.maxInteriorFootStep)
      && m.endpointRotationDeg <= Math.min(95, Math.max(45, 1.25 * m.maxInteriorRotationDeg))) return ClipClass.LOCOMOTION_CYCLE;
    return ClipClass.GESTURE_OR_STORY;
  }

  private static Analysis invalid(final int count) {
    return new Analysis(ClipClass.GESTURE_OR_STORY, new Metrics(count, false, false, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0));
  }

  private static double distance(final Vector3fc a, final Vector3fc b) {
    return Vector3d.distance(a.x(), a.y(), a.z(), b.x(), b.y(), b.z());
  }

  private static double normSquared(final Quaternionfc q) {
    return dot(q, q);
  }

  private static double dot(final Quaternionfc a, final Quaternionfc b) {
    return (double)a.x() * b.x() + (double)a.y() * b.y() + (double)a.z() * b.z() + (double)a.w() * b.w();
  }

  private static double angle(final Quaternionfc a, final Quaternionfc b) {
    final double cosine = Math.abs(dot(a, b)) / Math.sqrt(normSquared(a) * normSquared(b));
    return Math.toDegrees(2 * Math.acos(Math.min(1, cosine)));
  }

  private static final class FootMotion {
    private final Vector3d first = new Vector3d(), last = new Vector3d();
    private final Vector3d min = new Vector3d(Double.POSITIVE_INFINITY), max = new Vector3d(Double.NEGATIVE_INFINITY);
    private double maxStep;

    private void add(final Vector3fc foot, final Vector3fc hips, final int index) {
      final double x = (double)foot.x() - hips.x(), y = (double)foot.y() - hips.y(), z = (double)foot.z() - hips.z();
      if(index > 0) this.maxStep = Math.max(this.maxStep, this.last.distance(x, y, z));
      else this.first.set(x, y, z);
      this.last.set(x, y, z);
      this.min.min(this.last);
      this.max.max(this.last);
    }
  }
}
