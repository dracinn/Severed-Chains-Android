package legend.game.combat.hd;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

/**
 * Native Urobolus pose (24 root-child parts) to the 22 bones of the accepted Kindergarten rig (Claude, 2026-12-10).
 * A port of {@code AI_Models/Urobolus_Kindergarten/scripts/retarget.py}, pinned to it by {@code UrobolusChainDriverTest}:
 * the 13 HD plates sample the native body chain (parts 23..12) by arc length, the head follows part 11, the jaw closes
 * from the HD rest (modelled wide open) by the native jaw angle (part 0), and the six spines (parts 5-10) keep their
 * native motion relative to the head. Parts 1-4 (rigid head cards and the tongue) have no HD counterpart.
 *
 * <p>Output: per bone an affine from HD rest space (Blender world axes) to native model space. The HD tail tip is placed on
 * the native tail tip of the current frame, so native placement, travel and timing are kept; HD proportions are kept by the
 * single uniform scale that matches the HD and native chain lengths.</p>
 */
final class UrobolusChainDriver {
  static final int PARTS = 24;
  static final int SEGMENTS = 13;
  /** Native body chain, tail end first (retarget.py: [23] + range(23, 11, -1)). */
  private static final int[] CHAIN_PARTS = {23, 22, 21, 20, 19, 18, 17, 16, 15, 14, 13, 12};
  /** A spine whose head-relative rotation jumps more than this between drawn frames is held (normal steps are under 17 degrees; retail's last key of clip 8 mirrors spines 8-10 by 180). */
  static final double SPINE_JUMP_RADIANS = Math.toRadians(60);
  /** After this many held frames in a row the spine follows the native value again, so a genuine new pose cannot be held forever. */
  static final int SPINE_RESYNC_FRAMES = 20;

  final String sourceSha, nativeSha, fingerprint;
  final List<String> bones;
  private final double jawSign, jawOpenMax;
  /** Native units: tail stub behind part 23's origin, and HD units per native unit. Battle values come from the rig; {@link #nativeLayout} rescales them for the field model. */
  private double tipBehind, scale;
  private final int headPart, jawPart;
  private final Matrix3d c = new Matrix3d(), ct = new Matrix3d(), headRest = new Matrix3d(), headRestT = new Matrix3d(), jawReferenceT = new Matrix3d();
  private final Matrix3d[] segmentRestT = new Matrix3d[SEGMENTS];
  private final Vector3d[] chain = new Vector3d[SEGMENTS + 1];
  private final double[] hdFraction = new double[SEGMENTS + 1];
  private final Vector3d jawHinge = new Vector3d(), jawSide = new Vector3d();
  private final int[] spinePart, spineBone;
  private final Vector3d[] spinePivot;
  private final Matrix3d[] spineRestT;
  private final int[] segmentBone = new int[SEGMENTS];
  private final int headBone, jawBone;

  // Per-frame state
  private final Matrix3d[] r = new Matrix3d[PARTS];
  private final Vector3d[] t = new Vector3d[PARTS];
  private final Vector3d[] points = new Vector3d[SEGMENTS + 2];
  private final double[] arc = new double[SEGMENTS + 2];
  private final Quaterniond[] linkQuat = new Quaterniond[CHAIN_PARTS.length];
  private final double[] linkMid = new double[CHAIN_PARTS.length];
  private final Matrix3d[] spineLast;
  private final int[] spineHeld;
  /** HD-space bone transforms (rotation, translation): rest point p maps to rot * p + trans. */
  final Matrix3d[] rot;
  final Vector3d[] trans;

