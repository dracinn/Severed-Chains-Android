package legend.game.posestudio;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.joml.Matrix3f;
import org.joml.Vector3f;

/**
 * Generic two-handed weapon grip constraint system for HD Pose Studio.
 * Stores primary and secondary hand grips in weapon-local coordinates and solves
 * hand-driven or weapon-driven constraints using {@link StudioIK}.
 */
public final class StudioWeaponConstraint {
  public enum Mode {
    FREE("Free Weapon", "Position and rotate the weapon independently."),
    SINGLE_HAND("Single-Hand Attachment", "Primary hand drives the weapon via hand-relative offset."),
    TWO_HAND_HAND_DRIVEN("Two-Hand Grip — Hand Driven", "Primary hand drives the weapon; secondary arm follows via IK."),
    TWO_HAND_WEAPON_DRIVEN("Two-Hand Grip — Weapon Driven", "Weapon drives both hands via IK.");

    public final String label;
    public final String tooltip;

    Mode(final String label, final String tooltip) {
      this.label = label;
      this.tooltip = tooltip;
    }

    @Override
    public String toString() {
      return this.label;
    }
  }

  public static final class Grip {
    public StudioIK.Limb limb;
    public boolean locked;
    public boolean captured;
    public boolean maintainOrientation = true;
    public final Vector3f relPosM = new Vector3f();
    public final Vector3f relEulerDeg = new Vector3f();
    public final Vector3f basePoleDir = new Vector3f(0, 0, -1);
    public float poleRollDeg;

    // Last solve diagnostics
    public boolean solved;
    public boolean reachable = true;
    public float posErrorM;
    public float orientErrorDeg;
    public final Vector3f lastTargetWorld = new Vector3f();
    public final Vector3f lastActualWorld = new Vector3f();

    public Grip(final StudioIK.Limb limb) {
      this.limb = limb;
    }

    /** Orientation error above which a grip that was asked to keep its hand orientation is reported as not holding it (typically the wrist limit clamped it). */
    public static final float ORIENT_TOLERANCE_DEG = 2f;

    /** True when orientation is not being kept, or the last solve kept it within {@link #ORIENT_TOLERANCE_DEG}. {@link #reachable} stays position-only. */
    public boolean orientationHeld() {
      return !this.maintainOrientation || this.orientErrorDeg <= ORIENT_TOLERANCE_DEG;
    }

    /** Honest status text: position and orientation are reported separately; "OK" means the hand is at the grip point and, if Keep Orient is on, within tolerance. */
    public String statusText() {
      if(!this.captured) {
        return "not captured";
      }
      if(!this.locked) {
        return "unlocked";
      }
      final String pos = String.format("%.1fcm", this.posErrorM * 100f);
      if(!this.reachable) {
        return String.format("CLAMP pos %s, orient %.0f°", pos, this.orientErrorDeg);
      }
      if(!this.maintainOrientation) {
        return String.format("OK pos %s, orient free", pos);
      }
      return this.orientationHeld() ? String.format("OK pos %s, orient %.0f°", pos, this.orientErrorDeg) : String.format("POS OK %s, ORIENT OFF %.0f°", pos, this.orientErrorDeg);
    }

    public Grip copy() {
      final Grip g = new Grip(this.limb);
      g.locked = this.locked;
      g.captured = this.captured;
      g.maintainOrientation = this.maintainOrientation;
      g.relPosM.set(this.relPosM);
      g.relEulerDeg.set(this.relEulerDeg);
      g.basePoleDir.set(this.basePoleDir);
      g.poleRollDeg = this.poleRollDeg;
      g.solved = this.solved;
      g.reachable = this.reachable;
      g.posErrorM = this.posErrorM;
      g.orientErrorDeg = this.orientErrorDeg;
      g.lastTargetWorld.set(this.lastTargetWorld);
      g.lastActualWorld.set(this.lastActualWorld);
      return g;
    }

    public void reset() {
      this.locked = false;
      this.captured = false;
      this.relPosM.set(0, 0, 0);
      this.relEulerDeg.set(0, 0, 0);
      this.poleRollDeg = 0f;
      this.solved = false;
      this.reachable = true;
      this.posErrorM = 0f;
      this.orientErrorDeg = 0f;
    }

