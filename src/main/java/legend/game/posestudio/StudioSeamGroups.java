package legend.game.posestudio;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * M5-F.2C: groups of vertices that share one position. Exporters (Tripo among them) duplicate a vertex wherever its UV or normal changes, so one point of the surface is several vertices that
 * only look welded while they receive the same skin. A repair or a measurement that treats such vertices one by one cannot see the seam, and any change to one member but not the others opens a
 * crack under pose. Nothing here changes any data.
 */
final class StudioSeamGroups {
  /** Weights closer than this (per joint) count as the same skin. */
  static final float SAME_WEIGHT = 1e-6f;

  /** Group of every vertex; groups are numbered by first appearance. */
  final int[] group;
  final int groupCount;
  /** CSR of the members of each group. */
  final int[] start;
  final int[] members;
  /** Groups with more than one member. */
  final int sharedGroups;

  private StudioSeamGroups(final int[] group, final int groupCount) {
    this.group = group;
    this.groupCount = groupCount;
    this.start = new int[groupCount + 1];
    for(final int g : group) {
      this.start[g + 1]++;
    }
    int shared = 0;
    for(int g = 0; g < groupCount; g++) {
      if(this.start[g + 1] > 1) {
        shared++;
      }
      this.start[g + 1] += this.start[g];
    }
    this.sharedGroups = shared;
    this.members = new int[group.length];
    final int[] fill = new int[groupCount];
    for(int v = 0; v < group.length; v++) {
      final int g = group[v];
      this.members[this.start[g] + fill[g]++] = v;
    }
  }

  /** Vertices are the same point when their float positions are equal (negative zero counted as zero). */
  static StudioSeamGroups of(final StudioCharacterGlb.Model m) {
    final int n = m.vertexCount;
    final int[] group = new int[n];
    final Map<Key, Integer> seen = new HashMap<>(n * 2);
    int count = 0;
    for(int v = 0; v < n; v++) {
      final Key k = new Key(m.positions[v * 3] + 0f, m.positions[v * 3 + 1] + 0f, m.positions[v * 3 + 2] + 0f);
      final Integer g = seen.get(k);
      if(g == null) {
        seen.put(k, count);
        group[v] = count++;
      } else {
        group[v] = g;
      }
    }
    return new StudioSeamGroups(group, count);
  }

  private record Key(float x, float y, float z) { }

  int size(final int g) {
    return this.start[g + 1] - this.start[g];
  }

  /** Whether two vertices carry the same skin: the same weight per joint, whatever slot a joint sits in. */
  static boolean sameSkin(final int[] joints, final float[] weights, final int a, final int b) {
    for(int k = 0; k < 4; k++) {
      final int j = joints[a * 4 + k];
      if(weights[a * 4 + k] > SAME_WEIGHT && Math.abs(weights[a * 4 + k] - weightOf(joints, weights, b, j)) > SAME_WEIGHT) {
        return false;
      }
    }
    for(int k = 0; k < 4; k++) {
      final int j = joints[b * 4 + k];
      if(weights[b * 4 + k] > SAME_WEIGHT && Math.abs(weights[b * 4 + k] - weightOf(joints, weights, a, j)) > SAME_WEIGHT) {
        return false;
      }
    }
    return true;
  }

  private static float weightOf(final int[] joints, final float[] weights, final int v, final int joint) {
    float w = 0;
    for(int k = 0; k < 4; k++) {
      if(joints[v * 4 + k] == joint) {
        w += weights[v * 4 + k];
      }
    }
    return w;
  }

  /** Whether every member of the group carries the same skin as its first member. */
  boolean agrees(final int[] joints, final float[] weights, final int g) {
    final int first = this.members[this.start[g]];
    for(int i = this.start[g] + 1; i < this.start[g + 1]; i++) {
      if(!sameSkin(joints, weights, first, this.members[i])) {
        return false;
      }
    }
    return true;
  }

  /** Number of shared groups whose members carry different skin. */
  int divergingGroups(final int[] joints, final float[] weights) {
    int n = 0;
    for(int g = 0; g < this.groupCount; g++) {
      if(this.size(g) > 1 && !this.agrees(joints, weights, g)) {
        n++;
      }
    }
    return n;
  }

  /** Per group: whether it may be edited (its members agree). */
  boolean[] consistent(final int[] joints, final float[] weights) {
    final boolean[] ok = new boolean[this.groupCount];
    Arrays.fill(ok, true);
    for(int g = 0; g < this.groupCount; g++) {
      if(this.size(g) > 1 && !this.agrees(joints, weights, g)) {
        ok[g] = false;
      }
    }
    return ok;
  }
}