  private UrobolusChainDriver(final JsonObject rig) throws IOException {
    if(rig.get("version").getAsInt() != 1 || !"urobolus_chain_v1".equals(rig.get("mode").getAsString()) || rig.get("native_parts").getAsInt() != PARTS) {
      throw new IOException("Not an Urobolus chain rig");
    }
    this.sourceSha = rig.get("source_sha256").getAsString();
    this.nativeSha = rig.get("native_sha256").getAsString();
    this.fingerprint = rig.get("native_fingerprint").getAsString();
    final JsonArray names = rig.getAsJsonArray("bones");
    final String[] list = new String[names.size()];
    for(int i = 0; i < list.length; i++) {
      list[i] = names.get(i).getAsString();
    }
    this.bones = List.of(list);
    this.tipBehind = finite(rig.get("tip_behind").getAsDouble());
    this.scale = finite(rig.get("scale").getAsDouble());
    this.jawSign = rig.get("jaw_sign").getAsDouble();
    this.jawOpenMax = finite(rig.get("jaw_open_max").getAsDouble());
    this.headPart = rig.get("head_part").getAsInt();
    this.jawPart = rig.get("jaw_part").getAsInt();
    if(this.scale <= 0 || Math.abs(Math.abs(this.jawSign) - 1) > 1e-9 || this.headPart != 11 || this.jawPart != 0) {
      throw new IOException("Invalid Urobolus rig constants");
    }
    rotation(rig.getAsJsonArray("native_to_hd"), this.c);
    this.c.transpose(this.ct);
    rotation(rig.getAsJsonArray("head_rest"), this.headRest);
    this.headRest.transpose(this.headRestT);
    rotation(rig.getAsJsonArray("jaw_reference"), this.jawReferenceT).transpose();
    vector(rig.getAsJsonArray("jaw_hinge"), this.jawHinge);
    this.headRest.getColumn(2, this.jawSide).normalize();
    final JsonArray chainJson = rig.getAsJsonArray("chain"), rest = rig.getAsJsonArray("segment_rest");
    if(chainJson.size() != SEGMENTS + 1 || rest.size() != SEGMENTS) {
      throw new IOException("Urobolus chain has the wrong length");
    }
    for(int i = 0; i <= SEGMENTS; i++) {
      this.chain[i] = vector(chainJson.get(i).getAsJsonArray(), new Vector3d());
    }
    for(int i = 0; i < SEGMENTS; i++) {
      this.segmentRestT[i] = rotation(rest.get(i).getAsJsonArray(), new Matrix3d()).transpose();
      this.segmentBone[i] = this.bone(i == 0 ? "seg00_tail" : "seg%02d".formatted(i));
    }
    for(int i = 1; i <= SEGMENTS; i++) {
      this.hdFraction[i] = this.hdFraction[i - 1] + this.chain[i].distance(this.chain[i - 1]);
    }
    for(int i = 1; i <= SEGMENTS; i++) {
      this.hdFraction[i] /= this.hdFraction[SEGMENTS];
    }
    this.headBone = this.bone("head");
    this.jawBone = this.bone("jaw");
    final JsonArray spines = rig.getAsJsonArray("spines");
    if(spines.size() != 6) {
      throw new IOException("Urobolus rig needs six spines");
    }
    this.spinePart = new int[6];
    this.spineBone = new int[6];
    this.spinePivot = new Vector3d[6];
    this.spineRestT = new Matrix3d[6];
    this.spineLast = new Matrix3d[6];
    this.spineHeld = new int[6];
    for(int s = 0; s < 6; s++) {
      final JsonObject spine = spines.get(s).getAsJsonObject();
      this.spinePart[s] = spine.get("part").getAsInt();
      if(this.spinePart[s] < 5 || this.spinePart[s] > 10) {
        throw new IOException("Urobolus spine on an unexpected native part");
      }
      this.spineBone[s] = this.bone(spine.get("bone").getAsString());
      this.spinePivot[s] = vector(spine.getAsJsonArray("pivot"), new Vector3d());
      this.spineRestT[s] = rotation(spine.getAsJsonArray("rest"), new Matrix3d()).transpose();
    }
    this.rot = new Matrix3d[this.bones.size()];
    this.trans = new Vector3d[this.bones.size()];
    for(int b = 0; b < this.rot.length; b++) {
      this.rot[b] = new Matrix3d();
      this.trans[b] = new Vector3d();
    }
    for(int p = 0; p < PARTS; p++) {
      this.r[p] = new Matrix3d();
      this.t[p] = new Vector3d();
    }
    for(int i = 0; i < this.points.length; i++) {
      this.points[i] = new Vector3d();
    }
    for(int i = 0; i < this.linkQuat.length; i++) {
      this.linkQuat[i] = new Quaterniond();
    }
  }

