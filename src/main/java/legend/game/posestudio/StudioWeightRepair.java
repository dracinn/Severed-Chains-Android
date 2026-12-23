package legend.game.posestudio;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

/**
 * Phase 12B.1: the accepted preparation's skin-weight repair ({@code tools/fieldintake/repair_weights.py}), as a Java port that works on a derivative of the weights and leaves the model untouched.
 *
 * <p>Method (unchanged): find the edges that tear in any key of the original animations (see {@link StudioTearMeter}); take their vertices dilated by a number of mesh rings; Laplacian-smooth the
 * per-joint weight vectors over the mesh edges inside that region; keep the four largest joints per vertex and renormalise; try five fixed parameter sets and keep the one with the fewest tears per key
 * (then the shortest worst tear). Everything outside the region is byte-identical. The result is only used when it improves the tear count, every changed vertex is recorded with its old and new
 * skin, and the caller decides whether it is applied at all (the importer keeps the skin exactly as exported unless the user asks for the repair).
 *
 * <p>M5-F.2C: the repair is seam-aware. Exporters such as Tripo duplicate a vertex along every UV or normal seam, so one surface point is several vertices. The accepted script and the first Java
 * port smoothed each vertex on its own, which gives the two sides of a seam different skin and cracks the surface open under pose (M5-F.2A measured up to 14 percent of the body height). The
 * seam-aware method works on the points of the surface instead: coincident vertices are one node, the smoothing runs over the graph of nodes, and every member of an edited node receives the
 * identical new skin. A node whose members already disagree in the source is left untouched. A candidate is refused if it leaves more diverging or open seams than the source had.
 */
public final class StudioWeightRepair {
  public record Params(int rings, double alpha, int iterations) { }

  /** How coincident vertices are treated. {@link #PER_VERTEX} is the earlier method, kept only to reproduce and to test against. */
  public enum Method { PER_VERTEX, SEAM_AWARE, OPTIMIZER }

  /** The accepted script's five candidate parameter sets. */
  public static final Params[] CANDIDATES = {new Params(1, .5, 10), new Params(2, .5, 20), new Params(2, .7, 40), new Params(3, .6, 40), new Params(3, .8, 80)};

  public record Outcome(boolean applied, StudioCharacterCalibration.Tearing before, StudioCharacterCalibration.Tearing after, Params params, int[] joints, float[] weights,
                        List<StudioCharacterCalibration.WeightEdit> edits, Method method, StudioCharacterCalibration.SeamStats seamBefore, StudioCharacterCalibration.SeamStats seamAfter,
                        int skippedGroups) { }

  private StudioWeightRepair() { }

  /** Runs the seam-aware repair. */
  public static Outcome run(final StudioTearMeter meter, final int jointCount, final int[] joints, final float[] weights) {
    return run(meter, jointCount, joints, weights, Method.SEAM_AWARE);
  }

