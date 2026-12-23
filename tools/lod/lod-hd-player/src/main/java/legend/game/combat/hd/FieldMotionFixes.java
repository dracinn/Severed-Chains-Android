package legend.game.combat.hd;

import org.joml.Matrix3f;
import org.joml.Vector3f;

/**
 * Default corrections for defects in the native field animations that the PS1 block models hide and an HD body shows. Shared by the Player and
 * HD Pose Studio so that every user's model gets them; a user's own saved corrections are applied afterwards and win.
 *
 * <p>Works on joint mappings (native part rotation x rotation base, model frame) of a rig with standard joint names. A rig without the joints a
 * correction needs is left as it is.</p>
 */
public final class FieldMotionFixes {
  /** Past this much turn of a hand about its forearm the native hand block is spun, not posed. */
  private static final float HAND_FLIP = (float)Math.toRadians(140);
  /** How far outward Rose's right toe points once her walk or run leg is straightened. */
  private static final float TOE_OUT = (float)Math.toRadians(8);
  private static final int WALK = 1;
  private static final int RUN = 2;
  /** Curl of finger segments 1 to 3 around the sword handle. */
  private static final float[] SWORD_CURL = {55, 85, 55};
  /** Centre of the handle from the knuckles, in lengths of the index finger's first two segments: along the fingers, then toward the palm. */
  private static final float GRIP_ALONG = -0.157f;
  private static final float GRIP_PALM = 1.43f;
  private static final String[] FINGERS = {"Index", "Middle", "Ring", "Pinky"};

  private FieldMotionFixes() { }

  /**
   * @param familyId field family of the model
   * @param weapon the form's weapon ({@code "none"} when unarmed)
   * @param slot native animation slot, or -1 when unknown
   */
  public static void apply(final String familyId, final String weapon, final int slot, final String[] names, final int[] parents, final Vector3f[] pivots, final Matrix3f[] mappings) {
    if(familyId == null || names == null) {
      return;
    }
    // Only the right wrist of the unarmed walk is flipped in the game's data. The axe clips turn the wrists this far on purpose.
    if("kongol-field".equals(familyId) && "none".equals(weapon) && slot == WALK) {
      unflipHand("Right", names, parents, pivots, mappings);
    }
    if("rose-field".equals(familyId) && "none".equals(weapon) && (slot == WALK || slot == RUN)) {
      straightenRightLeg(names, parents, pivots, mappings);
    }
    if("dart-field".equals(familyId) && FieldFamilyCatalog.WEAPON_SWORD.equals(weapon)) {
      curlRightHand(names, parents, pivots, mappings);
    }
  }

  /**
   * Where the centre of the sword handle belongs in the curled right hand, or null when the rig has no usable fingers.
   *
   * @param positions posed joint positions in model units
   * @param scale model units per rig unit
   */
  public static Vector3f swordGrip(final String[] names, final Vector3f[] pivots, final Matrix3f[] mappings, final Vector3f[] positions, final float scale) {
    final Hand hand = hand(names, pivots);
    if(hand == null) {
      return null;
    }
    final int second = index(names, "RightHandIndex2");
    final int third = index(names, "RightHandIndex3");
    if(third < 0) {
      return null;
    }
    final int first = index(names, "RightHandIndex1");
    final float length = (pivots[second].distance(pivots[first]) + pivots[third].distance(pivots[second])) * scale;
    final Vector3f knuckles = new Vector3f();
    int count = 0;
    for(final String finger : FINGERS) {
      final int joint = index(names, "RightHand" + finger + '1');
      if(joint >= 0) {
        knuckles.add(positions[joint]);
        count++;
      }
    }
    final Vector3f along = mappings[hand.joint].transform(new Vector3f(hand.along)).normalize();
    final Vector3f palm = mappings[hand.joint].transform(new Vector3f(hand.palm)).normalize();
    return knuckles.div(count).add(along.mul(GRIP_ALONG * length)).add(palm.mul(GRIP_PALM * length));
  }

