package legend.game.submap.fieldparty;

import org.joml.Matrix3f;
import org.joml.Vector3f;

/**
 * Anatomical arm correction shared by every HD pipeline that has shoulder, elbow and wrist points (the rigged field characters and Dart's native-part skin).
 * Works in whatever frame the caller supplies (all vectors must be in that frame) and returns three rotations that the caller applies in order: the shoulder
 * rotation about the shoulder (to the whole arm), the elbow rotation about the elbow (forearm and hand) and the wrist rotation about the wrist (hand).
 * Signs: abduction + swings the upper arm toward the outside of the body, flexion + toward the front, elbow flexion + closes the elbow, rotations are right-handed about the limb.
 */
public final class ArmPose {
  private ArmPose() { }

  public static Matrix3f rot(final Vector3f axis, final float degrees) {
    if(degrees == 0 || axis.lengthSquared() < 1e-12f) {
      return new Matrix3f();
    }
    final Vector3f a = new Vector3f(axis).normalize();
    return new Matrix3f().rotation((float)Math.toRadians(degrees), a.x, a.y, a.z);
  }

  /** Axis about which a positive angle swings direction u toward target t (falls back when they are parallel). */
  private static Vector3f swingAxis(final Vector3f u, final Vector3f t, final Vector3f fallback) {
    final Vector3f a = new Vector3f(u).cross(t);
    return a.lengthSquared() < 0.04f * u.lengthSquared() * t.lengthSquared() ? new Vector3f(fallback) : a.normalize();
  }

  /** @return {shoulder, elbow, wrist} rotations in the caller's frame. */
  public static Matrix3f[] solve(final Vector3f shoulder, final Vector3f elbow, final Vector3f wrist, final Vector3f outward, final Vector3f front, final Vector3f up, final PoseCorrections.Arm a) {
    final Vector3f u1 = new Vector3f(elbow).sub(shoulder).normalize();
    final Vector3f u2 = new Vector3f(wrist).sub(elbow).normalize();
    // shoulder: twist about the upper arm, then flexion toward the front, then abduction toward the outside
    final Matrix3f sh = rot(swingAxis(u1, outward, front), a.abduction()).mul(rot(swingAxis(u1, front, up), a.flexion())).mul(rot(u1, a.rotation()));
    final Vector3f u1p = new Vector3f(sh.transform(new Vector3f(u1)));
    final Vector3f u2p = new Vector3f(sh.transform(new Vector3f(u2)));
    // elbow: closes the angle between the upper arm and the forearm
    Vector3f n = new Vector3f(u1p).cross(u2p);
    n = n.lengthSquared() < 0.01f ? new Vector3f(outward) : n.normalize();
    final Matrix3f el = rot(n, a.elbowFlexion());
    final Vector3f u2pp = new Vector3f(el.transform(new Vector3f(u2p)));
    // wrist: twist about the forearm and bend in the elbow plane
    final Matrix3f wr = rot(n, a.wristFlexion()).mul(rot(u2pp, a.wristRotation()));
    return new Matrix3f[] {sh, el, wr};
  }
}