    /** Computes target hand world position (metres, +Y up) from weapon transform. */
    public void targetWorld(final Vector3f weaponPos, final Matrix3f weaponRot, final Vector3f outPos, final Matrix3f outRot) {
      weaponRot.transform(this.relPosM, outPos).add(weaponPos);
      outRot.set(weaponRot).mul(StudioRig.eulerMatrix(this.relEulerDeg.x, this.relEulerDeg.y, this.relEulerDeg.z));
    }
  }

  public Mode mode = Mode.SINGLE_HAND;
  public Grip primary = new Grip(StudioIK.Limb.RIGHT_ARM);
  public Grip secondary = new Grip(StudioIK.Limb.LEFT_ARM);

  private final StudioIK.SolveResult tmpIkRes = new StudioIK.SolveResult();
  private final Vector3f tmpPos = new Vector3f();
  private final Vector3f tmpTargetModel = new Vector3f();
  private final Matrix3f tmpWRot = new Matrix3f();
  private final Matrix3f tmpHandRot = new Matrix3f();
  private final Matrix3f tmpRelRot = new Matrix3f();

  public StudioWeaponConstraint copy() {
    final StudioWeaponConstraint c = new StudioWeaponConstraint();
    c.mode = this.mode;
    c.primary = this.primary.copy();
    c.secondary = this.secondary.copy();
    return c;
  }

  public void set(final StudioWeaponConstraint other) {
    this.mode = other.mode;
    this.primary = other.primary.copy();
    this.secondary = other.secondary.copy();
  }

  public boolean isTwoHandedActive() {
    return this.mode == Mode.TWO_HAND_HAND_DRIVEN || this.mode == Mode.TWO_HAND_WEAPON_DRIVEN;
  }

  public boolean hasAnyData() {
    return this.mode != Mode.SINGLE_HAND || this.primary.captured || this.secondary.captured;
  }

  /** Swaps primary and secondary hands while preserving each grip's captured relationship if assigned. */
  public void setPrimaryLimb(final StudioIK.Limb limb) {
    if(limb == null || limb.isLeg || this.primary.limb == limb) {
      return;
    }
    if(this.secondary.limb == limb) {
      final Grip oldPrimary = this.primary;
      this.primary = this.secondary;
      this.secondary = oldPrimary;
    } else {
      this.primary.limb = limb;
      this.primary.reset();
    }
  }

  public void setSecondaryLimb(final StudioIK.Limb limb) {
    if(limb == null || limb.isLeg || this.secondary.limb == limb || this.primary.limb == limb) {
      return;
    }
    this.secondary.limb = limb;
    this.secondary.reset();
  }

  /**
   * Captures the current rigid relationship between {@code grip.limb}'s end joint (hand) and the weapon
   * without altering the visible pose or weapon transform.
   */
  public boolean captureGrip(final Grip grip, final StudioRig rig, final StudioIK ik, final StudioPose pose, final Vector3f shift) {
    final StudioIK.Chain chain = ik.chain(grip.limb);
    if(chain == null) {
      return false;
    }
    final Matrix3f[] rot = rig.rotations(pose.euler);
    final Vector3f[] pos = rig.positions(rot);
    final Vector3f handWorld = new Vector3f(pos[chain.end]).add(shift);
    final Vector3f weaponPos = new Vector3f(pose.weaponPos[0], pose.weaponPos[1], pose.weaponPos[2]);
    this.tmpWRot.set(StudioRig.eulerMatrix(pose.weaponEuler[0], pose.weaponEuler[1], pose.weaponEuler[2]));
    final Matrix3f wInv = new Matrix3f(this.tmpWRot).transpose();

    wInv.transform(new Vector3f(handWorld).sub(weaponPos), grip.relPosM);
    final float[] relEuler = StudioRig.eulerAngles(new Matrix3f(wInv).mul(rot[chain.end]));
    grip.relEulerDeg.set(relEuler[0], relEuler[1], relEuler[2]);
    grip.basePoleDir.set(ik.inferPoleDirection(grip.limb, pos));
    grip.poleRollDeg = 0f;
    grip.captured = true;
    grip.locked = true;
    grip.solved = true;
    grip.reachable = true;
    grip.posErrorM = 0f;
    grip.orientErrorDeg = 0f;
    grip.lastTargetWorld.set(handWorld);
    grip.lastActualWorld.set(handWorld);
    return true;
  }