  static UrobolusChainDriver load(final byte[] rigJson) throws IOException {
    try {
      return new UrobolusChainDriver(JsonParser.parseString(new String(rigJson, StandardCharsets.UTF_8)).getAsJsonObject());
    } catch(final RuntimeException e) {
      throw new IOException("Invalid Urobolus rig", e);
    }
  }

  private int bone(final String name) throws IOException {
    final int i = this.bones.indexOf(name);
    if(i < 0) {
      throw new IOException("Urobolus rig lacks bone " + name);
    }
    return i;
  }

  /**
   * Retargets the same rig to a native model with the battle part layout but different native units (the 22-part field
   * Urobolus, {@code DRGN21/164/99}: its body links are {@code nativePerBattle} times the battle length and its tail stub
   * extends {@code tipBehind} native units behind the last part).
   */
  UrobolusChainDriver nativeLayout(final double tipBehind, final double nativePerBattle) {
    if(!(tipBehind > 0) || !(nativePerBattle > 0) || !Double.isFinite(tipBehind) || !Double.isFinite(nativePerBattle)) {
      throw new IllegalArgumentException("Invalid Urobolus native layout");
    }
    this.tipBehind = tipBehind;
    this.scale /= nativePerBattle;
    return this;
  }

  /** Sets native part p (rotation row-major as the engine applies it, translation) for the next {@link #solve}. */
  void part(final int p, final Matrix3d rotation, final Vector3d translation) {
    // Quaternion round trip: keeps the rotation orthonormal whatever the source precision.
    final Quaterniond q = new Quaterniond().setFromUnnormalized(rotation).normalize();
    this.r[p].set(q);
    this.t[p].set(translation);
  }

  /** Tail tip of the native chain in native model space (computed by {@link #solve}). */
  Vector3d nativeTailTip() {
    return this.points[0];
  }

  static boolean isCove(final long mask) {
    // Retail clips 8, 9, 22 and 23 also set two bits beyond the 24-part model.
    return mask == 0x3f80000L;
  }

  /** Put exposed triangles first once at load. Full draws still use every triangle. */
  int partitionCove(final int[] indices, final int[] influences, final float[] weights) {
    // Hidden parts 23..19 drive links 1..5 plus the tip stub on part 23.
    final boolean[] tail = new boolean[this.bones.size()];
    for(int i = 0; i <= 5; i++) {
      tail[this.segmentBone[i]] = true;
    }
    final int[] hidden = new int[indices.length];
    int exposed = 0, behind = 0;
    for(int i = 0; i < indices.length; i += 3) {
      float sum = 0;
      for(int j = i; j < i + 3; j++) {
        final int base = indices[j] * 4;
        for(int k = base; k < base + 4; k++) {
          if(tail[influences[k]]) {
            sum += weights[k];
          }
        }
      }
      // Majority skin weight at the triangle centroid. Preserve winding in both ranges.
      if(sum > 1.5f) {
        System.arraycopy(indices, i, hidden, behind, 3);
        behind += 3;
      } else {
        System.arraycopy(indices, i, indices, exposed, 3);
        exposed += 3;
      }
    }
    System.arraycopy(hidden, 0, indices, exposed, behind);
    // GlMesh uses the draw count as its vertex range bound.
    return behind > 0 && exposed >= influences.length / 4 ? exposed : 0;
  }

