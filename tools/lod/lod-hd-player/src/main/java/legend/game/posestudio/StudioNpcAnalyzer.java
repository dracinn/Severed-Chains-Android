package legend.game.posestudio;

import legend.game.npc.NpcAnalysisProfile;
import org.joml.Matrix3d;
import org.joml.Vector3d;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Offline native biped proposal. An independent clip can veto, but cannot select, an assignment. */
final class StudioNpcAnalyzer {
  static final double MAX_COST = 0.25;
  static final double MIN_MARGIN = 0.10;
  private static final int SEARCH_LIMIT = 200_000;

  private static final String[] ROLES = {"Hips", "Spine1", "Neck",
    "LeftUpLeg", "LeftLeg", "LeftFoot", "RightUpLeg", "RightLeg", "RightFoot",
    "LeftArm", "LeftForeArm", "LeftHand", "RightArm", "RightForeArm", "RightHand"};
  private static final int[] PARENT = {-1, 0, 1, 0, 3, 4, 0, 6, 7, 1, 9, 10, 1, 12, 13};

  enum Outcome { AUTOMATIC, MANUAL_CONFIRMATION, ABSTAIN }

  record Features(double attachment, double endpoint, double bilateral, double posture, double coverage) {
    double cost() {
      return 0.40 * this.attachment + 0.20 * this.endpoint + 0.15 * this.bilateral
        + 0.15 * this.posture + 0.10 * this.coverage;
    }
  }

  record Assignment(Map<String, Integer> drivers, double cost, Features features) {
    Assignment {
      drivers = java.util.Collections.unmodifiableMap(new TreeMap<>(drivers));
    }
  }

  record Result(Outcome outcome, Assignment proposal, Assignment runnerUp, List<String> reasons,
                Map<String, List<StudioNpcAttachmentEvidence.Residual>> heldOutResiduals) {
    Result {
      reasons = List.copyOf(reasons);
      heldOutResiduals = java.util.Collections.unmodifiableMap(new TreeMap<>(heldOutResiduals));
    }
  }

  private StudioNpcAnalyzer() { }

  static Result analyze(final double[][][] vertices, final List<StudioNativeReference.NativeClip> fit,
                        final List<StudioNativeReference.NativeClip> heldOut, final int referenceKey,
                        final boolean leftPositiveX, final boolean sideVerified) {
    return analyze(vertices, fit, heldOut, referenceKey, leftPositiveX, sideVerified, null);
  }

  static Result analyze(final double[][][] vertices, final List<StudioNativeReference.NativeClip> fit,
                        final List<StudioNativeReference.NativeClip> heldOut, final int referenceKey,
                        final boolean leftPositiveX, final boolean sideVerified, final Map<String, Integer> manualDrivers) {
    if(vertices.length < ROLES.length || vertices.length > 32 || fit.size() < 2 || heldOut.isEmpty()) {
      return abstain("A complete biped requires separate drivers and independent motions");
    }
    final var reference = fit.getFirst();
    if(referenceKey < 0 || referenceKey >= reference.keyCount() || reference.partCount != vertices.length) {
      return abstain("Invalid native reference pose");
    }
    final var origins = new Vector3d[vertices.length];
    final var surfaces = new Vector3d[vertices.length][];
    final short[][] pose = reference.poses[referenceKey];
    double high = Double.NEGATIVE_INFINITY;
    double low = Double.POSITIVE_INFINITY;
    for(int part = 0; part < vertices.length; part++) {
      final short[] transform = pose[part];
      final var origin = origins[part] = new Vector3d(transform[3], transform[4], transform[5]);
      final var rotation = rotation(transform);
      surfaces[part] = Arrays.stream(vertices[part])
        .map(v -> rotation.transform(new Vector3d(v[0], v[1], v[2])).add(origin))
        .toArray(Vector3d[]::new);
      for(final var vertex : surfaces[part]) {
        high = Math.max(high, vertex.y);
        low = Math.min(low, vertex.y);
      }
    }
    final double height = high - low;
    if(!Double.isFinite(height) || height <= 0) return abstain("No measurable native body height");

    final var search = new Search(origins, surfaces, height, fit, leftPositiveX);
    try {
      if(manualDrivers == null) {
        search.visit(0, 0, 0);
      } else {
        search.best = search.checkManual(manualDrivers);
      }
      if(search.exhausted) return abstain("Anatomical assignment search exceeded its bound");
      if(search.best == null) return abstain("No complete supported biped assignment");
      if(!moves(search.best, fit, 10, 13) || !moves(search.best, fit, 4, 7)) {
        return abstain("Independent upper and lower limb articulation is insufficient");
      }

      final var reasons = new java.util.ArrayList<String>();
      if(!sideVerified) reasons.add("Confirm anatomical left and right");
      if(search.best.cost() > MAX_COST) reasons.add("Assignment cost exceeds the automatic limit");
      if(manualDrivers != null) {
        reasons.add("Driver roles were supplied explicitly");
      } else if(search.second == null || search.second.cost() - search.best.cost() < MIN_MARGIN) {
        reasons.add("Runner-up does not establish the required assignment margin");
      }
      if(vertices.length != ROLES.length) reasons.add("Confirm retention of each unassigned part");
      final var residuals = new TreeMap<String, List<StudioNpcAttachmentEvidence.Residual>>();
      boolean failedResidual = false;
      for(int role = 1; role < ROLES.length; role++) {
        final int parent = search.best.drivers().get(ROLES[PARENT[role]]);
        final int child = search.best.drivers().get(ROLES[role]);
        final var values = StudioNpcAttachmentEvidence.measure(parent, child, height, fit, heldOut);
        residuals.put(ROLES[role], values);
        if(values.stream().anyMatch(v -> v.p90OverHeight() > StudioNpcAttachmentEvidence.MAX_AUTOMATIC_RESIDUAL)
          || StudioNpcAttachmentEvidence.fitResidual(parent, child, height, fit) > StudioNpcAttachmentEvidence.MAX_AUTOMATIC_RESIDUAL) {
          reasons.add("Attachment residual exceeds 0.03H for " + ROLES[role]);
          failedResidual = true;
        }
      }
      if(search.bilateralMismatch(search.best) > 0.20) reasons.add("Bilateral link length mismatch exceeds 20%");
      return new Result(failedResidual ? Outcome.ABSTAIN : reasons.isEmpty() ? Outcome.AUTOMATIC : Outcome.MANUAL_CONFIRMATION,
        search.best, search.second, reasons, residuals);
    } catch(final IllegalArgumentException invalidEvidence) {
      return abstain(invalidEvidence.getMessage());
    }
  }