  /**
   * Applies the active two-handed constraint mode onto {@code pose}.
   * In {@link Mode#TWO_HAND_WEAPON_DRIVEN}, the weapon transform is authoritative and both locked arms solve via IK.
   * In {@link Mode#TWO_HAND_HAND_DRIVEN}, the primary hand drives the weapon and the secondary arm solves via IK.
   */
  public void solve(final StudioRig rig, final StudioIK ik, final StudioPose pose, final Vector3f shift, final boolean respectLimits) {
    if(!this.isTwoHandedActive()) {
      return;
    }
    if(this.mode == Mode.TWO_HAND_HAND_DRIVEN) {
      if(this.primary.captured && this.primary.locked) {
        final StudioIK.Chain pc = ik.chain(this.primary.limb);
        if(pc != null) {
          final Matrix3f[] rot = rig.rotations(pose.euler);
          final Vector3f[] pos = rig.positions(rot);
          final Vector3f handWorld = new Vector3f(pos[pc.end]).add(shift);
          this.tmpRelRot.set(StudioRig.eulerMatrix(this.primary.relEulerDeg.x, this.primary.relEulerDeg.y, this.primary.relEulerDeg.z));
          final Matrix3f newWRot = new Matrix3f(rot[pc.end]).mul(new Matrix3f(this.tmpRelRot).transpose());
          final Vector3f newWPos = new Vector3f(handWorld).sub(newWRot.transform(new Vector3f(this.primary.relPosM)));
          pose.weaponPos[0] = newWPos.x;
          pose.weaponPos[1] = newWPos.y;
          pose.weaponPos[2] = newWPos.z;
          final float[] we = StudioRig.eulerAngles(newWRot);
          pose.weaponEuler[0] = we[0];
          pose.weaponEuler[1] = we[1];
          pose.weaponEuler[2] = we[2];
          this.primary.solved = true;
          this.primary.reachable = true;
          this.primary.posErrorM = 0f;
          this.primary.orientErrorDeg = 0f;
          this.primary.lastTargetWorld.set(handWorld);
          this.primary.lastActualWorld.set(handWorld);
        }
      }
      if(this.secondary.captured && this.secondary.locked) {
        this.solveGripArm(this.secondary, rig, ik, pose, shift, respectLimits);
      }
      return;
    }

    // TWO_HAND_WEAPON_DRIVEN: weapon is authoritative; solve both locked arms
    if(this.primary.captured && this.primary.locked) {
      this.solveGripArm(this.primary, rig, ik, pose, shift, respectLimits);
    }
    if(this.secondary.captured && this.secondary.locked) {
      this.solveGripArm(this.secondary, rig, ik, pose, shift, respectLimits);
    }
  }

  private void solveGripArm(final Grip grip, final StudioRig rig, final StudioIK ik, final StudioPose pose, final Vector3f shift, final boolean respectLimits) {
    final StudioIK.Chain chain = ik.chain(grip.limb);
    if(chain == null) {
      return;
    }
    final Vector3f wPos = new Vector3f(pose.weaponPos[0], pose.weaponPos[1], pose.weaponPos[2]);
    this.tmpWRot.set(StudioRig.eulerMatrix(pose.weaponEuler[0], pose.weaponEuler[1], pose.weaponEuler[2]));
    grip.targetWorld(wPos, this.tmpWRot, this.tmpPos, this.tmpHandRot);
    grip.lastTargetWorld.set(this.tmpPos);
    this.tmpTargetModel.set(this.tmpPos).sub(shift);

    // Pole direction with optional roll
    final Matrix3f[] preRot = rig.rotations(pose.euler);
    final Vector3f[] prePos = rig.positions(preRot);
    final Vector3f pole = new Vector3f(grip.basePoleDir);
    final Vector3f ray = new Vector3f(this.tmpTargetModel).sub(prePos[chain.upper]);
    if(Math.abs(grip.poleRollDeg) > 1e-3f && ray.lengthSquared() > 1e-8f) {
      ray.normalize();
      new Matrix3f().rotation((float) Math.toRadians(grip.poleRollDeg), ray.x, ray.y, ray.z).transform(pole);
    }

    ik.solveModelSpace(
      grip.limb,
      pose,
      this.tmpTargetModel,
      pole,
      respectLimits,
      grip.maintainOrientation ? this.tmpHandRot : null,
      this.tmpIkRes
    );

    final Matrix3f[] postRot = rig.rotations(pose.euler);
    final Vector3f[] postPos = rig.positions(postRot);
    grip.lastActualWorld.set(postPos[chain.end]).add(shift);
    grip.posErrorM = grip.lastActualWorld.distance(grip.lastTargetWorld);
    final Matrix3f diff = new Matrix3f(this.tmpHandRot).transpose().mul(postRot[chain.end]);
    final float tr = Math.max(-1f, Math.min(3f, diff.m00() + diff.m11() + diff.m22()));
    grip.orientErrorDeg = (float) Math.toDegrees(Math.acos(Math.max(-1.0, Math.min(1.0, (tr - 1.0) * 0.5))));
    grip.solved = this.tmpIkRes.solved;
    grip.reachable = this.tmpIkRes.reachable && grip.posErrorM <= 5e-3f;
  }

