package legend.game.posestudio;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.joml.Matrix3f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Phase 10: editor-side environmental contact constraints. A contact is a point on a hand or foot that the editor holds at a position in Studio scene coordinates (metres, +Y up) while the rest of the body
 * is adjusted. It is an editing aid only: nothing here is stored in a correction file, the game never sees it, and no terrain or game-world position is known. The only solver is {@link StudioIK} (the same
 * analytical two-bone chains the hands-and-feet tool uses); this class chooses its targets, keeps it honest (limb lengths are never changed, the character is never moved, an impossible target is reported,
 * not satisfied) and records the result.
 *
 * <p>Each limb has at most one contact, so two planted feet plus two anchored hands never share a joint chain and need no whole-body solve: the pelvis and spine are inputs, not unknowns.
 */
public final class StudioContacts {
  /** Where the contact point comes from. */
  public enum OffsetSource {
    /** The end joint itself (hands, and feet whose sole could not be measured). */
    JOINT("joint position"),
    /** Lowest vertex weighted to the foot in the rig's rest pose: a measured sole under the ankle. */
    RIG_SOLE("measured from the rig's foot weights"),
    /** Typed in by the user. */
    MANUAL("set by hand");

    public final String label;

    OffsetSource(final String label) {
      this.label = label;
    }
  }

  /** Largest distance between the held point and its target that still counts as "holding" (metres). */
  public static final float TOLERANCE_M = 0.005f;
  /** Largest angle error (degrees) at which a locked foot or hand angle still counts as held. */
  public static final float ORIENT_TOLERANCE_DEG = 2f;

  public static final class Contact {
    public final StudioIK.Limb limb;
    public boolean locked;
    /** The held position, scene coordinates (metres). Meaningful once {@link #captured}. */
    public final Vector3f targetWorld = new Vector3f();
    public boolean captured;
    /** The contact point in the end joint's rest frame, relative to the joint (metres); it turns with the joint. */
    public final Vector3f offsetLocal = new Vector3f();
    public OffsetSource offsetSource = OffsetSource.JOINT;
    public boolean lockOrientation;
    /** Model-space orientation of the end joint when the orientation was locked. */
    public final Matrix3f orientation = new Matrix3f();

    // last evaluation (not persisted)
    public boolean solved;
    public boolean reachable = true;
    public float errorM;
    /** Angle between the locked orientation and the foot's or hand's actual one (degrees); 0 when the orientation is not locked. */
    public float orientErrorDeg;
    public String reason = "";

    /** True when the orientation is not locked, or is held within {@link StudioContacts#ORIENT_TOLERANCE_DEG}. */
    public boolean orientationHeld() {
      return !this.lockOrientation || this.orientErrorDeg <= ORIENT_TOLERANCE_DEG;
    }

    public Contact(final StudioIK.Limb limb) {
      this.limb = limb;
    }

    public Contact copy() {
      final Contact c = new Contact(this.limb);
      c.locked = this.locked;
      c.targetWorld.set(this.targetWorld);
      c.captured = this.captured;
      c.offsetLocal.set(this.offsetLocal);
      c.offsetSource = this.offsetSource;
      c.lockOrientation = this.lockOrientation;
      c.orientation.set(this.orientation);
      c.solved = this.solved;
      c.reachable = this.reachable;
      c.errorM = this.errorM;
      c.orientErrorDeg = this.orientErrorDeg;
      c.reason = this.reason;
      return c;
    }
  }

  /** The result of one enforcement pass. */
  public record Outcome(int held, int unreachable, boolean shiftConverged) { }

  private final Contact[] contacts = new Contact[StudioIK.Limb.values().length];
  /** Height of the horizontal reference plane in scene coordinates (metres); the rig's rest floor until the user changes it. */
  public float planeHeightM;
  public boolean planeSet;
  public boolean showPlane;