  private static Result abstain(final String reason) {
    return new Result(Outcome.ABSTAIN, null, null, List.of(reason), Map.of());
  }

  private static Matrix3d rotation(final short[] transform) {
    final double unit = StudioNpcAttachmentEvidence.RADIANS_PER_UNIT;
    return new Matrix3d().rotationZYX(transform[2] * unit, transform[1] * unit, transform[0] * unit);
  }

  /**
   * A standing biped's toes provide a facing cue only when both feet agree across
   * independent fit clips. Native up is -Y, so -Z forward gives +X left.
   */
  static int toeForwardSign(final double[][][] vertices, final List<StudioNativeReference.NativeClip> fit,
                            final Assignment assignment) {
    int agreedSign = 0;
    for(final var clip : fit) {
      final short[][] pose = clip.poses[0];
      for(final String role : List.of("LeftFoot", "RightFoot")) {
        final int part = assignment.drivers().get(role);
        final double[][] foot = vertices[part];
        if(foot.length < 4) return 0;
        final var rotation = rotation(pose[part]);
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        double sum = 0;
        for(final double[] v : foot) {
          final double z = rotation.transform(new Vector3d(v[0], v[1], v[2])).z;
          min = Math.min(min, z);
          max = Math.max(max, z);
          sum += z;
        }
        final double mean = sum / foot.length;
        if(min >= 0 || max <= 0 || Math.abs(mean) < 0.12 * (max - min)) return 0;
        final int sign = mean > 0 ? 1 : -1;
        if(agreedSign != 0 && sign != agreedSign) return 0;
        agreedSign = sign;
      }
    }
    return agreedSign;
  }

  private static boolean moves(final Assignment assignment, final List<StudioNativeReference.NativeClip> fit,
                               final int left, final int right) {
    for(final int role : new int[] {left, right}) {
      final int parent = assignment.drivers().get(ROLES[PARENT[role]]);
      final int child = assignment.drivers().get(ROLES[role]);
      for(final var clip : fit) {
        final var start = rotation(clip.poses[0][parent]).transpose().mul(rotation(clip.poses[0][child])).transpose();
        for(final short[][] key : clip.poses) {
          final var delta = new Matrix3d(start).mul(rotation(key[parent]).transpose()).mul(rotation(key[child]));
          if(delta.m00 + delta.m11 + delta.m22 < 1 + 2 * Math.cos(Math.toRadians(10))) return true;
        }
      }
    }
    return false;
  }

  static final class Search {
    private record Option(int part, double cost) { }
    private record Link(double attachment, double endpoint) {
      double cost() { return 0.40 * this.attachment + 0.20 * this.endpoint; }
    }

    final Vector3d[] origins;
    final Vector3d[][] surfaces;
    final double height;
    final List<StudioNativeReference.NativeClip> fit;
    final int side;
    final Link[][] links;
    final double[][] minimum;
    final int[] chosen = new int[ROLES.length];
    int visited;
    boolean exhausted;
    Assignment best;
    Assignment second;

