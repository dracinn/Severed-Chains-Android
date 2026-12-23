package legend.game.posestudio;

/**
 * Logical body regions for non-destructive animation correction tracks and scoped editing.
 */
public enum BodyRegion {
  FULL_BODY("Full body"),
  HIPS_ROOT("Hips and root"),
  SPINE_TORSO("Spine and torso"),
  HEAD("Head"),
  LEFT_ARM("Left arm and hand"),
  RIGHT_ARM("Right arm and hand"),
  LEFT_LEG("Left leg and foot"),
  RIGHT_LEG("Right leg and foot"),
  WEAPON_POS("Weapon position"),
  WEAPON_ROT("Weapon rotation");

  public final String label;

  BodyRegion(final String label) {
    this.label = label;
  }

  @Override
  public String toString() {
    return this.label;
  }

  public boolean containsJoint(final String jointName) {
    if(this == FULL_BODY) {
      return true;
    }
    if(jointName == null) {
      return false;
    }
    return switch(this) {
      case HIPS_ROOT -> jointName.equals("Hips");
      case SPINE_TORSO -> jointName.startsWith("Spine");
      case HEAD -> jointName.equals("Neck") || jointName.startsWith("Head");
      case LEFT_ARM -> jointName.startsWith("LeftShoulder") || jointName.startsWith("LeftArm")
        || jointName.startsWith("LeftForeArm") || jointName.startsWith("LeftHand");
      case RIGHT_ARM -> jointName.startsWith("RightShoulder") || jointName.startsWith("RightArm")
        || jointName.startsWith("RightForeArm") || jointName.startsWith("RightHand");
      case LEFT_LEG -> jointName.startsWith("LeftUpLeg") || jointName.startsWith("LeftLeg")
        || jointName.startsWith("LeftFoot") || jointName.startsWith("LeftToe");
      case RIGHT_LEG -> jointName.startsWith("RightUpLeg") || jointName.startsWith("RightLeg")
        || jointName.startsWith("RightFoot") || jointName.startsWith("RightToe");
      default -> false;
    };
  }

  public static BodyRegion forJoint(final String jointName) {
    if(jointName == null) {
      return FULL_BODY;
    }
    for(final BodyRegion r : new BodyRegion[] {HIPS_ROOT, SPINE_TORSO, HEAD, LEFT_ARM, RIGHT_ARM, LEFT_LEG, RIGHT_LEG}) {
      if(r.containsJoint(jointName)) {
        return r;
      }
    }
    return FULL_BODY;
  }
}