  /** Runs the repair on {@code joints}/{@code weights} (not modified) and returns the best candidate, applied only when it lowers the worst-key tear count. */
  public static Outcome run(final StudioTearMeter meter, final int jointCount, final int[] joints, final float[] weights, final Method method) {
    final StudioTearMeter.Measurement before = meter.measure(joints, weights);
    final StudioCharacterCalibration.SeamStats seamBefore = meter.measureSeams(joints, weights);
    final int n = meter.m.vertexCount;
    if(before.tearing().tornEdges() == 0) {
      return new Outcome(false, before.tearing(), before.tearing(), null, joints, weights, List.of(), method, seamBefore, seamBefore, 0);
    }
    final StudioSeamGroups sg = meter.seams();
    final boolean seamAware = method == Method.SEAM_AWARE;
    // nodes: points of the surface (seam-aware) or single vertices
    final int[] node = new int[n];
    final int nodes = seamAware ? sg.groupCount : n;
    for(int v = 0; v < n; v++) {
      node[v] = seamAware ? sg.group[v] : v;
    }
    final boolean[] editable = new boolean[nodes];
    Arrays.fill(editable, true);
    int skipped = 0;
    if(seamAware) {
      final boolean[] ok = sg.consistent(joints, weights);
      for(int g = 0; g < nodes; g++) {
        if(!ok[g]) {
          editable[g] = false;
          skipped++;
        }
      }
    }
    // adjacency (CSR) over nodes, every neighbour once
    final HashSet<Long> seen = new HashSet<>();
    final List<int[]> nodeEdges = new ArrayList<>();
    final int[] edgeNodeA = new int[meter.ea.length], edgeNodeB = new int[meter.ea.length];
    for(int i = 0; i < meter.ea.length; i++) {
      final int a = node[meter.ea[i]], b = node[meter.eb[i]];
      edgeNodeA[i] = a;
      edgeNodeB[i] = b;
      if(a != b && seen.add(((long)Math.min(a, b) << 32) | Math.max(a, b))) {
        nodeEdges.add(new int[] {a, b});
      }
    }
    final int[] deg = new int[nodes];
    for(final int[] e : nodeEdges) {
      deg[e[0]]++;
      deg[e[1]]++;
    }
    final int[] start = new int[nodes + 1];
    for(int v = 0; v < nodes; v++) {
      start[v + 1] = start[v] + deg[v];
    }
    final int[] fill = new int[nodes];
    final int[] nb = new int[start[nodes]];
    for(final int[] e : nodeEdges) {
      nb[start[e[0]] + fill[e[0]]++] = e[1];
      nb[start[e[1]] + fill[e[1]]++] = e[0];
    }
    final boolean[] region = new boolean[nodes];
    for(int i = 0; i < meter.ea.length; i++) {
      if(before.torn()[i]) {
        region[edgeNodeA[i]] = true;
        region[edgeNodeB[i]] = true;
      }
    }
    // dense weights per node (the mean of the members, which equals the shared skin wherever the members agree)
    final double[] w0 = new double[nodes * jointCount];
    final int[] memberCount = new int[nodes];
    for(int v = 0; v < n; v++) {
      memberCount[node[v]]++;
      for(int k = 0; k < 4; k++) {
        w0[node[v] * jointCount + joints[v * 4 + k]] += weights[v * 4 + k];
      }
    }
    for(int g = 0; g < nodes; g++) {
      for(int j = 0; j < jointCount; j++) {
        w0[g * jointCount + j] /= Math.max(1, memberCount[g]);
      }
    }
    Outcome best = null;
    for(final Params p : CANDIDATES) {
      // grow the region by rings
      boolean[] mask = region.clone();
      for(int r = 0; r < p.rings(); r++) {
        final boolean[] grow = mask.clone();
        for(int v = 0; v < nodes; v++) {
          if(mask[v]) {
            for(int e = start[v]; e < start[v + 1]; e++) {
              grow[nb[e]] = true;
            }
          }
        }
        mask = grow;
      }
      int count = 0;
      for(int v = 0; v < nodes; v++) {
        if(mask[v] && editable[v]) {
          count++;
        }
      }
      final int[] idx = new int[count];
      int c = 0;
      for(int v = 0; v < nodes; v++) {
        if(mask[v] && editable[v]) {
          idx[c++] = v;
        }
      }
      // smoothing: simultaneous update of the nodes in the region, neighbours outside keep their weights
      final double[] out = w0.clone();
      final double[] next = new double[count * jointCount];
      for(int it = 0; it < p.iterations(); it++) {
        for(int i = 0; i < count; i++) {
          final int v = idx[i];
          final int d = Math.max(1, deg[v]);
          for(int j = 0; j < jointCount; j++) {
            double acc = 0;
            for(int e = start[v]; e < start[v + 1]; e++) {
              acc += out[nb[e] * jointCount + j];
            }
            next[i * jointCount + j] = (1 - p.alpha()) * out[v * jointCount + j] + p.alpha() * (acc / d);
          }
        }
        for(int i = 0; i < count; i++) {
          System.arraycopy(next, i * jointCount, out, idx[i] * jointCount, jointCount);
        }
      }
      // top four joints per node, renormalised; every member of the node gets the identical skin
      final int[] nj = joints.clone();
      final float[] nw = weights.clone();
      final Integer[] order = new Integer[jointCount];
      final int[] topJ = new int[4];
      final float[] topW = new float[4];
      for(int i = 0; i < count; i++) {
        final int g = idx[i];
        for(int j = 0; j < jointCount; j++) {
          order[j] = j;
        }
        final int base = g * jointCount;
        Arrays.sort(order, (a, b) -> Double.compare(out[base + b], out[base + a]));
        double sum = 0;
        for(int k = 0; k < 4; k++) {
          sum += out[base + order[k]];
        }
        final double norm = Math.max(sum, 1e-12);
        for(int k = 0; k < 4; k++) {
          topJ[k] = order[k];
          topW[k] = (float)(out[base + order[k]] / norm);
        }
        if(seamAware) {
          for(int mi = sg.start[g]; mi < sg.start[g + 1]; mi++) {
            final int v = sg.members[mi];
            System.arraycopy(topJ, 0, nj, v * 4, 4);
            System.arraycopy(topW, 0, nw, v * 4, 4);
          }
        } else {
          System.arraycopy(topJ, 0, nj, g * 4, 4);
          System.arraycopy(topW, 0, nw, g * 4, 4);
        }
      }
      final StudioTearMeter.Measurement after = meter.measure(nj, nw);
      final StudioCharacterCalibration.SeamStats seamAfter = meter.measureSeams(nj, nw);
      // a seam-aware candidate must not leave more diverging or open seams than the source
      if(seamAware && (seamAfter.divergingGroups() > seamBefore.divergingGroups() || seamAfter.openGroups() > seamBefore.openGroups())) {
        continue;
      }
      final boolean better = best == null || after.tearing().worstKeyEdges() < best.after().worstKeyEdges()
        || (after.tearing().worstKeyEdges() == best.after().worstKeyEdges() && after.tearing().longest() < best.after().longest());
      if(better) {
        final List<StudioCharacterCalibration.WeightEdit> edits = new ArrayList<>();
        for(int v = 0; v < n; v++) {
          boolean diff = false;
          for(int k = 0; k < 4; k++) {
            if(nj[v * 4 + k] != joints[v * 4 + k] || nw[v * 4 + k] != weights[v * 4 + k]) {
              diff = true;
            }
          }
          if(diff) {
            edits.add(new StudioCharacterCalibration.WeightEdit(v, -1, Arrays.copyOfRange(joints, v * 4, v * 4 + 4), Arrays.copyOfRange(weights, v * 4, v * 4 + 4), Arrays.copyOfRange(nj, v * 4, v * 4 + 4),
              Arrays.copyOfRange(nw, v * 4, v * 4 + 4)));
          }
        }
        best = new Outcome(true, before.tearing(), after.tearing(), p, nj, nw, edits, method, seamBefore, seamAfter, skipped);
      }
    }
    if(best == null) {
      return new Outcome(false, before.tearing(), before.tearing(), null, joints, weights, List.of(), method, seamBefore, seamBefore, skipped);
    }
    if(best.after().worstKeyEdges() >= before.tearing().worstKeyEdges()) {
      return new Outcome(false, before.tearing(), best.after(), best.params(), joints, weights, List.of(), method, seamBefore, best.seamAfter(), skipped);
    }
    return best;
  }
}
