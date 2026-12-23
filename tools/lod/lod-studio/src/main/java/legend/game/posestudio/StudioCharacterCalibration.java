package legend.game.posestudio;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Phase 12B.1: derives the V3 battle calibration of an imported, mapped skeleton against one ORIGINAL character's native battle model. This is a Java port of the existing, accepted
 * preparation mathematics ({@code tools/fieldintake/prepare_rig_battle_bind.py} {@code main()} with {@code frame()}, and the polar-factor and {@code palette}/{@code skin} steps of
 * {@code prepare_lavitz_rig.py}); no new retargeting mathematics, and no matrix is copied from any other model: every number is computed from the imported joints, the native reference pose
 * (key 0 of native clip 0) and the native clips.
 *
 * <p>Steps: (1) model axes from the imported skeleton (left arm minus right arm, neck minus hips) mapped onto the native axes (+X left, -Y up, -Z forward); (2) one uniform scale from the native
 * body height over the imported mesh height; (3) per role a linear map from the imported bone to the native bone direction (swing, then a positive axial stretch; the end point is the median of the native
 * child offset over every key of the calibration clips); (4) every joint's rotation basis is the orthogonal (polar) factor of its role's linear map; (5) the root reference puts the imported hips joint
 * at the native hips origin of the reference pose and the lowest point of the imported body on the native floor.
 *
 * <p>Imported bone lengths are kept (the basis is a pure rotation; runtime positions come from the imported pivots times the one scale). Weights are the model's own: nothing is changed unless
 * the caller asks for the documented stray-vertex cleanup, which is then listed edit by edit. Nothing here touches the source GLB, the game, or any production file.
 */
public final class StudioCharacterCalibration {
  /**
   * 12B.1-4: the optional torn-skin repair keeps vertices that share a position on identical skin (seam-aware, M5-F.2C); 12B.1-3 and earlier repaired each vertex on its own, which opened cracks along
   * texture seams. A character calibrated earlier with the repair is flagged and recalibrated. 12B.1-3: limb-bone roll referenced to the model's own forward axis (M5-F.2B); 12B.1-2 and earlier used
   * a fixed +Z.
   */
  public static final String VERSION = "12B.1-4";
  public static final String STATUS_TEXT = "Studio-only calibrated preview of an imported character. Not part of the game: no game file was written or changed.";
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeSpecialFloatingPointValues().create();
  /** role to the role of its child end point (CHAINS of the accepted scripts). */
  static final int[] CHILD_ROLE = {5, 6, -1, -1, -1, -1, -1, -1, -1, 3, 4, 0, 1, 9, 10};

  /** Choices the caller makes explicitly. */
  /** Whether to repair skin weights that tear in the original animations: never, or always. */
  public enum RepairMode {
    OFF,
    /** The seam-aware smoothing repair (M5-F.2C). */
    ON,
    /** The constrained optimizer (Weight Optimizer V2): optional, reversible, never the default. */
    OPTIMIZER
  }

  public record Options(boolean strayCleanup, RepairMode repair, boolean normalizeWeights) {
    public Options(final boolean strayCleanup, final RepairMode repair) {
      this(strayCleanup, repair, false);
    }

    public Options(final boolean strayCleanup) {
      this(strayCleanup, RepairMode.OFF);
    }

    public static Options preserve() {
      return new Options(false, RepairMode.OFF);
    }
  }

  public record Issue(String code, String message, boolean blocker) { }

  /** One edit of the optional stray-vertex cleanup: the vertex took the skin of its nearest unaffected vertex. */
  public record WeightEdit(int vertex, int copiedFrom, int[] oldJoints, float[] oldWeights, int[] newJoints, float[] newWeights) { }

  public static final class Result {
    public final List<Issue> issues = new ArrayList<>();
    public JsonObject bind;
    /** Rotation basis per joint (row-major 3x3). */
    public double[][] bases;
    public double[][] roleLinears;
    public double scale;
    public double[] rootTarget;
    public double[] hipsReference;
    public double nativeBodyHeight;
    public double meshHeight;
    public double[] axes;
    public int[] joints;
    public float[] weights;
    public final List<WeightEdit> weightEdits = new ArrayList<>();
    public int tornEdges;
    public double maxWeightSumError;
    public int normalizedVertices;
    public boolean strayCleanupApplied;
    /** The torn-skin repair: whether it ran and was applied, the measurements around it and its edits (relative to the weights after the optional stray cleanup). */
    public boolean repairApplied;
    public StudioWeightRepair.Params repairParams;
    public Tearing tearBefore;
    public Tearing tearAfter;
    public final List<WeightEdit> repairEdits = new ArrayList<>();
    public String repairReason = "";
    /** M5-F.2C: how the repair treated coincident (seam) vertices ("seam-aware") and the seam measurements around it; null when the repair did not run. */
    public String repairMethod = "";
    /** Weight Optimizer V2: what the optimizer did (parameters, region, cap exception, certified gap, acceptance); null unless the mode was OPTIMIZER. */
    public StudioWeightOptimizer.Report optimizerReport;
    public SeamStats seamBefore;
    public SeamStats seamAfter;
    /** Shared-position groups and how many of them carry diverging skin in the weights the rig finally uses (always measured; cheap). */
    public int seamSharedGroups;
    public int seamDivergingGroups;
    public String sourceSha256;

    public boolean ok() {
      return this.bind != null && this.issues.stream().noneMatch(Issue::blocker);
    }
  }

  private StudioCharacterCalibration() { }

  private static double[] pivot(final StudioCharacterGlb.Model m, final int j) {
    return m.pivots[j];
  }

  /** The imported model's own axes from its skeleton: lateral (left arm minus right arm), up (neck minus hips, made orthogonal to lateral) and forward (lateral x up). */
  static double[][] modelAxes(final StudioCharacterGlb.Model m, final StudioCharacterMapper.Mapping map) {
    final int[] anchors = map.anchors;
    final double[] lateral = Mat3.normalized(Mat3.sub(pivot(m, anchors[StudioCharacterMapper.LEFT_ARM]), pivot(m, anchors[StudioCharacterMapper.RIGHT_ARM])));
    double[] up = Mat3.sub(pivot(m, anchors[StudioCharacterMapper.NECK]), pivot(m, anchors[StudioCharacterMapper.HIPS]));
    up = Mat3.normalized(Mat3.sub(up, Mat3.mulS(lateral, Mat3.dot(up, lateral))));
    return new double[][] {lateral, up, Mat3.cross(lateral, up)};
  }