  /** Rest directions of the right hand: the joint itself, along the fingers, out of the palm and the knuckle line the fingers curl about. */
  private record Hand(int joint, Vector3f along, Vector3f palm, Vector3f axis) { }

  private static Hand hand(final String[] names, final Vector3f[] pivots) {
    final int joint = index(names, "RightHand");
    final int first = index(names, "RightHandIndex1");
    final int second = index(names, "RightHandIndex2");
    final int pinky = index(names, "RightHandPinky1");
    if(joint < 0 || first < 0 || second < 0 || pinky < 0) {
      return null;
    }
    final Vector3f along = new Vector3f(pivots[second]).sub(pivots[first]);
    if(!usable(along)) {
      return null;
    }
    along.normalize();
    final Vector3f knuckles = new Vector3f(pivots[pinky]).sub(pivots[first]);
    knuckles.sub(new Vector3f(along).mul(knuckles.dot(along)));
    if(!usable(knuckles)) {
      return null;
    }
    knuckles.normalize();
    final Vector3f palm = new Vector3f(along).cross(knuckles).normalize();
    final Vector3f axis = new Vector3f(knuckles);
    if(new Vector3f(axis).cross(along).dot(palm) < 0) {
      axis.negate();
    }
    return new Hand(joint, along, palm, axis);
  }

  private static void curlRightHand(final String[] names, final int[] parents, final Vector3f[] pivots, final Matrix3f[] mappings) {
    final Hand hand = hand(names, pivots);
    if(hand == null) {
      return;
    }
    final Vector3f axis = mappings[hand.joint].transform(new Vector3f(hand.axis)).normalize();
    for(final String finger : FINGERS) {
      for(int segment = 1; segment <= SWORD_CURL.length; segment++) {
        final int joint = index(names, "RightHand" + finger + segment);
        if(joint >= 0) {
          turn(joint, new Matrix3f().rotation((float)Math.toRadians(SWORD_CURL[segment - 1]), axis.x, axis.y, axis.z), parents, mappings);
        }
      }
    }
  }

  /**
   * The native walk and run twist the right knee inward, so the bent shin swings in behind the other leg. The stride is kept: the shin only loses
   * its extra sideways lean, thigh and shin are twisted to face forward, and the toe points slightly out. Model frame: the actor faces -Z.
   */
  private static void straightenRightLeg(final String[] names, final int[] parents, final Vector3f[] pivots, final Matrix3f[] mappings) {
    final int upLeg = index(names, "RightUpLeg");
    final int leg = index(names, "RightLeg");
    final int foot = index(names, "RightFoot");
    final int toe = toe(names, "Right");
    if(upLeg < 0 || leg < 0 || foot < 0 || toe < 0) {
      return;
    }
    final Vector3f front = restFront(names, pivots);
    if(front == null) {
      return;
    }
    final Vector3f thigh = mappings[upLeg].transform(new Vector3f(pivots[leg]).sub(pivots[upLeg]));
    final Vector3f shin = mappings[leg].transform(new Vector3f(pivots[foot]).sub(pivots[leg]));
    if(!usable(thigh) || !usable(shin)) {
      return;
    }
    thigh.normalize();
    shin.normalize();
    // The shin leans sideways only as far as the thigh does.
    final float down = (float)Math.hypot(shin.y, shin.z);
    final float rest = (float)Math.sqrt(Math.max(0.0f, 1.0f - thigh.x * thigh.x));
    if(down < 1e-6f) {
      return;
    }
    final Vector3f straight = new Vector3f(thigh.x, shin.y / down * rest, shin.z / down * rest).normalize();
    turn(leg, new Matrix3f().rotation(new org.joml.Quaternionf().rotationTo(shin, straight)), parents, mappings);
    faceForward(mappings[upLeg], thigh, front);
    faceForward(mappings[leg], straight, front);
    final Vector3f toes = mappings[foot].transform(new Vector3f(pivots[toe]).sub(pivots[foot]));
    // Heading 0 is forward; positive is toward the other foot.
    final float inward = (float)Math.atan2(toes.x, -toes.z);
    turn(foot, new Matrix3f().rotationY(inward + TOE_OUT), parents, mappings);
  }