  public StudioContacts() {
    for(final StudioIK.Limb l : StudioIK.Limb.values()) {
      this.contacts[l.ordinal()] = new Contact(l);
    }
  }

  public Contact of(final StudioIK.Limb limb) {
    return this.contacts[limb.ordinal()];
  }

  public List<Contact> all() {
    return List.of(this.contacts);
  }

  public List<Contact> locked() {
    final List<Contact> out = new ArrayList<>();
    for(final Contact c : this.contacts) {
      if(c.locked && c.captured) {
        out.add(c);
      }
    }
    return out;
  }

  public boolean anyLocked() {
    for(final Contact c : this.contacts) {
      if(c.locked && c.captured) {
        return true;
      }
    }
    return false;
  }

  /** True when there is anything worth saving in a project (a captured contact or a user-set plane). */
  public boolean hasAnyData() {
    if(this.planeSet) {
      return true;
    }
    for(final Contact c : this.contacts) {
      if(c.captured) {
        return true;
      }
    }
    return false;
  }

  public StudioContacts copy() {
    final StudioContacts s = new StudioContacts();
    s.set(this);
    return s;
  }

  public void set(final StudioContacts o) {
    for(int i = 0; i < this.contacts.length; i++) {
      this.contacts[i] = o.contacts[i].copy();
    }
    this.planeHeightM = o.planeHeightM;
    this.planeSet = o.planeSet;
    this.showPlane = o.showPlane;
  }

  /** Forgets one limb's contact (spot, offset, orientation lock); the plane is kept. */
  public void resetLimb(final StudioIK.Limb limb) {
    this.contacts[limb.ordinal()] = new Contact(limb);
  }

  public void clear() {
    this.set(new StudioContacts());
  }

  // ---- contact points

  /**
   * The contact offset for a limb from the rig itself. A foot's sole is the lowest rest vertex weighted to the foot (or a joint below it) straight under the ankle; the foot joint is not assumed to be at the sole.
   * Hands use the joint. When the measured drop is implausible the joint position is used and the source says so.
   */
  public static void measureOffset(final StudioRig rig, final StudioIK ik, final StudioIK.Limb limb, final Contact out) {
    out.offsetLocal.set(0, 0, 0);
    out.offsetSource = OffsetSource.JOINT;
    final StudioIK.Chain c = ik.chain(limb);
    if(c == null || !limb.isLeg) {
      return;
    }
    final float pivotY = rig.pivots[c.end].y;
    float lowest = Float.MAX_VALUE;
    for(int v = 0; v < rig.vertexCount; v++) {
      final int j = rig.dominantJoint(v);
      boolean underFoot = false;
      for(int p = j; p >= 0; p = rig.parents[p]) {
        if(p == c.end) {
          underFoot = true;
          break;
        }
      }
      if(underFoot) {
        lowest = Math.min(lowest, rig.restPositions[v * 3 + 1]);
      }
    }
    final float drop = pivotY - lowest;
    if(lowest != Float.MAX_VALUE && drop >= 0.005f && drop <= 0.6f * (c.len1 + c.len2)) {
      out.offsetLocal.set(0, -drop, 0);
      out.offsetSource = OffsetSource.RIG_SOLE;
    }
  }

  /** The held point of {@code c} in scene coordinates for the given pose (model rotations/positions plus the root shift). */
  public static Vector3f contactWorld(final StudioRig rig, final StudioIK.Chain chain, final Contact c, final Matrix3f[] rot, final Vector3f[] pos, final Vector3f shift) {
    return rot[chain.end].transform(c.offsetLocal, new Vector3f()).add(pos[chain.end]).add(shift);
  }