  /** Computes the calibration. Returns a result with blockers when it cannot be calibrated; never throws for a data problem. */
  public static Result calibrate(final StudioCharacterGlb.Model m, final StudioCharacterMapper.Mapping map, final StudioNativeProfiles.Profile profile, final StudioNativeReference ref, final Options opt) {
    return calibrate(m, map, profile, ref, opt, null, null);
  }

  /**
   * The same calibration with an optional progress callback and cancellation for the optimizer (V3). The comparison preview calls this so that the skin it shows is produced by exactly the code path
   * that Accept uses; a cancelled optimizer leaves the weights as they were ({@code repairReason} says why).
   */
  static Result calibrate(final StudioCharacterGlb.Model m, final StudioCharacterMapper.Mapping map, final StudioNativeProfiles.Profile profile, final StudioNativeReference ref, final Options opt,
                          final StudioWeightOptimizer.Progress progress, final java.util.function.BooleanSupplier cancel) {
    return calibrate(m, map, profile, ref, opt, progress, cancel, null);
  }

  /** With {@code recorded} the repair step publishes that already computed repair instead of solving; it must have been computed from exactly the same skin. */
  static Result calibrate(final StudioCharacterGlb.Model m, final StudioCharacterMapper.Mapping map, final StudioNativeProfiles.Profile profile, final StudioNativeReference ref, final Options opt,
                          final StudioWeightOptimizer.Progress progress, final java.util.function.BooleanSupplier cancel, final RepairRecord recorded) {
    final Result r = new Result();
    r.sourceSha256 = m.sha256;
    if(!map.accepted()) {
      r.issues.add(new Issue("MAPPING_NOT_ACCEPTED", "The skeleton mapping is not accepted yet.", true));
      return r;
    }
    if(!ref.profile.id().equals(profile.id())) {
      r.issues.add(new Issue("PROFILE_MISMATCH", "The native reference belongs to another character.", true));
      return r;
    }
    final int n = m.jointCount;
    final int[] anchors = map.anchors;
    final double[][] modelAxes = modelAxes(m, map);
    final double[] lateral = modelAxes[0];
    final double[] up = modelAxes[1];
    if(up[1] < 0.985) {
      r.issues.add(new Issue("NOT_Y_UP", String.format(Locale.ROOT, "The model is not upright along +Y in its own coordinates (the body's up direction is %.1f degrees from +Y). The accepted scale rule measures the height along +Y; apply the rotation in your 3D tool and export again.", Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, up[1]))))), true));
      return r;
    }
    final double[] forward = modelAxes[2];
    final double[] basis = Mat3.columns(lateral, up, forward);
    final double[] axes = Mat3.mul(Mat3.diag(1, -1, -1), Mat3.transpose(basis));
    r.axes = axes;

    // native reference pose: key 0 of clip 0
    final StudioNativeReference.NativeClip clip0 = ref.calibrationClips.get(0);
    final int parts = profile.nativeParts();
    final double[][] R = new double[parts][];
    final double[][] t = new double[parts][3];
    for(int i = 0; i < parts; i++) {
      final short[] q = clip0.poses[0][i];
      R[i] = StudioNativeReference.rotation(q[0], q[1], q[2]);
      t[i] = new double[] {q[3], q[4], q[5]};
    }
    // heights
    double nlo = Double.MAX_VALUE, nhi = -Double.MAX_VALUE;
    for(final int part : ref.spec.heightParts()) {
      for(final double[] v : ref.vertices[part]) {
        final double y = R[part][3] * v[0] + R[part][4] * v[1] + R[part][5] * v[2] + t[part][1];
        nlo = Math.min(nlo, y);
        nhi = Math.max(nhi, y);
      }
    }
    r.nativeBodyHeight = nhi - nlo;
    // The imported mesh height is the extent of the stored y values (exact in double precision), measured along +Y as the accepted pipeline does.
    double mlo = Double.MAX_VALUE, mhi = -Double.MAX_VALUE;
    for(int v = 0; v < m.vertexCount; v++) {
      mlo = Math.min(mlo, m.positions[v * 3 + 1]);
      mhi = Math.max(mhi, m.positions[v * 3 + 1]);
    }
    r.meshHeight = mhi - mlo;
    if(r.meshHeight <= 1e-9 || r.nativeBodyHeight <= 1e-9) {
      r.issues.add(new Issue("HEIGHT", "The model or the native body has no height.", true));
      return r;
    }
    final double scale = r.nativeBodyHeight / r.meshHeight;
    final double[] gl = Mat3.scale(axes, scale);

    // all native poses of the calibration clips
    final List<short[][]> all = new ArrayList<>();
    for(final StudioNativeReference.NativeClip c : ref.calibrationClips) {
      for(final short[][] key : c.poses) {
        all.add(key);
      }
    }
    final double[][] linears = new double[15][];
    final JsonArray roleFit = new JsonArray();
    for(int role = 0; role < 15; role++) {
      final int pr = profile.partOfRole(role);
      if(CHILD_ROLE[role] >= 0) {
        final int child = CHILD_ROLE[role];
        final int pc = profile.partOfRole(child);
        final double[][] ends = new double[all.size()][];
        for(int k = 0; k < ends.length; k++) {
          final short[][] key = all.get(k);
          final double[] rot = StudioNativeReference.rotation(key[pr][0], key[pr][1], key[pr][2]);
          ends[k] = Mat3.mulVec(Mat3.transpose(rot), new double[] {key[pc][3] - key[pr][3], key[pc][4] - key[pr][4], key[pc][5] - key[pr][5]});
        }
        double[] end = new double[3];
        for(int c = 0; c < 3; c++) {
          final double[] col = new double[ends.length];
          for(int k = 0; k < col.length; k++) {
            col[k] = ends[k][c];
          }
          end[c] = Mat3.median(col);
        }
        JsonObject geometry = null;
        if(ref.spec.geometry()) {
          final double[][] vp = ref.vertices[pr];
          final double[] mp = new double[3];
          for(final double[] v : vp) {
            for(int c = 0; c < 3; c++) {
              mp[c] += v[c] / vp.length;
            }
          }
          final double[] cov = new double[9];
          for(final double[] v : vp) {
            final double[] d = Mat3.sub(v, mp);
            for(int a = 0; a < 3; a++) {
              for(int b = 0; b < 3; b++) {
                cov[a * 3 + b] += d[a] * d[b];
              }
            }
          }
          double[] u = Mat3.principalAxis(cov);
          final double[][] cv = ref.vertices[pc];
          final double[] wcMean = new double[3];
          for(final double[] v : cv) {
            final double[] w = Mat3.add(Mat3.mulVec(R[pc], v), t[pc]);
            for(int c = 0; c < 3; c++) {
              wcMean[c] += w[c] / cv.length;
            }
          }
          final double[] toChild = Mat3.sub(Mat3.mulVec(Mat3.transpose(R[pr]), Mat3.sub(wcMean, t[pr])), mp);
          if(Mat3.dot(u, toChild) < 0) {
            u = Mat3.mulS(u, -1);
          }
          final double angle = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, Mat3.dot(u, toChild) / Mat3.norm(toChild)))));
          end = Mat3.mulS(u, Mat3.norm(toChild));
          geometry = new JsonObject();
          geometry.add("axis_local", vec(u));
          geometry.addProperty("angle_to_child_centroid_deg", angle);
          geometry.addProperty("length", Mat3.norm(toChild));
        }
        final double[] d = Mat3.sub(pivot(m, anchors[child]), pivot(m, anchors[role]));
        if(Mat3.norm(d) < 1e-9 || Mat3.norm(end) < 1e-9) {
          r.issues.add(new Issue("BONE_LENGTH", "The " + StudioCharacterMapper.ROLES[role] + " bone has no length (imported or native).", true));
          return r;
        }
        // The roll of a limb bone is referenced to the imported model's own forward axis (lateral x up, the same axes that orient the rigid roles), which the native reference forward (-Z)
        // corresponds to. Version 12B.1-2 and earlier used a fixed +Z, which is only the forward axis of a model that faces +Z.
        final double[] sf = Mat3.frame(d, forward);
        final double[] tf = Mat3.frame(end, Mat3.mulVec(Mat3.transpose(R[pr]), new double[] {0, 0, -1}));
        final double stretch = Mat3.norm(end) / Mat3.norm(d);
        linears[role] = Mat3.mul(Mat3.mul(tf, Mat3.diag(stretch, scale, scale)), Mat3.transpose(sf));
        double sq = 0;
        for(final double[] e : ends) {
          for(int c = 0; c < 3; c++) {
            sq += (e[c] - end[c]) * (e[c] - end[c]);
          }
        }
        final JsonObject rec = new JsonObject();
        rec.addProperty("role", role);
        rec.addProperty("native_part", pr);
        rec.addProperty("native_child", pc);
        rec.addProperty("axial_scale", stretch);
        rec.addProperty("endpoint_rms_variation", Math.sqrt(sq / (ends.length * 3.0)));
        if(geometry != null) {
          rec.add("geometry_axis", geometry);
        }
        roleFit.add(rec);
      } else {
        linears[role] = Mat3.mul(Mat3.transpose(R[pr]), gl);
      }
    }
    r.roleLinears = linears;

    // rotation basis of every joint: the orthogonal factor of its role's linear map
    r.bases = new double[n][];
    final double[][] roleBase = new double[15][];
    for(int role = 0; role < 15; role++) {
      final double[] p = Mat3.polar(linears[role]);
      if(p == null || Mat3.det(p) <= 0) {
        r.issues.add(new Issue("BASIS", "The calibration of " + StudioCharacterMapper.ROLES[role] + " is degenerate (no proper rotation).", true));
        return r;
      }
      roleBase[role] = p;
    }
    for(int j = 0; j < n; j++) {
      r.bases[j] = roleBase[map.role[j]];
    }
    final double det2 = Mat3.det(linears[StudioCharacterMapper.TORSO]);
    r.scale = Math.cbrt(det2);
    r.hipsReference = t[profile.hipsPart()].clone();
    final int hipsJoint = anchors[StudioCharacterMapper.HIPS];
    // The imported hips joint goes to the native hips origin of the reference pose.
    r.rootTarget = r.hipsReference.clone();

    // weights (the model's own, unless the explicit stray cleanup is requested)
    r.joints = m.joints.clone();
    r.weights = m.weights.clone();
    if(opt.strayCleanup()) {
      applyStrayCleanup(m, map, r);
    }
    if(opt.repair() != RepairMode.OFF) {
      if(recorded == null) {
        applyRepair(m, map, profile, ref, r, opt.repair(), progress, cancel);
      } else if(!replayRepair(r, opt.repair(), recorded)) {
        r.issues.add(new Issue("REPAIR_REPLAY", "The saved repair does not belong to this skin. Compare again.", true));
        return r;
      }
    }
    for(int v = 0; v < m.vertexCount; v++) {
      double s = 0;
      for(int k = 0; k < 4; k++) {
        s += r.weights[v * 4 + k];
      }
      if(opt.normalizeWeights() && Math.abs(s - 1) > StudioCharacterGlb.WEIGHT_SUM_WARN) {
        if(!Double.isFinite(s) || Math.abs(s - 1) > StudioCharacterGlb.WEIGHT_SUM_ERROR) {
          r.issues.add(new Issue("WEIGHT_NORMALIZATION", "Derived weights are outside the safe normalization tolerance at vertex " + v + ".", true));
          return r;
        }
        final double sum = s;
        s = 0;
        for(int k = 0; k < 4; k++) {
          final int index = v * 4 + k;
          r.weights[index] = (float)(r.weights[index] / sum);
          s += r.weights[index];
        }
        r.normalizedVertices++;
      }
      r.maxWeightSumError = Math.max(r.maxWeightSumError, Math.abs(s - 1));
    }
    if(r.maxWeightSumError > StudioCharacterGlb.WEIGHT_SUM_WARN) {
      r.issues.add(new Issue("WEIGHT_SUM_RUNTIME", String.format(Locale.ROOT, "Skin weights sum to 1 only within %.1e. The runtime requires 1e-6.", r.maxWeightSumError), opt.normalizeWeights()));
    }

    final StudioSeamGroups seams = StudioSeamGroups.of(m);
    r.seamSharedGroups = seams.sharedGroups;
    r.seamDivergingGroups = seams.divergingGroups(r.joints, r.weights);

    // ground: the lowest point of the imported body at the reference pose sits on the native floor
    final double[][] mapping = new double[n][];
    final int[] driver = new int[n];
    for(int j = 0; j < n; j++) {
      driver[j] = profile.partOfRole(map.role[j]);
      mapping[j] = Mat3.mul(R[driver[j]], r.bases[j]);
    }
    final double[][] pos = positions(m, map.parents, mapping, r.scale, r.rootTarget);
    double maxY = -Double.MAX_VALUE;
    for(int v = 0; v < m.vertexCount; v++) {
      final double[] p = {m.positions[v * 3], m.positions[v * 3 + 1], m.positions[v * 3 + 2]};
      final double[] acc = new double[3];
      for(int k = 0; k < 4; k++) {
        final double w = r.weights[v * 4 + k];
        if(w == 0) {
          continue;
        }
        final int j = r.joints[v * 4 + k];
        final double[] x = Mat3.add(Mat3.mulVec(Mat3.scale(mapping[j], r.scale), Mat3.sub(p, pivot(m, j))), pos[j]);
        for(int c = 0; c < 3; c++) {
          acc[c] += w * x[c];
        }
      }
      maxY = Math.max(maxY, acc[1]);
    }
    r.rootTarget[1] += nhi - maxY;

    // bind.json in the V3 battle schema
    final JsonObject b = new JsonObject();
    b.addProperty("version", 3);
    b.addProperty("mode", "source_rig_preserve_lengths");
    b.addProperty("source_sha256", m.sha256);
    b.addProperty("native_sha256", profile.nativeSha256());
    b.addProperty("native_parts", parts);
    b.addProperty("hips_part", profile.hipsPart());
    final JsonArray names = new JsonArray();
    final JsonArray parents = new JsonArray();
    final JsonArray pivs = new JsonArray();
    final JsonArray drivers = new JsonArray();
    final JsonArray bases = new JsonArray();
    for(int j = 0; j < n; j++) {
      names.add(map.normalized[j]);
      parents.add(map.parents[j]);
      pivs.add(vec(pivot(m, j)));
      drivers.add(driver[j]);
      final JsonArray rows = new JsonArray();
      for(int row = 0; row < 3; row++) {
        rows.add(vec(new double[] {r.bases[j][row * 3], r.bases[j][row * 3 + 1], r.bases[j][row * 3 + 2]}));
      }
      bases.add(rows);
    }
    b.add("joint_names", names);
    b.add("parents", parents);
    b.add("source_pivots", pivs);
    b.add("native_drivers", drivers);
    b.add("rotation_bases", bases);
    b.addProperty("scale", r.scale);
    b.add("root_target", vec(r.rootTarget));
    b.add("native_hips_reference", vec(r.hipsReference));
    b.addProperty("intent", StudioNativeProfiles.isField(profile)
      ? "Field: native part rotations drive the imported skeleton (source proportions and weights preserved); Studio-only calibrated preview."
      : "Battle: native part rotations drive the imported skeleton (source proportions and weights preserved); Studio-only calibrated preview (Phase 12B.1).");
    b.addProperty("native_fingerprint", ref.fingerprint);
    b.addProperty("native_body_height", r.nativeBodyHeight);
    if(profile.weapon().hasProp() && !profile.weapon().family().equals("bow")) {
      b.addProperty("spear_part", profile.weapon().parts()[0]);
    }
    b.add("role_fit", roleFit);
    final JsonObject cal = new JsonObject();
    cal.addProperty("calibration_version", VERSION);
    cal.addProperty("studio_only", true);
    cal.addProperty("axes_mode", ref.spec.axesMode());
    cal.addProperty("mesh_height", r.meshHeight);
    cal.addProperty("stray_cleanup", r.strayCleanupApplied);
    b.add("calibration", cal);
    r.bind = b;
    // a rotation basis must be a proper rotation
    for(int role = 0; role < 15; role++) {
      final double[] rb = roleBase[role];
      final double[] should = Mat3.mul(rb, Mat3.transpose(rb));
      double err = 0;
      for(int i = 0; i < 9; i++) {
        err = Math.max(err, Math.abs(should[i] - (i % 4 == 0 ? 1 : 0)));
      }
      if(err > 1e-9 || !finite(rb)) {
        r.issues.add(new Issue("BASIS_NOT_ROTATION", "The calibration of " + StudioCharacterMapper.ROLES[role] + " is not a proper rotation.", true));
      }
    }
    r.tornEdges = -1;
    return r;
  }

  /** How much the skin tears in the original animations: edges whose posed length is more than twice their rest length. Information only; nothing is repaired. */
  public record Tearing(int tornEdges, int worstKeyEdges, double longest, int keys) { }

  /**
   * M5-F.2C: seams of the mesh. {@code groups} are distinct positions, {@code sharedGroups} those held by several vertices (texture or normal seams), {@code divergingGroups} those whose members
   * carry different skin weights, {@code openGroups} those whose members drift apart under pose in the measured keys (more than 1e-4 of the native body height) and {@code worstGap} the largest
   * such drift in native units.
   */
  public record SeamStats(int groups, int sharedGroups, int divergingGroups, int openGroups, double worstGap, int keys) { }

  /**
   * Measures skin tearing with the accepted preparation's own criterion ({@code repair_weights.py}: posed length more than twice the rest length and longer than a minimum, in any pose of the
   * original clips). The minimum is 1.2 percent of the native body height (1 unit for the 80-unit field models the criterion was written for). This is a measurement for the user and for the next
   * phase; it changes nothing.
   */
  public static Tearing measureTearing(final StudioCharacterGlb.Model m, final StudioCharacterMapper.Mapping map, final StudioNativeProfiles.Profile profile, final StudioNativeReference ref,
                                       final Result r, final int[] joints, final float[] weights) {
    return new StudioTearMeter(m, map, profile, r, ref.calibrationClips).measure(joints, weights).tearing();
  }

  /**
   * Runs the torn-skin repair on the result's weights when the mode asks for it. The clips measured are every original clip offered for the character (the seven standard clips and its retail
   * Additions), because a pose that tears in an Addition is as visible as one in the idle. Records the decision either way.
   */
  static StudioTearMeter repairMeter(final StudioCharacterGlb.Model m, final StudioCharacterMapper.Mapping map, final StudioNativeProfiles.Profile profile, final StudioNativeReference ref, final Result r) {
    return new StudioTearMeter(m, map, profile, r, measuredClips(profile, ref).stream().map(MeasuredClip::clip).filter(java.util.Objects::nonNull).toList());
  }

  /** One clip of the tear meter's list, in the meter's order. {@code clip} is null for a catalogued clip the meter leaves out, and {@code problem} then says why. */
  record MeasuredClip(String id, String sha256, String problem, StudioNativeReference.NativeClip clip) { }

  /**
   * The clips the tear meter measures (the calibration clips, then every usable retail Addition clip) together with the ones it leaves out, so that a cached comparison can tell when
   * availability or content changes. A missing or unreadable Addition file is not measured.
   */
  static List<MeasuredClip> measuredClips(final StudioNativeProfiles.Profile profile, final StudioNativeReference ref) {
    final List<MeasuredClip> out = new ArrayList<>();
    for(final StudioNativeReference.NativeClip clip : ref.calibrationClips) {
      out.add(new MeasuredClip(clip.name, clip.sha256, "", clip));
    }
    if(StudioNativeProfiles.isField(profile)) {
      return out;
    }
    for(final StudioNativeClips.ClipSpec spec : StudioNativeClips.additionCatalogue(profile, ref.filesDir)) {
      final String id = spec.drgnDir() + "/" + spec.slot();
      String sha = "";
      try {
        if(!Files.isRegularFile(spec.file())) {
          out.add(new MeasuredClip(id, sha, "missing", null));
          continue;
        }
        sha = StudioCharacterGlb.sha256(Files.readAllBytes(spec.file()));
        if(!StudioNativeClips.matches(spec.file(), profile.nativeParts())) {
          out.add(new MeasuredClip(id, sha, "not a clip of this model", null));
          continue;
        }
        out.add(new MeasuredClip(id, sha, "", StudioNativeReference.readClip(spec.file(), profile.nativeParts())));
      } catch(final IOException | RuntimeException e) {
        out.add(new MeasuredClip(id, sha, "unreadable", null));
      }
    }
    return out;
  }

  /** How often each solver has run in this process: evidence that publishing a previewed skin does not solve again. */
  static final java.util.concurrent.atomic.AtomicInteger OPTIMIZER_SOLVES = new java.util.concurrent.atomic.AtomicInteger();
  static final java.util.concurrent.atomic.AtomicInteger SEAM_REPAIR_SOLVES = new java.util.concurrent.atomic.AtomicInteger();

  /** Everything the repair step put into a result, so that an already computed repair can be published without solving again. */
  record RepairRecord(boolean applied, String method, String reason, StudioWeightRepair.Params params, Tearing tearBefore, Tearing tearAfter, SeamStats seamBefore, SeamStats seamAfter,
                      List<WeightEdit> edits, StudioWeightOptimizer.Report report) {
    static RepairRecord of(final Result r) {
      return new RepairRecord(r.repairApplied, r.repairMethod, r.repairReason, r.repairParams, r.tearBefore, r.tearAfter, r.seamBefore, r.seamAfter, List.copyOf(r.repairEdits), r.optimizerReport);
    }
  }

  /** Puts a recorded repair into the result, only if every edit starts from the weights the result has now. */
  private static boolean replayRepair(final Result r, final RepairMode mode, final RepairRecord rec) {
    if(!rec.method().equals(mode == RepairMode.OPTIMIZER ? "optimizer" : "seam-aware") || !rec.applied() && !rec.edits().isEmpty()) {
      return false;
    }
    for(final WeightEdit e : rec.edits()) {
      final int base = e.vertex() * 4;
      if(e.vertex() < 0 || base + 4 > r.joints.length) {
        return false;
      }
      for(int k = 0; k < 4; k++) {
        if(r.joints[base + k] != e.oldJoints()[k] || Float.floatToIntBits(r.weights[base + k]) != Float.floatToIntBits(e.oldWeights()[k])) {
          return false;
        }
      }
    }
    for(final WeightEdit e : rec.edits()) {
      System.arraycopy(e.newJoints(), 0, r.joints, e.vertex() * 4, 4);
      System.arraycopy(e.newWeights(), 0, r.weights, e.vertex() * 4, 4);
    }
    r.repairApplied = rec.applied();
    r.repairMethod = rec.method();
    r.repairReason = rec.reason();
    r.repairParams = rec.params();
    r.tearBefore = rec.tearBefore();
    r.tearAfter = rec.tearAfter();
    r.seamBefore = rec.seamBefore();
    r.seamAfter = rec.seamAfter();
    r.repairEdits.addAll(rec.edits());
    r.optimizerReport = rec.report();
    return true;
  }

  static void applyRepair(final StudioCharacterGlb.Model m, final StudioCharacterMapper.Mapping map, final StudioNativeProfiles.Profile profile, final StudioNativeReference ref, final Result r,
                          final RepairMode mode, final StudioWeightOptimizer.Progress progress, final java.util.function.BooleanSupplier cancel) {
    final StudioTearMeter meter = repairMeter(m, map, profile, ref, r);
    final StudioTearMeter.Measurement before = meter.measure(r.joints, r.weights);
    r.tearBefore = before.tearing();
    r.tearAfter = before.tearing();
    final StudioWeightRepair.Outcome out;
    if(mode == RepairMode.OPTIMIZER) {
      OPTIMIZER_SOLVES.incrementAndGet();
      final StudioWeightOptimizer.Run run =StudioWeightOptimizer.run(meter, m.jointCount, map.parents, r.joints, r.weights, StudioWeightOptimizer.DEFAULT, cancel, progress);
      out = run.outcome();
      r.optimizerReport = run.report();
      r.repairMethod = "optimizer";
    } else {
      SEAM_REPAIR_SOLVES.incrementAndGet();
      out = StudioWeightRepair.run(meter, m.jointCount, r.joints, r.weights);
      r.repairMethod = "seam-aware";
    }
    r.tearAfter = out.after();
    r.repairParams = out.params();
    r.seamBefore = out.seamBefore();
    r.seamAfter = out.seamAfter();
    if(!out.applied()) {
      r.seamAfter = out.seamBefore();
      r.repairReason = r.optimizerReport != null ? r.optimizerReport.reason()
        : "The repair did not lower the worst-pose tear count (" + before.tearing().worstKeyEdges() + "), so the weights were kept as they are.";
      return;
    }
    System.arraycopy(out.joints(), 0, r.joints, 0, r.joints.length);
    System.arraycopy(out.weights(), 0, r.weights, 0, r.weights.length);
    r.repairEdits.addAll(out.edits());
    r.repairApplied = true;
    r.repairReason = "Applied (" + "worst pose of the original animations: " + before.tearing().worstKeyEdges() + " torn edges before, " + out.after().worstKeyEdges() + " after; "
      + out.edits().size() + " vertices changed).";
  }

  static JsonObject seamJson(final SeamStats s) {
    final JsonObject o = new JsonObject();
    if(s != null) {
      o.addProperty("positions", s.groups());
      o.addProperty("shared_positions", s.sharedGroups());
      o.addProperty("diverging_skin", s.divergingGroups());
      o.addProperty("open_under_pose", s.openGroups());
      o.addProperty("worst_gap", s.worstGap());
      o.addProperty("keys", s.keys());
    }
    return o;
  }

  /** Joint positions at a pose (palette of prepare_lavitz_rig.py): chained pivot differences through the mapping times the one scale. */
  static double[][] positions(final StudioCharacterGlb.Model m, final int[] parents, final double[][] mapping, final double scale, final double[] rootPosition) {
    final int n = m.jointCount;
    final double[][] pos = new double[n][];
    final boolean[] done = new boolean[n];
    int left = n;
    int guard = 0;
    while(left > 0 && guard++ <= n) {
      for(int j = 0; j < n; j++) {
        if(done[j]) {
          continue;
        }
        if(parents[j] < 0) {
          pos[j] = rootPosition.clone();
        } else if(done[parents[j]]) {
          final double[] d = Mat3.mulS(Mat3.mulVec(mapping[parents[j]], Mat3.sub(pivot(m, j), pivot(m, parents[j]))), scale);
          pos[j] = Mat3.add(pos[parents[j]], d);
        } else {
          continue;
        }
        done[j] = true;
        left--;
      }
    }
    return pos;
  }

  private static boolean finite(final double[] a) {
    for(final double d : a) {
      if(!Double.isFinite(d)) {
        return false;
      }
    }
    return true;
  }

  private static JsonArray vec(final double[] v) {
    final JsonArray a = new JsonArray();
    for(final double d : v) {
      a.add(d);
    }
    return a;
  }

  /**
   * The accepted pipeline's stray-vertex cleanup ({@code fit_native_candidates.py}): a vertex that carries weight on the stray root joint takes the joint and weight slots of the nearest vertex that
   * never refers to that joint. It is a derivative of the weights only (positions are untouched, nothing is deleted) and every edit is recorded.
   */
  static void applyStrayCleanup(final StudioCharacterGlb.Model m, final StudioCharacterMapper.Mapping map, final Result r) {
    final List<Integer> strays = new ArrayList<>();
    for(int j = 0; j < m.jointCount; j++) {
      if(map.rule[j] == StudioCharacterMapper.Rule.STRAY_ROOT) {
        strays.add(j);
      }
    }
    if(strays.isEmpty()) {
      return;
    }
    final int n = m.vertexCount;
    final boolean[] refers = new boolean[n];
    final boolean[] bad = new boolean[n];
    for(int v = 0; v < n; v++) {
      for(int k = 0; k < 4; k++) {
        if(strays.contains(m.joints[v * 4 + k])) {
          refers[v] = true;
          if(m.weights[v * 4 + k] > 0) {
            bad[v] = true;
          }
        }
      }
    }
    final List<Integer> good = new ArrayList<>();
    for(int v = 0; v < n; v++) {
      if(!refers[v]) {
        good.add(v);
      }
    }
    for(int v = 0; v < n; v++) {
      if(!bad[v]) {
        continue;
      }
      int best = -1;
      double bestD = Double.MAX_VALUE;
      for(final int g : good) {
        final double dx = (double)m.positions[g * 3] - m.positions[v * 3], dy = (double)m.positions[g * 3 + 1] - m.positions[v * 3 + 1], dz = (double)m.positions[g * 3 + 2] - m.positions[v * 3 + 2];
        final double d = dx * dx + dy * dy + dz * dz;
        if(d < bestD) {
          bestD = d;
          best = g;
        }
      }
      final int[] oj = new int[4];
      final float[] ow = new float[4];
      final int[] nj = new int[4];
      final float[] nw = new float[4];
      for(int k = 0; k < 4; k++) {
        oj[k] = r.joints[v * 4 + k];
        ow[k] = r.weights[v * 4 + k];
        nj[k] = m.joints[best * 4 + k];
        nw[k] = m.weights[best * 4 + k];
        r.joints[v * 4 + k] = nj[k];
        r.weights[v * 4 + k] = nw[k];
      }
      r.weightEdits.add(new WeightEdit(v, best, oj, ow, nj, nw));
    }
    r.strayCleanupApplied = !r.weightEdits.isEmpty();
  }

  // ---- files -----------------------------------------------------------------------------------------------------------------------------------------------------------

  public static byte[] meshTrls(final StudioCharacterGlb.Model m) {
    final int n = m.vertexCount;
    final ByteBuffer b = ByteBuffer.allocate(16 + n * 32 + m.indices.length * 4).order(ByteOrder.LITTLE_ENDIAN);
    b.putInt(0x534c5254).putInt(1).putInt(n).putInt(m.indices.length);
    for(final float f : m.positions) {
      b.putFloat(f);
    }
    for(final float f : m.normals) {
      b.putFloat(f);
    }
    for(final float f : m.uvs) {
      b.putFloat(f);
    }
    for(final int i : m.indices) {
      b.putInt(i);
    }
    return b.array();
  }

  public static byte[] weightsBin(final int vertices, final int jointCount, final int[] joints, final float[] weights) {
    final ByteBuffer b = ByteBuffer.allocate(20 + vertices * 32).order(ByteOrder.LITTLE_ENDIAN);
    b.putInt(0x52574754).putInt(1).putInt(vertices).putInt(4).putInt(jointCount);
    for(final int j : joints) {
      b.putInt(j);
    }
    for(final float w : weights) {
      b.putFloat(w);
    }
    return b.array();
  }

  public static String textureFileName(final StudioCharacterGlb.Model m) {
    return m.textureMime.equals("image/png") ? "basecolor.png" : "basecolor.jpg";
  }

  /**
   * Writes the isolated Studio rig payload ({@code bind.json}, {@code mesh.trls}, {@code native-weights.bin}, the texture bytes unchanged, {@code manifest.json}, and the weight derivative record) into
   * {@code dir}. The folder must be empty or missing; nothing outside it is touched.
   */
  public static void writeRig(final Path dir, final StudioCharacterGlb.Model m, final Result r, final String intakeId, final String profileId) throws IOException {
    if(!r.ok()) {
      throw new IOException("The calibration has blockers; no rig was written.");
    }
    AssetPublication.locked(dir, target -> {
      AssetPublication.recover(target, StudioCharacterCalibration::validateRig, path -> { });
      final String revision = AssetPublication.revision(target);
      if(!revision.isEmpty()) {
        try(var s = Files.list(target)) {
          if(s.findAny().isPresent()) {
            throw new IOException("The folder " + target + " already has files; nothing was overwritten.");
          }
        }
      }
      AssetPublication.publish(target, revision, stage -> generateRig(stage, m, r, intakeId, profileId),
        StudioCharacterCalibration::validateRig, path -> { });
      return null;
    });
  }

  static void generateRig(final Path dir, final StudioCharacterGlb.Model m, final Result r, final String intakeId, final String profileId) throws IOException {
    Files.createDirectories(dir);
    final byte[] bind = GSON.toJson(r.bind).getBytes(StandardCharsets.UTF_8);
    final byte[] mesh = meshTrls(m);
    final byte[] weights = weightsBin(m.vertexCount, m.jointCount, r.joints, r.weights);
    final String tex = textureFileName(m);
    Files.write(dir.resolve("bind.json"), bind);
    Files.write(dir.resolve("mesh.trls"), mesh);
    Files.write(dir.resolve("native-weights.bin"), weights);
    Files.write(dir.resolve(tex), m.textureBytes);
    final JsonObject files = new JsonObject();
    files.addProperty("bind.json", StudioCharacterGlb.sha256(bind));
    files.addProperty("mesh.trls", StudioCharacterGlb.sha256(mesh));
    files.addProperty("native-weights.bin", StudioCharacterGlb.sha256(weights));
    files.addProperty(tex, StudioCharacterGlb.sha256(m.textureBytes));
    final JsonObject wd = new JsonObject();
    wd.addProperty("stray_cleanup_applied", r.strayCleanupApplied);
    wd.addProperty("edited_vertices", r.weightEdits.size());
    if(r.normalizedVertices > 0) {
      wd.addProperty("normalized_vertices", r.normalizedVertices);
    }
    wd.addProperty("note", (r.strayCleanupApplied
      ? "Stray-vertex cleanup (edits): the listed vertices took the joint and weight slots of the nearest vertex that never refers to the stray root (the accepted pipeline's cleanup). "
      : "") + (r.repairApplied
      ? (r.optimizerReport != null ? "Torn-skin repair (torn_skin_repair, optional, optimizer): the weights around edges that stretch more than twice in the original animations were re-solved by a constrained optimizer over the points of the surface (nonnegative, sum to one, at most four joints, vertices that share a position keep identical skin); every changed vertex is listed with its old and new skin. " : "Torn-skin repair (torn_skin_repair, optional, seam-aware): the weights around edges that stretch more than twice in the original animations were smoothed over the points of the surface, so vertices that share a position keep identical skin; every changed vertex is listed with its old and new skin. ")
      : "") + (r.strayCleanupApplied || r.repairApplied
      ? "These are derivatives of the skin weights only: positions are untouched, nothing is deleted, the original GLB is unchanged."
      : "The model's original skin weights are used as stored."));
    final JsonArray edits = new JsonArray();
    for(final WeightEdit e : r.weightEdits) {
      final JsonObject o = new JsonObject();
      o.addProperty("vertex", e.vertex());
      o.addProperty("copied_from", e.copiedFrom());
      o.add("old_joints", ints(e.oldJoints()));
      o.add("old_weights", floats(e.oldWeights()));
      o.add("new_joints", ints(e.newJoints()));
      o.add("new_weights", floats(e.newWeights()));
      edits.add(o);
    }
    wd.add("edits", edits);
    wd.addProperty("shared_position_groups", r.seamSharedGroups);
    wd.addProperty("shared_position_groups_with_diverging_skin", r.seamDivergingGroups);
    final JsonObject rep = new JsonObject();
    rep.addProperty("applied", r.repairApplied);
    rep.addProperty("reason", r.repairReason);
    if(r.tearBefore != null) {
      rep.addProperty("torn_edges_before", r.tearBefore.tornEdges());
      rep.addProperty("worst_key_before", r.tearBefore.worstKeyEdges());
      rep.addProperty("torn_edges_after", r.tearAfter.tornEdges());
      rep.addProperty("worst_key_after", r.tearAfter.worstKeyEdges());
    }
    if(r.repairParams != null) {
      rep.addProperty("rings", r.repairParams.rings());
      rep.addProperty("alpha", r.repairParams.alpha());
      rep.addProperty("iterations", r.repairParams.iterations());
    }
    rep.addProperty("edited_vertices", r.repairEdits.size());
    if(!r.repairMethod.isEmpty()) {
      rep.addProperty("method", r.repairMethod);
    }
    if(r.optimizerReport != null) {
      final StudioWeightOptimizer.Report o = r.optimizerReport;
      final JsonObject oj = new JsonObject();
      oj.addProperty("state", o.state());
      oj.addProperty("formulation", "regional convex QP per iterative-reweighting round: fidelity + graph-Laplacian smoothness + posed edge vectors over original animation keys; one weight vector per surface point over a fixed support; stretch band [lo, hi] x rest");
      oj.addProperty("solver", "symmetric block Gauss-Seidel with an exact per-node simplex QP (primal active set), pure Java, deterministic; certificate: Frank-Wolfe gap");
      oj.addProperty("alpha", o.params().alpha());
      oj.addProperty("beta", o.params().beta());
      oj.addProperty("gamma", o.params().gamma());
      oj.addProperty("band_lo", o.params().lo());
      oj.addProperty("band_hi", o.params().hi());
      oj.addProperty("support_k", o.params().supportK());
      oj.addProperty("training_poses", o.params().poses());
      oj.addProperty("rounds", o.params().rounds());
      oj.addProperty("hop_cap", o.params().hopCap());
      oj.addProperty("cap_exception", o.params().capException());
      oj.addProperty("region_rings", o.params().rings());
      oj.addProperty("region_nodes", o.regionNodes());
      oj.addProperty("cap_exception_nodes", o.exemptNodes());
      oj.addProperty("nodes_beyond_cap_after", o.capViolationNodes());
      oj.addProperty("collapsed_triangles_worst_before", o.collapsedBefore());
      oj.addProperty("collapsed_triangles_worst_after", o.collapsedAfter());
      oj.addProperty("final_round_fw_gap", o.fwGap());
      oj.addProperty("reason", o.reason());
      rep.add("optimizer", oj);
    }
    rep.add("seams_before", seamJson(r.seamBefore));
    rep.add("seams_after", seamJson(r.seamAfter));
    // reversibility: the skin of the source model, as the runtime would store it, is identified so that "keep the skin as exported" can be checked against it
    rep.addProperty("source_weights_sha256", StudioCharacterGlb.sha256(weightsBin(m.vertexCount, m.jointCount, m.joints, m.weights)));
    rep.addProperty("revert", "Recalibrate with the torn-skin repair off: the rig is rebuilt from the source model's own weights; every listed edit's old_joints/old_weights is the source skin.");
    final JsonArray redits = new JsonArray();
    for(final WeightEdit e : r.repairEdits) {
      final JsonObject o = new JsonObject();
      o.addProperty("vertex", e.vertex());
      o.add("old_joints", ints(e.oldJoints()));
      o.add("old_weights", floats(e.oldWeights()));
      o.add("new_joints", ints(e.newJoints()));
      o.add("new_weights", floats(e.newWeights()));
      redits.add(o);
    }
    rep.add("edits", redits);
    wd.add("torn_skin_repair", rep);
    final byte[] wdb = GSON.toJson(wd).getBytes(StandardCharsets.UTF_8);
    Files.write(dir.resolve("weight-derivative.json"), wdb);
    final JsonObject man = new JsonObject();
    man.addProperty("version", 1);
    man.addProperty("character", profileId);
    man.addProperty("bind_version", 3);
    man.addProperty("source_sha256", m.sha256);
    man.addProperty("native_sha256", r.bind.get("native_sha256").getAsString());
    man.addProperty("vertices", m.vertexCount);
    man.addProperty("triangles", m.triangleCount);
    man.add("files", files);
    man.addProperty("studio_only_imported", true);
    man.addProperty("intake_id", intakeId);
    man.addProperty("calibration_version", VERSION);
    man.addProperty("weight_derivative_sha256", StudioCharacterGlb.sha256(wdb));
    man.addProperty("status", STATUS_TEXT);
    Files.writeString(dir.resolve("manifest.json"), GSON.toJson(man), StandardCharsets.UTF_8);
  }

  static void validateRig(final Path dir) throws IOException {
    try {
      AssetPublication.requirePlain(dir);
      final Set<String> names;
      try(var files = Files.list(dir)) {
        names = new java.util.HashSet<>();
        for(final Path file : files.toList()) {
          AssetPublication.requirePlain(file);
          if(!Files.isRegularFile(file)) {
            throw new IOException("Unexpected rig member: " + file);
          }
          names.add(file.getFileName().toString());
        }
      }
      final String texture = StudioRig.textureFile(dir).getFileName().toString();
      final Set<String> payload = Set.of("bind.json", "mesh.trls", "native-weights.bin", texture);
      final JsonObject manifest = JsonParser.parseString(Files.readString(dir.resolve("manifest.json"))).getAsJsonObject();
      if(!names.equals(Set.of("manifest.json", "weight-derivative.json", "bind.json", "mesh.trls", "native-weights.bin", texture))
        || !manifest.getAsJsonObject("files").keySet().equals(payload)
        || !manifest.has("weight_derivative_sha256") || !StudioCharacterProfile.changedRigFiles(dir).isEmpty()) {
        throw new IOException("Incomplete or mismatched rig payload: " + dir);
      }
      final StudioRig rig = new StudioRig(dir, manifest.get("character").getAsString());
      if(!rig.imported || !rig.sourceSha.equals(manifest.get("source_sha256").getAsString())
        || !rig.nativeModelSha.equals(manifest.get("native_sha256").getAsString())) {
        throw new IOException("Rig identity disagrees with its manifest: " + dir);
      }
      JsonParser.parseString(Files.readString(dir.resolve("weight-derivative.json"))).getAsJsonObject();
    } catch(final RuntimeException e) {
      throw new IOException("Invalid rig payload: " + dir, e);
    }
  }

  private static JsonArray ints(final int[] a) {
    final JsonArray o = new JsonArray();
    for(final int v : a) {
      o.add(v);
    }
    return o;
  }

  private static JsonArray floats(final float[] a) {
    final JsonArray o = new JsonArray();
    for(final float v : a) {
      o.add(v);
    }
    return o;
  }
}