  /** Twists one limb segment about its own axis until its front faces forward; the joints below keep their places. */
  private static void faceForward(final Matrix3f mapping, final Vector3f axis, final Vector3f restFront) {
    final Vector3f front = mapping.transform(new Vector3f(restFront));
    front.sub(new Vector3f(axis).mul(front.dot(axis)));
    final Vector3f goal = new Vector3f(0, 0, -1);
    goal.sub(new Vector3f(axis).mul(goal.dot(axis)));
    if(usable(front) && usable(goal)) {
      mapping.set(new Matrix3f().rotation(new org.joml.Quaternionf().rotationTo(front.normalize(), goal.normalize())).mul(mapping));
    }
  }

  /** Which way the model itself faces at rest: the level direction of its toes, both feet together so their splay cancels. */
  private static Vector3f restFront(final String[] names, final Vector3f[] pivots) {
    final Vector3f front = new Vector3f();
    for(final String side : new String[] {"Left", "Right"}) {
      final int foot = index(names, side + "Foot");
      final int toe = toe(names, side);
      if(foot >= 0 && toe >= 0) {
        front.add(pivots[toe]).sub(pivots[foot]);
      }
    }
    front.y = 0.0f;
    return usable(front) ? front.normalize() : null;
  }

  /** The toe joint furthest from the foot that the rig has. */
  private static int toe(final String[] names, final String side) {
    final int end = index(names, side + "Toe_End");
    return end >= 0 ? end : index(names, side + "ToeBase");
  }

  private static void unflipHand(final String side, final String[] names, final int[] parents, final Vector3f[] pivots, final Matrix3f[] mappings) {
    final int hand = index(names, side + "Hand");
    final int fore = index(names, side + "ForeArm");
    if(hand < 0 || fore < 0) {
      return;
    }
    final Vector3f axis = new Vector3f(pivots[hand]).sub(pivots[fore]);
    if(!usable(axis)) {
      return;
    }
    axis.normalize();
    final var relative = new org.joml.Quaternionf().setFromNormalized(new Matrix3f(mappings[fore]).transpose().mul(mappings[hand]));
    float twist = 2f * (float)Math.atan2(relative.x * axis.x + relative.y * axis.y + relative.z * axis.z, relative.w);
    while(twist > Math.PI) {
      twist -= (float)(2.0 * Math.PI);
    }
    while(twist < -Math.PI) {
      twist += (float)(2.0 * Math.PI);
    }
    if(Math.abs(twist) <= HAND_FLIP) {
      return;
    }
    final Vector3f worldAxis = mappings[fore].transform(new Vector3f(axis)).normalize();
    turn(hand, new Matrix3f().rotation(-Math.copySign((float)Math.PI, twist), worldAxis.x, worldAxis.y, worldAxis.z), parents, mappings);
  }

  /** Turns a joint and everything below it. */
  private static void turn(final int root, final Matrix3f rotation, final int[] parents, final Matrix3f[] mappings) {
    for(int joint = 0; joint < mappings.length; joint++) {
      for(int above = joint; above >= 0; above = parents[above]) {
        if(above == root) {
          mappings[joint].set(new Matrix3f(rotation).mul(mappings[joint]));
          break;
        }
      }
    }
  }

  private static boolean usable(final Vector3f v) {
    return v.isFinite() && v.lengthSquared() > 1e-12f;
  }

  private static int index(final String[] names, final String name) {
    for(int i = 0; i < names.length; i++) {
      if(name.equals(names[i])) {
        return i;
      }
    }
    return -1;
  }
}