  /** Captures where the contact point of {@code limb} is right now as the target; measures the offset the first time. Does not lock. */
  public Contact capture(final StudioRig rig, final StudioIK ik, final StudioPose pose, final Vector3f shift, final StudioIK.Limb limb) {
    final Contact c = this.of(limb);
    final StudioIK.Chain chain = ik.chain(limb);
    if(chain == null) {
      return null;
    }
    if(!c.captured && c.offsetSource != OffsetSource.MANUAL) {
      measureOffset(rig, ik, limb, c);
    }
    final Matrix3f[] rot = rig.rotations(pose.euler);
    final Vector3f[] pos = rig.positions(rot);
    c.targetWorld.set(contactWorld(rig, chain, c, rot, pos, shift));
    c.orientation.set(rot[chain.end]);
    c.captured = true;
    c.solved = true;
    c.reachable = true;
    c.errorM = 0f;
    c.reason = "";
    return c;
  }

  // ---- enforcement

  /**
   * Moves every locked limb so its contact point is at its target, using {@link StudioIK}. Only the joints of the locked limbs change (upper, middle and, when the orientation is locked, the end joint);
   * the root, the spine, every other limb and the weapon are untouched, and limb lengths are fixed by the chain. A target out of reach (or blocked by an anatomical limit) leaves the limb as close as it can
   * get and is reported with its error: it is never reached by stretching a limb or moving the character.
   *
   * @param shiftOf the scene shift of a pose (root offset, with the floor-lock height when the pose uses floor lock); evaluated again after each solve because floor lock depends on the pose
   */
  public Outcome enforce(final StudioRig rig, final StudioIK ik, final StudioPose pose, final Function<StudioPose, Vector3f> shiftOf, final boolean respectLimits) {
    final List<Contact> active = new ArrayList<>();
    for(final Contact c : this.locked()) {
      if(ik.chain(c.limb) != null) {
        active.add(c);
      }
    }
    if(active.isEmpty()) {
      return new Outcome(0, 0, true);
    }
    boolean converged = false;
    Vector3f shift = shiftOf.apply(pose);
    for(int outer = 0; outer < 6 && !converged; outer++) {
      shift = shiftOf.apply(pose);
      for(final Contact c : active) {
        this.solveOne(rig, ik, pose, c, shift, respectLimits);
      }
      final Vector3f after = shiftOf.apply(pose);
      converged = after.distance(shift) < 1e-5f;
    }
    shift = shiftOf.apply(pose);
    final Matrix3f[] rot = rig.rotations(pose.euler);
    final Vector3f[] pos = rig.positions(rot);
    int held = 0;
    int bad = 0;
    for(final Contact c : active) {
      final StudioIK.Chain chain = ik.chain(c.limb);
      c.errorM = contactWorld(rig, chain, c, rot, pos, shift).distance(c.targetWorld);
      c.solved = true;
      c.orientErrorDeg = 0f;
      if(c.lockOrientation) {
        final Matrix3f rel = new Matrix3f(c.orientation).transpose().mul(rot[chain.end]);
        c.orientErrorDeg = (float) Math.toDegrees(Math.acos(Math.max(-1.0, Math.min(1.0, (rel.m00 + rel.m11 + rel.m22 - 1.0) / 2.0))));
      }
      c.reachable = c.errorM <= TOLERANCE_M;
      if(c.reachable) {
        c.reason = "";
        held++;
      } else {
        bad++;
        c.reason = converged
          ? "the " + (c.limb.isLeg ? "leg" : "arm") + " is fully extended or at an anatomical limit"
          : "floor lock keeps moving the character, so this height cannot be held (turn off \"Keep the lowest point on the floor\" or lower the spot)";
      }
    }
    return new Outcome(held, bad, converged);
  }

  private final StudioIK.SolveResult res = new StudioIK.SolveResult();