  /** Solves every bone in HD space with the tail tip at its rest position. */
  void solve() {
    // Native centreline, tail tip first, head origin last.
    this.r[23].transform(new Vector3d(-this.tipBehind, 0, 0), this.points[0]).add(this.t[23]);
    for(int i = 0; i <= 12; i++) {
      this.points[i + 1].set(this.t[23 - i]);
    }
    final int n = SEGMENTS + 1;
    this.arc[0] = 0;
    for(int i = 1; i < n; i++) {
      this.arc[i] = this.arc[i - 1] + this.points[i].distance(this.points[i - 1]);
    }
    final double total = this.arc[n - 1];
    // Orientation samples: link 1..12 (the tip stub shares part 23) at their arc midpoints.
    for(int i = 0; i < CHAIN_PARTS.length; i++) {
      this.linkMid[i] = (this.arc[i + 1] + this.arc[i + 2]) / 2;
      this.linkQuat[i].setFromNormalized(this.r[CHAIN_PARTS[i]]);
    }
    final Vector3d position = new Vector3d(this.chain[0]);
    final Vector3d a = new Vector3d(), b = new Vector3d(), chord = new Vector3d(), x = new Vector3d();
    final Matrix3d q = new Matrix3d(), rotation = new Matrix3d();
    for(int i = 0; i < SEGMENTS; i++) {
      this.at(this.hdFraction[i] * total, a);
      this.at(this.hdFraction[i + 1] * total, b);
      b.sub(a, chord).normalize();
      this.orientation((this.hdFraction[i] + this.hdFraction[i + 1]) / 2 * total, q);
      // Roll from the native part, aim along the chord.
      q.getColumn(0, x);
      final Matrix3d aim = new Matrix3d().set(new Quaterniond().rotationTo(x, chord));
      aim.mul(q, q);
      this.c.mul(q, rotation).mul(this.segmentRestT[i]);
      this.about(this.segmentBone[i], this.chain[i], rotation, position);
      position.add(rotation.transform(new Vector3d(this.chain[i + 1]).sub(this.chain[i])));
    }
    final int head = this.headBone;
    this.c.mul(this.r[this.headPart], rotation).mul(this.headRestT);
    this.about(head, this.chain[SEGMENTS], rotation, position);
    // Jaw: closes from the modelled-open HD rest by the native opening.
    final Matrix3d headT = this.r[this.headPart].transpose(new Matrix3d());
    final Matrix3d rel = headT.mul(this.r[this.jawPart], new Matrix3d());
    final Matrix3d d = rel.mul(this.jawReferenceT, new Matrix3d());
    final double open = this.jawSign * Math.toDegrees(Math.atan2(d.m01, d.m00));
    final double close = open - this.jawOpenMax;
    final Matrix3d jaw = new Matrix3d().rotation(Math.toRadians(close * this.jawSign), this.jawSide);
    this.compose(this.jawBone, head, jaw, this.jawHinge, this.jawHinge);
    // Spines: native motion relative to the head, carried into the HD head frame.
    for(int s = 0; s < 6; s++) {
      final Matrix3d spine = headT.mul(this.r[this.spinePart[s]], new Matrix3d());
      if(this.spineLast[s] != null && angle(this.spineLast[s], spine) > SPINE_JUMP_RADIANS && this.spineHeld[s] < SPINE_RESYNC_FRAMES) {
        this.spineHeld[s]++;
        spine.set(this.spineLast[s]);
      } else {
        this.spineHeld[s] = 0;
        if(this.spineLast[s] == null) {
          this.spineLast[s] = new Matrix3d();
        }
        this.spineLast[s].set(spine);
      }
      final Matrix3d local = new Matrix3d(this.headRest).mul(spine).mul(this.spineRestT[s]).mul(this.headRestT);
      this.compose(this.spineBone[s], head, local, this.spinePivot[s], this.spinePivot[s]);
    }
    final int root = this.bones.indexOf("root");
    if(root >= 0) {
      this.rot[root].identity();
      this.trans[root].zero();
    }
  }

  /** Forgets the spine continuity history (a new battle or a new owner). */
  void reset() {
    Arrays.fill(this.spineLast, null);
    Arrays.fill(this.spineHeld, 0);
  }

  private void at(final double s, final Vector3d out) {
    final int last = SEGMENTS + 1 - 1;
    if(s <= 0) {
      out.set(this.points[0]);
      return;
    }
    if(s >= this.arc[last]) {
      out.set(this.points[last]);
      return;
    }
    int i = 1;
    while(this.arc[i] < s) {
      i++;
    }
    final double span = this.arc[i] - this.arc[i - 1];
    final double w = span <= 0 ? 0 : (s - this.arc[i - 1]) / span;
    this.points[i - 1].lerp(this.points[i], w, out);
  }

