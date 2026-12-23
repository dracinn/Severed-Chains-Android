package legend.game.posestudio;

import java.util.ArrayList;
import java.util.List;

/**
 * Phase 12B.1: measures how much the skin tears in a set of original animation keys, with the criterion of the accepted preparation ({@code tools/fieldintake/repair_weights.py}): an edge tears when
 * its posed length is more than twice its rest length and longer than a minimum (1.2 percent of the native body height; 1 unit for the 80-unit field models the criterion was written for). The joint
 * transforms of every key are computed once, so different weight sets can be measured cheaply. Nothing here changes any data.
 */
final class StudioTearMeter {
  /** Result of one measurement: counts, and which edges tore in any key. */
  record Measurement(StudioCharacterCalibration.Tearing tearing, boolean[] torn) { }

  final StudioCharacterGlb.Model m;
  final int[] ea;
  final int[] eb;
  final double[] rest;
  final double minLength;
  private final List<double[][]> keyLin = new ArrayList<>();
  private final List<double[][]> keyPos = new ArrayList<>();

  StudioTearMeter(final StudioCharacterGlb.Model m, final StudioCharacterMapper.Mapping map, final StudioNativeProfiles.Profile profile, final StudioCharacterCalibration.Result r,
                  final List<StudioNativeReference.NativeClip> clips) {
    this.m = m;
    final java.util.HashSet<Long> seen = new java.util.HashSet<>();
    final List<int[]> edges = new ArrayList<>();
    for(int t = 0; t < m.triangleCount; t++) {
      for(int e = 0; e < 3; e++) {
        final int a = m.indices[t * 3 + e], b = m.indices[t * 3 + (e + 1) % 3];
        final int lo = Math.min(a, b), hi = Math.max(a, b);
        if(lo != hi && seen.add(((long)lo << 32) | hi)) {
          edges.add(new int[] {lo, hi});
        }
      }
    }
    this.ea = new int[edges.size()];
    this.eb = new int[edges.size()];
    this.rest = new double[edges.size()];
    for(int i = 0; i < this.ea.length; i++) {
      this.ea[i] = edges.get(i)[0];
      this.eb[i] = edges.get(i)[1];
      final double dx = (double)m.positions[this.ea[i] * 3] - m.positions[this.eb[i] * 3], dy = (double)m.positions[this.ea[i] * 3 + 1] - m.positions[this.eb[i] * 3 + 1],
        dz = (double)m.positions[this.ea[i] * 3 + 2] - m.positions[this.eb[i] * 3 + 2];
      this.rest[i] = Math.sqrt(dx * dx + dy * dy + dz * dz) * r.scale;
    }
    this.minLength = 0.012 * r.nativeBodyHeight;
    final int n = m.jointCount;
    for(final StudioNativeReference.NativeClip clip : clips) {
      for(final short[][] key : clip.poses) {
        final double[][] mapping = new double[n][];
        for(int j = 0; j < n; j++) {
          final int part = profile.partOfRole(map.role[j]);
          mapping[j] = Mat3.mul(StudioNativeReference.rotation(key[part][0], key[part][1], key[part][2]), r.bases[j]);
        }
        final double[][] lin = new double[n][];
        for(int j = 0; j < n; j++) {
          lin[j] = Mat3.scale(mapping[j], r.scale);
        }
        this.keyLin.add(lin);
        this.keyPos.add(StudioCharacterCalibration.positions(m, map.parents, mapping, r.scale, r.rootTarget));
      }
    }
  }

  List<double[][]> keyLinears() {
    return this.keyLin;
  }

  List<double[][]> keyOffsets() {
    return this.keyPos;
  }

  int keys() {
    return this.keyLin.size();
  }