    Search(final Vector3d[] origins, final Vector3d[][] surfaces, final double height,
           final List<StudioNativeReference.NativeClip> fit, final boolean leftPositiveX) {
      this.origins = origins;
      this.surfaces = surfaces;
      this.height = height;
      this.fit = fit;
      this.side = leftPositiveX ? 1 : -1;
      this.links = new Link[origins.length][origins.length];
      this.minimum = new double[ROLES.length][origins.length];
    }

    // Conditional on the hips, each unfinished subtree can be solved independently
    // if we allow reuse of parts and omit the nonnegative symmetry and coverage costs.
    // This relaxation only bounds the search. Real assignments still require unique parts.
    double minimumBranch(final int role, final int parent) {
      if(!Double.isNaN(this.minimum[role][parent])) return this.minimum[role][parent];
      double cheapest = Double.POSITIVE_INFINITY;
      for(int part = 0; part < this.origins.length; part++) {
        if(part == parent || part == this.chosen[0] || this.surfaces[part].length == 0
          || !this.plausible(role, parent, part)) continue;
        double cost = this.link(parent, part).cost();
        for(int child = role + 1; child < ROLES.length; child++) {
          if(PARENT[child] == role) cost += this.minimumBranch(child, part);
        }
        cheapest = Math.min(cheapest, cost);
      }
      return this.minimum[role][parent] = cheapest;
    }

    double lowerBound(final int role, final double cost) {
      double bound = cost;
      for(int next = role; next < ROLES.length; next++) {
        if(PARENT[next] < role) bound += this.minimumBranch(next, this.chosen[PARENT[next]]);
      }
      return bound / (ROLES.length - 1);
    }

    void visit(final int role, final int used, final double cost) {
      if(this.exhausted) return;
      if(role == 1) {
        for(final double[] row : this.minimum) Arrays.fill(row, Double.NaN);
      }
      if(role > 0) {
        final double bound = this.lowerBound(role, cost);
        if(!Double.isFinite(bound) || this.second != null && bound > this.second.cost() + 1e-12) return;
      }
      if(++this.visited > SEARCH_LIMIT) {
        this.exhausted = true;
        return;
      }
      if(role == ROLES.length) {
        final var candidate = this.assignment();
        if(this.best == null || candidate.cost() < this.best.cost()) {
          this.second = this.best;
          this.best = candidate;
        } else if(this.second == null || candidate.cost() < this.second.cost()) {
          this.second = candidate;
        }
        return;
      }
      final var options = new java.util.ArrayList<Option>();
      final int parent = role == 0 ? -1 : this.chosen[PARENT[role]];
      for(int part = 0; part < this.origins.length; part++) {
        final int bit = 1 << part;
        if((used & bit) != 0 || this.surfaces[part].length == 0) continue;
        if(parent >= 0 && !this.plausible(role, parent, part)) continue;
        options.add(new Option(part, parent < 0 ? 0 : this.link(parent, part).cost()));
      }
      options.sort(java.util.Comparator.comparingDouble(Option::cost).thenComparingInt(Option::part));
      for(final var option : options) {
        this.chosen[role] = option.part();
        this.visit(role + 1, used | 1 << option.part(), cost + option.cost());
      }
    }

    boolean plausible(final int role, final int parent, final int part) {
      final var from = this.origins[parent];
      final var to = this.origins[part];
      final double length = from.distance(to) / this.height;
      if(role == 1 && length <= 0.01) {
        // Two separate retail objects can share the pelvis pivot. Their surfaces must
        // distinguish them before their shoulder and thigh attachments are compared.
        final double torsoY = Arrays.stream(this.surfaces[part]).mapToDouble(v -> v.y).average().orElseThrow();
        final double hipsY = Arrays.stream(this.surfaces[parent]).mapToDouble(v -> v.y).average().orElseThrow();
        return torsoY < hipsY - 0.01 * this.height;
      }
      if(length <= 0.01 || length > 0.45) return false;
      if(role <= 2) return to.y < from.y && Math.abs(to.x - from.x) < 0.12 * this.height;
      final int sign = ROLES[role].startsWith("Left") ? this.side : -this.side;
      final double lateral = sign * (to.x - this.origins[this.chosen[0]].x);
      if(lateral < 0.01 * this.height) return false;
      if(role < 9) return to.y > from.y;
      // The reference is an upright, relaxed pose. The shoulder may sit above
      // the torso pivot, while the elbow and wrist must extend below it.
      return role == 9 || role == 12 || to.y >= from.y - 0.01 * this.height;
    }

    Link link(final int parent, final int child) {
      if(this.links[parent][child] == null) {
        final double residual = StudioNpcAttachmentEvidence.fitResidual(parent, child, this.height, this.fit);
        final double gap = Arrays.stream(this.surfaces[parent]).mapToDouble(this.origins[child]::distance).min().orElseThrow();
        this.links[parent][child] = new Link(Math.min(1, residual / 0.05), Math.min(1, gap / (0.08 * this.height)));
      }
      return this.links[parent][child];
    }