  /** numpy.searchsorted(mids, s) - 1, clipped, then slerp between neighbouring link orientations. */
  private void orientation(final double s, final Matrix3d out) {
    int left = 0;
    while(left < this.linkMid.length && this.linkMid[left] < s) {
      left++;
    }
    final int i = Math.max(0, Math.min(left - 1, this.linkMid.length - 2));
    final double w = Math.max(0, Math.min(1, (s - this.linkMid[i]) / (this.linkMid[i + 1] - this.linkMid[i])));
    out.set(new Quaterniond(this.linkQuat[i]).slerp(this.linkQuat[i + 1], w));
  }

  /** Bone = rotation about a rest point carried to a posed point. */
  private void about(final int bone, final Vector3d restPoint, final Matrix3d rotation, final Vector3d posedPoint) {
    this.rot[bone].set(rotation);
    rotation.transform(restPoint, this.trans[bone]).negate().add(posedPoint);
  }

  /** Bone = parent bone * (local rotation about restPoint, carried to posedPoint). */
  private void compose(final int bone, final int parent, final Matrix3d local, final Vector3d restPoint, final Vector3d posedPoint) {
    final Vector3d localT = local.transform(restPoint, new Vector3d()).negate().add(posedPoint);
    this.rot[parent].mul(local, this.rot[bone]);
    this.rot[parent].transform(localT, this.trans[bone]).add(this.trans[parent]);
  }

  /**
   * Bone affine from HD rest space into native model space: linear (3x3, row-major) then translation, 12 floats.
   * native = tailTip + C^T (rot * p + trans - chain[0]) / scale.
   */
  void nativeAffine(final int bone, final float[] out, final int offset) {
    final Matrix3d linear = this.ct.mul(this.rot[bone], new Matrix3d()).scale(1 / this.scale);
    final Vector3d origin = new Vector3d(this.trans[bone]).sub(this.chain[0]);
    this.ct.transform(origin).mul(1 / this.scale).add(this.points[0]);
    for(int row = 0; row < 3; row++) {
      for(int col = 0; col < 3; col++) {
        out[offset + row * 4 + col] = (float)linear.get(col, row);
      }
    }
    out[offset + 3] = (float)origin.x;
    out[offset + 7] = (float)origin.y;
    out[offset + 11] = (float)origin.z;
  }

  /** Rotation of a bone's normals into native model space (row-major 3x3). */
  void nativeNormal(final int bone, final float[] out, final int offset) {
    final Matrix3d linear = this.ct.mul(this.rot[bone], new Matrix3d());
    for(int row = 0; row < 3; row++) {
      for(int col = 0; col < 3; col++) {
        out[offset + row * 3 + col] = (float)linear.get(col, row);
      }
    }
  }

  static double angle(final Matrix3d a, final Matrix3d b) {
    final Matrix3d d = a.transpose(new Matrix3d()).mul(b);
    final double cos = (d.m00 + d.m11 + d.m22 - 1) / 2;
    return Math.acos(Math.max(-1, Math.min(1, cos)));
  }

  private static double finite(final double v) throws IOException {
    if(!Double.isFinite(v)) {
      throw new IOException("Non-finite Urobolus rig value");
    }
    return v;
  }

  /** Row-major JSON 3x3, checked to be a proper rotation. */
  private static Matrix3d rotation(final JsonArray rows, final Matrix3d out) throws IOException {
    if(rows.size() != 3) {
      throw new IOException("Expected a 3x3 matrix");
    }
    for(int row = 0; row < 3; row++) {
      final JsonArray values = rows.get(row).getAsJsonArray();
      for(int col = 0; col < 3; col++) {
        out.set(col, row, finite(values.get(col).getAsDouble()));
      }
    }
    if(Math.abs(out.determinant() - 1) > 1e-4) {
      throw new IOException("Expected a rotation matrix");
    }
    return out;
  }

  private static Vector3d vector(final JsonArray a, final Vector3d out) throws IOException {
    if(a.size() != 3) {
      throw new IOException("Expected a 3-vector");
    }
    return out.set(finite(a.get(0).getAsDouble()), finite(a.get(1).getAsDouble()), finite(a.get(2).getAsDouble()));
  }
}