  /** Vertex positions of one key under the given skin (native units), into {@code px}. */
  void pose(final int key, final int[] joints, final float[] weights, final float[] px) {
    final double[][] lin = this.keyLin.get(key);
    final double[][] pos = this.keyPos.get(key);
    for(int v = 0; v < this.m.vertexCount; v++) {
      double x = 0, y = 0, z = 0;
      for(int k = 0; k < 4; k++) {
        final float w = weights[v * 4 + k];
        if(w == 0) {
          continue;
        }
        final int j = joints[v * 4 + k];
        final double[] l = lin[j];
        final double dx = (double)this.m.positions[v * 3] - this.m.pivots[j][0], dy = (double)this.m.positions[v * 3 + 1] - this.m.pivots[j][1], dz = (double)this.m.positions[v * 3 + 2] - this.m.pivots[j][2];
        x += w * (l[0] * dx + l[1] * dy + l[2] * dz + pos[j][0]);
        y += w * (l[3] * dx + l[4] * dy + l[5] * dz + pos[j][1]);
        z += w * (l[6] * dx + l[7] * dy + l[8] * dz + pos[j][2]);
      }
      px[v * 3] = (float)x;
      px[v * 3 + 1] = (float)y;
      px[v * 3 + 2] = (float)z;
    }
  }

  private StudioSeamGroups seamGroups;

  StudioSeamGroups seams() {
    if(this.seamGroups == null) {
      this.seamGroups = StudioSeamGroups.of(this.m);
    }
    return this.seamGroups;
  }

  /**
   * M5-F.2C: how far the members of every shared-position group drift apart under pose. A group is open in a key when two members are more than 1e-4 of the native body height apart; the
   * worst gap is over all groups and keys. Unlike the tear count this sees cracks along texture seams, which no mesh edge crosses.
   */
  StudioCharacterCalibration.SeamStats measureSeams(final int[] joints, final float[] weights) {
    final StudioSeamGroups sg = this.seams();
    final float[] px = new float[this.m.vertexCount * 3];
    final boolean[] open = new boolean[sg.groupCount];
    final double tolerance = 1e-4 * (this.minLength / 0.012);
    double worst = 0;
    for(int key = 0; key < this.keyLin.size(); key++) {
      this.pose(key, joints, weights, px);
      for(int g = 0; g < sg.groupCount; g++) {
        if(sg.size(g) < 2) {
          continue;
        }
        final int a = sg.members[sg.start[g]];
        for(int i = sg.start[g] + 1; i < sg.start[g + 1]; i++) {
          final int b = sg.members[i];
          final double dx = (double)px[a * 3] - px[b * 3], dy = (double)px[a * 3 + 1] - px[b * 3 + 1], dz = (double)px[a * 3 + 2] - px[b * 3 + 2];
          final double gap = Math.sqrt(dx * dx + dy * dy + dz * dz);
          worst = Math.max(worst, gap);
          if(gap > tolerance) {
            open[g] = true;
          }
        }
      }
    }
    int openGroups = 0;
    for(final boolean o : open) {
      if(o) {
        openGroups++;
      }
    }
    return new StudioCharacterCalibration.SeamStats(sg.groupCount, sg.sharedGroups, sg.divergingGroups(joints, weights), openGroups, worst, this.keyLin.size());
  }

  Measurement measure(final int[] joints, final float[] weights) {
    final float[] px = new float[this.m.vertexCount * 3];
    final boolean[] torn = new boolean[this.rest.length];
    int worstKey = 0;
    double longest = 0;
    for(int key = 0; key < this.keyLin.size(); key++) {
      this.pose(key, joints, weights, px);
      int count = 0;
      for(int i = 0; i < this.rest.length; i++) {
        if(this.rest[i] <= 1e-5) {
          continue;
        }
        final int a = this.ea[i], b = this.eb[i];
        final double dx = (double)px[a * 3] - px[b * 3], dy = (double)px[a * 3 + 1] - px[b * 3 + 1], dz = (double)px[a * 3 + 2] - px[b * 3 + 2];
        final double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if(len / this.rest[i] > 2 && len > this.minLength) {
          torn[i] = true;
          count++;
          longest = Math.max(longest, len);
        }
      }
      worstKey = Math.max(worstKey, count);
    }
    int total = 0;
    for(final boolean t : torn) {
      if(t) {
        total++;
      }
    }
    return new Measurement(new StudioCharacterCalibration.Tearing(total, worstKey, longest, this.keyLin.size()), torn);
  }
}