  public JsonObject toJson() {
    final JsonObject o = new JsonObject();
    o.addProperty("version", 1);
    o.addProperty("mode", this.mode.name());
    o.add("primary", gripToJson(this.primary));
    o.add("secondary", gripToJson(this.secondary));
    return o;
  }

  public static StudioWeaponConstraint fromJson(final JsonObject o) {
    final StudioWeaponConstraint c = new StudioWeaponConstraint();
    if(o == null) {
      return c;
    }
    if(o.has("mode")) {
      try {
        c.mode = Mode.valueOf(o.get("mode").getAsString());
      } catch(final IllegalArgumentException ignored) { }
    }
    if(o.has("primary") && o.get("primary").isJsonObject()) {
      readGrip(o.getAsJsonObject("primary"), c.primary);
    }
    if(o.has("secondary") && o.get("secondary").isJsonObject()) {
      readGrip(o.getAsJsonObject("secondary"), c.secondary);
    }
    return c;
  }

  private static JsonObject gripToJson(final Grip g) {
    final JsonObject o = new JsonObject();
    o.addProperty("limb", g.limb.name());
    o.addProperty("locked", g.locked);
    o.addProperty("captured", g.captured);
    o.addProperty("maintain_orientation", g.maintainOrientation);
    o.addProperty("pole_roll_deg", g.poleRollDeg);
    o.add("rel_pos_m", vec3(g.relPosM));
    o.add("rel_euler_deg", vec3(g.relEulerDeg));
    o.add("base_pole_dir", vec3(g.basePoleDir));
    return o;
  }

  private static void readGrip(final JsonObject o, final Grip g) {
    if(o.has("limb")) {
      try {
        final StudioIK.Limb l = StudioIK.Limb.valueOf(o.get("limb").getAsString());
        if(!l.isLeg) g.limb = l;
      } catch(final IllegalArgumentException ignored) { }
    }
    if(o.has("locked")) g.locked = o.get("locked").getAsBoolean();
    if(o.has("captured")) g.captured = o.get("captured").getAsBoolean();
    if(o.has("maintain_orientation")) g.maintainOrientation = o.get("maintain_orientation").getAsBoolean();
    if(o.has("pole_roll_deg")) g.poleRollDeg = o.get("pole_roll_deg").getAsFloat();
    if(o.has("rel_pos_m")) readVec3(o.getAsJsonArray("rel_pos_m"), g.relPosM);
    if(o.has("rel_euler_deg")) readVec3(o.getAsJsonArray("rel_euler_deg"), g.relEulerDeg);
    if(o.has("base_pole_dir")) readVec3(o.getAsJsonArray("base_pole_dir"), g.basePoleDir);
  }

  private static JsonArray vec3(final Vector3f v) {
    final JsonArray a = new JsonArray();
    a.add(Math.round(v.x * 10000f) / 10000f);
    a.add(Math.round(v.y * 10000f) / 10000f);
    a.add(Math.round(v.z * 10000f) / 10000f);
    return a;
  }

  private static void readVec3(final JsonArray a, final Vector3f out) {
    if(a != null && a.size() >= 3) {
      out.set(a.get(0).getAsFloat(), a.get(1).getAsFloat(), a.get(2).getAsFloat());
    }
  }
}