    Assignment checkManual(final Map<String, Integer> drivers) {
      if(!NpcAnalysisProfile.ROLES.equals(drivers.keySet())) return null;
      int used = 0;
      for(int role = 0; role < ROLES.length; role++) {
        final Integer part = drivers.get(ROLES[role]);
        if(part == null || part < 0 || part >= this.origins.length || this.surfaces[part].length == 0
          || (used & 1 << part) != 0) return null;
        this.chosen[role] = part;
        used |= 1 << part;
        if(role == 0) continue;
        final int parent = this.chosen[PARENT[role]];
        if(!this.plausible(role, parent, part)) return null;
      }
      return this.assignment();
    }

    Assignment assignment() {
      final var drivers = new TreeMap<String, Integer>();
      double residual = 0;
      double gap = 0;
      for(int role = 0; role < ROLES.length; role++) {
        drivers.put(ROLES[role], this.chosen[role]);
        if(role == 0) continue;
        final var link = this.link(this.chosen[PARENT[role]], this.chosen[role]);
        residual += link.attachment();
        gap += link.endpoint();
      }
      double bilateral = 0;
      int postureChecksFailed = 0;
      final var hips = this.origins[this.chosen[0]];
      for(final int left : new int[] {3, 4, 5, 9, 10, 11}) {
        final double a = this.length(drivers, left);
        final double b = this.length(drivers, left + 3);
        bilateral += Math.min(1, Math.abs(a - b) / (0.30 * Math.max(a, b)));
        final var l = this.origins[this.chosen[left]];
        final var r = this.origins[this.chosen[left + 3]];
        if(Math.abs(l.y - r.y) > 0.10 * this.height) postureChecksFailed++;
        if(Math.abs(l.z - r.z) > 0.10 * this.height) postureChecksFailed++;
        if(Math.abs((l.x + r.x) / 2 - hips.x) > 0.05 * this.height) postureChecksFailed++;
      }
      final int totalVertices = Arrays.stream(this.surfaces).mapToInt(surface -> surface.length).sum();
      final int assignedVertices = Arrays.stream(this.chosen).map(part -> this.surfaces[part].length).sum();
      final var features = new Features(residual / (ROLES.length - 1), gap / (ROLES.length - 1),
        bilateral / 6, postureChecksFailed / 18.0, 1.0 - (double)assignedVertices / totalVertices);
      return new Assignment(drivers, features.cost(), features);
    }

    double bilateralMismatch(final Assignment assignment) {
      double worst = 0;
      for(final int left : new int[] {3, 4, 5, 9, 10, 11}) {
        final double a = this.length(assignment.drivers(), left);
        final double b = this.length(assignment.drivers(), left + 3);
        worst = Math.max(worst, Math.abs(a - b) / Math.max(a, b));
      }
      return worst;
    }

    double length(final Map<String, Integer> drivers, final int role) {
      return this.origins[drivers.get(ROLES[role])].distance(this.origins[drivers.get(ROLES[PARENT[role]])]);
    }
  }

  static NpcAnalysisProfile profile(final byte[] model, final double[][][] vertices,
                                    final StudioNativeReference.NativeClip reference, final int key,
                                    final Result result, final Map<String, Integer> confirmedDrivers,
                                    final List<Integer> retainedParts, final String evidenceSha,
                                    final StudioCharacterMapper.Mapping jointRoles) throws IOException {
    if(result.outcome() == Outcome.ABSTAIN || result.proposal() == null) {
      throw new IOException("No structurally supported NPC proposal to confirm");
    }
    final boolean automatic = result.outcome() == Outcome.AUTOMATIC && confirmedDrivers == null;
    if(!automatic && confirmedDrivers == null) throw new IOException("Explicit native role and side confirmation is required");
    if(!automatic && !result.proposal().drivers().equals(confirmedDrivers)) {
      throw new IOException("Analyze the corrected assignment before confirming it");
    }
    final var drivers = automatic ? result.proposal().drivers() : confirmedDrivers;
    final var jointDrivers = Arrays.stream(jointRoles.role)
      .mapToObj(role -> drivers.get(StudioCharacterMapper.ROLES[role])).toList();
    return new NpcAnalysisProfile(NpcAnalysisProfile.VERSION, StudioCharacterGlb.sha256(model),
      StudioNativeReference.fingerprint(vertices), vertices.length, evidenceSha, reference.sha256, key,
      automatic ? NpcAnalysisProfile.Disposition.AUTOMATIC : NpcAnalysisProfile.Disposition.MANUALLY_CONFIRMED,
      drivers, retainedParts, jointDrivers);
  }
}