  private void solveOne(final StudioRig rig, final StudioIK ik, final StudioPose pose, final Contact c, final Vector3f shift, final boolean respectLimits) {
    final StudioIK.Chain chain = ik.chain(c.limb);
    for(int inner = 0; inner < 12; inner++) {
      final Matrix3f[] rot = rig.rotations(pose.euler);
      final Vector3f[] pos = rig.positions(rot);
      final Matrix3f endRot = rot[chain.end];   // the orientation the foot really has: a limit that stops a locked angle must move the target too, never hide as a position error
      final Vector3f endTarget = new Vector3f(c.targetWorld).sub(shift).sub(endRot.transform(c.offsetLocal, new Vector3f()));
      final Vector3f pole = ik.inferPoleDirection(c.limb, pos);
      ik.solveModelSpace(c.limb, pose, endTarget, pole, respectLimits, c.lockOrientation ? c.orientation : null, this.res);
      final Matrix3f[] r2 = rig.rotations(pose.euler);
      final Vector3f[] p2 = rig.positions(r2);
      if(contactWorld(rig, chain, c, r2, p2, shift).distance(c.targetWorld) < 5e-5f || !this.res.solved) {
        return;
      }
    }
  }

  // ---- persistence (optional editor-project metadata, never part of a correction file)

  public JsonObject toJson() {
    final JsonObject o = new JsonObject();
    o.addProperty("version", 1);
    if(this.planeSet) {
      o.addProperty("plane_height_m", Math.round(this.planeHeightM * 10000f) / 10000f);
    }
    o.addProperty("show_plane", this.showPlane);
    final JsonArray arr = new JsonArray();
    for(final Contact c : this.contacts) {
      if(!c.captured) {
        continue;
      }
      final JsonObject j = new JsonObject();
      j.addProperty("limb", c.limb.name());
      j.addProperty("locked", c.locked);
      j.add("target_world_m", vec3(c.targetWorld));
      j.add("offset_local_m", vec3(c.offsetLocal));
      j.addProperty("offset_source", c.offsetSource.name());
      j.addProperty("lock_orientation", c.lockOrientation);
      final float[] m = new float[9];
      c.orientation.get(m);
      final JsonArray oa = new JsonArray();
      for(final float f : m) {
        oa.add(Math.round(f * 100000f) / 100000f);
      }
      j.add("orientation", oa);
      arr.add(j);
    }
    o.add("contacts", arr);
    return o;
  }

  public static StudioContacts fromJson(final JsonObject o) {
    final StudioContacts s = new StudioContacts();
    if(o == null) {
      return s;
    }
    if(o.has("plane_height_m")) {
      s.planeHeightM = o.get("plane_height_m").getAsFloat();
      s.planeSet = true;
    }
    if(o.has("show_plane")) {
      s.showPlane = o.get("show_plane").getAsBoolean();
    }
    if(o.has("contacts") && o.get("contacts").isJsonArray()) {
      for(final var e : o.getAsJsonArray("contacts")) {
        if(!e.isJsonObject()) {
          continue;
        }
        final JsonObject j = e.getAsJsonObject();
        final StudioIK.Limb limb;
        try {
          limb = StudioIK.Limb.valueOf(j.get("limb").getAsString());
        } catch(final RuntimeException ignored) {
          continue;   // unknown limb in a newer file: skip it, keep the rest
        }
        final Contact c = s.of(limb);
        c.captured = true;
        c.locked = j.has("locked") && j.get("locked").getAsBoolean();
        readVec3(j.getAsJsonArray("target_world_m"), c.targetWorld);
        readVec3(j.getAsJsonArray("offset_local_m"), c.offsetLocal);
        if(j.has("offset_source")) {
          try {
            c.offsetSource = OffsetSource.valueOf(j.get("offset_source").getAsString());
          } catch(final IllegalArgumentException ignored) { }
        }
        c.lockOrientation = j.has("lock_orientation") && j.get("lock_orientation").getAsBoolean();
        if(j.has("orientation") && j.get("orientation").isJsonArray() && j.getAsJsonArray("orientation").size() >= 9) {
          final float[] m = new float[9];
          for(int i = 0; i < 9; i++) {
            m[i] = j.getAsJsonArray("orientation").get(i).getAsFloat();
          }
          c.orientation.set(m);
        }
      }
    }
    return s;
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
