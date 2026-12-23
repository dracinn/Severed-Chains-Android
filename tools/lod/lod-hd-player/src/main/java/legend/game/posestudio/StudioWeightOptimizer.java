package legend.game.posestudio;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Weight Optimizer V2 (optional, reversible alternative to {@link StudioWeightRepair}). Works on a derivative of the weights; the model and the source skin are never modified.
 *
 * <p>Formulation. One weight vector per point of the surface ({@link StudioSeamGroups}: coincident vertices are one node, so seams close by construction) over a fixed support of at most four
 * joints. Linear blend skinning is linear in the weights for fixed bone transforms, so with fixed edge targets the objective (fidelity to the source skin, graph-Laplacian smoothness, and the posed
 * edge vectors of a set of original animation keys against their targets) is a convex quadratic over a product of simplices. The stretch band is handled by iterative reweighting: each round fixes
 * targets from the current iterate (edges inside the band {@code [lo, hi] x rest} carry no term, the others are pulled to the band edge) and solves one convex QP exactly enough to be certified.
 * Collapse, the choice of support and seam legitimacy are not convex and are handled by the fixed supports, a node-level region and the acceptance test, never by the solver.
 *
 * <p>Solver. Symmetric block Gauss-Seidel in which every node's block is solved exactly over its simplex by a primal active set (not by projecting the unconstrained minimiser, which is wrong for a
 * general quadratic). Deterministic (fixed order, no threads), cancellable between nodes, pure Java. The Frank-Wolfe gap is reported as an upper bound on the distance to the optimum of each QP.
 *
 * <p>Anatomical support cap. A node may only take joints within {@code hopCap} bones of its own source joints. Where an edge is still torn after the capped solve, the nodes at its ends (and one
 * ring of neighbours) are re-supported without the cap and the region is solved again; the better of the two is kept. The nodes that used the exception are counted and reported.
 *
 * <p>Acceptance (no numeric improvement is accepted blindly): the candidate must lower the worst-key tear count over all offered clips, leave no more diverging or open seams than the source, and
 * not increase the worst-key count of collapsed triangles. Otherwise the source weights are kept.
 */
public final class StudioWeightOptimizer {
  /** Tunables. {@link #DEFAULT} is what V0/V1 measured. */
  public record Params(double alpha, double beta, double gamma, double lo, double hi, int supportK, int poses, int rounds, int hopCap, int rings, int maxSweeps, double relTol, boolean capException) { }

  public static final Params DEFAULT = new Params(0.2, 0.1, 50, 0.5, 1.5, 4, 64, 8, 2, 2, 4000, 1e-4, true);

  /** What a run did, for provenance. */
  public record Report(String state, String reason, Params params, int regionNodes, int editedNodes, int exemptNodes, int capViolationNodes, int collapsedBefore, int collapsedAfter,
                       double fwGap, double objective, double sourceObjective, long nanos, boolean cancelled) { }

  public record Run(StudioWeightRepair.Outcome outcome, Report report) { }

  /** Optional progress sink: a phase name and the completed fraction of the whole run (0..1, monotone). Called on the calling thread. */
  public interface Progress {
    void update(String phase, double fraction);
  }

  private StudioWeightOptimizer() { }

  /** Runs the optimizer on {@code joints}/{@code weights} (not modified). {@code parents} is the joint parent array of the mapping. */
  public static Run run(final StudioTearMeter meter, final int jointCount, final int[] parents, final int[] joints, final float[] weights, final Params prm, final BooleanSupplier cancel) {
    return run(meter, jointCount, parents, joints, weights, prm, cancel, null);
  }

  /** As above, reporting progress. The source arrays are never modified. */
  public static Run run(final StudioTearMeter meter, final int jointCount, final int[] parents, final int[] joints, final float[] weights, final Params prm, final BooleanSupplier cancel, final Progress progress) {
    final long t0 = System.nanoTime();
    note(progress, "Measuring the original skin", 0.0);
    final StudioTearMeter.Measurement before = meter.measure(joints, weights);
    final StudioCharacterCalibration.SeamStats seamBefore = meter.measureSeams(joints, weights);
    if(before.tearing().tornEdges() == 0) {
      return keep(before, seamBefore, prm, "none", "No edge tears in the offered animations; nothing to optimize.", 0, 0, 0, 0, 0, 0, 0, t0, false, joints, weights);
    }
    note(progress, "Building the surface graph", 0.04);
    final Graph g = new Graph(meter, jointCount, parents, joints, weights);
    g.bindEdges(meter);
    final int[] region = g.region(before.torn(), prm.rings());
    if(region.length == 0) {
      return keep(before, seamBefore, prm, "none", "Every node around a torn edge has diverging source skin at its seam; nothing could be edited.", 0, 0, 0, 0, 0, 0, 0, t0, false, joints, weights);
    }
    final Poses ps = new Poses(meter, prm.poses());
    note(progress, "Counting collapsed triangles in the original skin", 0.07);
    final int collapsedBefore = collapsedWorst(meter, joints, weights);
    final Stop stop = () -> cancel != null && cancel.getAsBoolean();
    // stage 1: capped support
    Qp q1 = new Qp(g, ps, region, prm, null);
    double[] x1 = irls(q1, prm, stop, progress, "Solving with the anatomical cap", 0.10, 0.38);
    if(q1.cancelled) {
      return keep(before, seamBefore, prm, "cancelled", "Cancelled; the source weights were kept.", region.length, 0, 0, 0, collapsedBefore, collapsedBefore, 0, t0, true, joints, weights);
    }
    Cand c1 = g.candidate(q1, x1, joints, weights);
    Qp best = q1;
    double[] bestX = x1;
    Cand bestC = c1;
    int exempt = 0;
    note(progress, "Measuring the capped result", 0.49);
    final StudioTearMeter.Measurement m1 = meter.measure(c1.joints, c1.weights);
    if(prm.capException() && prm.hopCap() > 0 && m1.tearing().tornEdges() > 0) {
      final boolean[] ex = new boolean[g.nodes];
      final List<Integer> fr = new ArrayList<>();
      for(int i = 0; i < meter.ea.length; i++) {
        if(m1.torn()[i]) {
          for(final int v : new int[] {meter.ea[i], meter.eb[i]}) {
            final int nn = g.sg.group[v];
            if(!ex[nn]) {
              ex[nn] = true;
              fr.add(nn);
            }
          }
        }
      }
      for(final int nn : fr) {
        for(int e = g.adjStart[nn]; e < g.adjStart[nn + 1]; e++) {
          ex[g.adjNode[e]] = true;
        }
      }
      final Qp q2 = new Qp(g, ps, region, prm, ex);
      note(progress, "Solving again where the cap blocked a repair", 0.50);
      final double[] x2 = irls(q2, prm, stop, progress, "Solving again where the cap blocked a repair", 0.50, 0.38);
      if(q2.cancelled) {
        return keep(before, seamBefore, prm, "cancelled", "Cancelled; the source weights were kept.", region.length, 0, 0, 0, collapsedBefore, collapsedBefore, 0, t0, true, joints, weights);
      }
      final Cand c2 = g.candidate(q2, x2, joints, weights);
      final StudioTearMeter.Measurement m2 = meter.measure(c2.joints, c2.weights);
      if(m2.tearing().worstKeyEdges() < m1.tearing().worstKeyEdges() || (m2.tearing().worstKeyEdges() == m1.tearing().worstKeyEdges() && m2.tearing().longest() < m1.tearing().longest())) {
        best = q2;
        bestX = x2;
        bestC = c2;
        for(final boolean b : ex) {
          if(b) {
            exempt++;
          }
        }
      }
    }
    note(progress, "Checking the result: tears, seams and collapsed triangles", 0.90);
    final StudioTearMeter.Measurement after = meter.measure(bestC.joints, bestC.weights);
    final StudioCharacterCalibration.SeamStats seamAfter = meter.measureSeams(bestC.joints, bestC.weights);
    final int collapsedAfter = collapsedWorst(meter, bestC.joints, bestC.weights);
    final double[] grad = new double[best.dim];
    final double gap = best.fwGap(bestX, grad);
    final double fSrc = best.objective(best.source()), fOpt = best.objective(bestX);
    final int edited = best.n;
    final int viol = g.capViolations(bestC, prm.hopCap());
    String why = null;
    if(after.tearing().worstKeyEdges() >= before.tearing().worstKeyEdges()) {
      why = "The optimizer did not lower the worst-pose tear count (" + before.tearing().worstKeyEdges() + "), so the weights were kept as they are.";
    } else if(seamAfter.divergingGroups() > seamBefore.divergingGroups() || seamAfter.openGroups() > seamBefore.openGroups()) {
      why = "The candidate would leave more diverging or open seams than the source, so the weights were kept.";
    } else if(collapsedAfter > collapsedBefore) {
      why = "The candidate would increase collapsed triangles (" + collapsedBefore + " to " + collapsedAfter + "), so the weights were kept.";
    }
    final Report rep = new Report(why == null ? "applied" : "rejected", why == null ? "Applied." : why, prm, region.length, edited, exempt, viol, collapsedBefore, collapsedAfter, gap, fOpt, fSrc, System.nanoTime() - t0, false);
    if(why != null) {
      return new Run(new StudioWeightRepair.Outcome(false, before.tearing(), after.tearing(), null, joints, weights, List.of(), StudioWeightRepair.Method.OPTIMIZER, seamBefore, seamBefore, g.skipped), rep);
    }
    final List<StudioCharacterCalibration.WeightEdit> edits = new ArrayList<>();
    final int n = meter.m.vertexCount;
    for(int v = 0; v < n; v++) {
      boolean diff = false;
      for(int k = 0; k < 4; k++) {
        if(bestC.joints[v * 4 + k] != joints[v * 4 + k] || bestC.weights[v * 4 + k] != weights[v * 4 + k]) {
          diff = true;
        }
      }
      if(diff) {
        edits.add(new StudioCharacterCalibration.WeightEdit(v, -1, Arrays.copyOfRange(joints, v * 4, v * 4 + 4), Arrays.copyOfRange(weights, v * 4, v * 4 + 4), Arrays.copyOfRange(bestC.joints, v * 4, v * 4 + 4),
          Arrays.copyOfRange(bestC.weights, v * 4, v * 4 + 4)));
      }
    }
    return new Run(new StudioWeightRepair.Outcome(true, before.tearing(), after.tearing(), null, bestC.joints, bestC.weights, edits, StudioWeightRepair.Method.OPTIMIZER, seamBefore, seamAfter, g.skipped), rep);
  }

  private static Run keep(final StudioTearMeter.Measurement before, final StudioCharacterCalibration.SeamStats seam, final Params prm, final String state, final String reason, final int region,
                          final int edited, final int exempt, final int viol, final int cb, final int ca, final double gap, final long t0, final boolean cancelled, final int[] joints, final float[] weights) {
    return new Run(new StudioWeightRepair.Outcome(false, before.tearing(), before.tearing(), null, joints, weights, List.of(), StudioWeightRepair.Method.OPTIMIZER, seam, seam, 0),
      new Report(state, reason, prm, region, edited, exempt, viol, cb, ca, gap, 0, 0, System.nanoTime() - t0, cancelled));
  }

  private static void note(final Progress p, final String phase, final double fraction) {
    if(p != null) {
      p.update(phase, Math.max(0, Math.min(1, fraction)));
    }
  }

  private static double[] irls(final Qp q, final Params prm, final Stop stop, final Progress progress, final String phase, final double base, final double span) {
    double[] x = q.source();
    for(int r = 0; r < prm.rounds(); r++) {
      note(progress, phase + " (round " + (r + 1) + " of " + prm.rounds() + ")", base + span * r / prm.rounds());
      q.assemble(x);
      final double[] y = q.s0(x, prm.relTol(), prm.maxSweeps(), stop);
      if(q.cancelled) {
        return x;
      }
      x = y;
    }
    return x;
  }

  /** Worst-key count of collapsed triangles (posed area under 2 percent of the rest area) under the candidate skin. */
  static int collapsedWorst(final StudioTearMeter meter, final int[] cj, final float[] cw) {
    final var m = meter.m;
    final float[] px = new float[m.vertexCount * 3];
    final double[] restArea = new double[m.triangleCount];
    // rest area in native units: use the posed area under the source skin in the rest-like first key scaled by the ratio of native to model edge length
    double ratio = 0;
    int cnt = 0;
    for(int i = 0; i < meter.ea.length && cnt < 2000; i++) {
      final int a = meter.ea[i], b = meter.eb[i];
      final double dx = (double)m.positions[a * 3] - m.positions[b * 3], dy = (double)m.positions[a * 3 + 1] - m.positions[b * 3 + 1], dz = (double)m.positions[a * 3 + 2] - m.positions[b * 3 + 2];
      final double l = Math.sqrt(dx * dx + dy * dy + dz * dz);
      if(l > 1e-9) {
        ratio += meter.rest[i] / l;
        cnt++;
      }
    }
    ratio = cnt == 0 ? 1 : ratio / cnt;
    for(int t = 0; t < m.triangleCount; t++) {
      restArea[t] = area(m.positions, m.indices[t * 3], m.indices[t * 3 + 1], m.indices[t * 3 + 2]) * ratio * ratio;
    }
    int worst = 0;
    for(int key = 0; key < meter.keys(); key++) {
      meter.pose(key, cj, cw, px);
      int col = 0;
      for(int t = 0; t < m.triangleCount; t++) {
        if(restArea[t] >= 1e-6 && area(px, m.indices[t * 3], m.indices[t * 3 + 1], m.indices[t * 3 + 2]) < 0.02 * restArea[t]) {
          col++;
        }
      }
      worst = Math.max(worst, col);
    }
    return worst;
  }

  private static double area(final float[] p, final int a, final int b, final int c) {
    final double ux = (double)p[b * 3] - p[a * 3], uy = (double)p[b * 3 + 1] - p[a * 3 + 1], uz = (double)p[b * 3 + 2] - p[a * 3 + 2];
    final double vx = (double)p[c * 3] - p[a * 3], vy = (double)p[c * 3 + 1] - p[a * 3 + 1], vz = (double)p[c * 3 + 2] - p[a * 3 + 2];
    final double nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
    return 0.5 * Math.sqrt(nx * nx + ny * ny + nz * nz);
  }

  // ---------------------------------------------------------------- graph of surface nodes
  private record Cand(int[] joints, float[] weights) { }

  private interface Stop {
    boolean stop();
  }

  private static final class Graph {
    final StudioSeamGroups sg;
    final StudioCharacterGlb.Model m;
    final int nodes;
    final double[][] x;
    final int[][] nj;
    final double[][] nw;
    final boolean[] consistent;
    final int[] adjStart, adjNode;
    final double[] adjRest;
    final double medianRest;
    final int[][] hop;
    int skipped;

    Graph(final StudioTearMeter meter, final int jc, final int[] parents, final int[] joints, final float[] weights) {
      this.m = meter.m;
      this.sg = meter.seams();
      this.nodes = this.sg.groupCount;
      this.x = new double[this.nodes][3];
      this.nj = new int[this.nodes][];
      this.nw = new double[this.nodes][];
      this.consistent = this.sg.consistent(joints, weights);
      for(final boolean b : this.consistent) {
        if(!b) {
          this.skipped++;
        }
      }
      for(int n = 0; n < this.nodes; n++) {
        final int v = this.sg.members[this.sg.start[n]];
        for(int c = 0; c < 3; c++) {
          this.x[n][c] = this.m.positions[v * 3 + c];
        }
        int cnt = 0;
        for(int k = 0; k < 4; k++) {
          if(weights[v * 4 + k] > 0) {
            cnt++;
          }
        }
        final int size = Math.max(1, cnt);
        this.nj[n] = new int[size];
        this.nw[n] = new double[size];
        int q = 0;
        for(int k = 0; k < 4 && q < size; k++) {
          if(weights[v * 4 + k] > 0 || (cnt == 0 && k == 0)) {
            this.nj[n][q] = joints[v * 4 + k];
            this.nw[n][q] = weights[v * 4 + k] > 0 ? weights[v * 4 + k] : 1;
            q++;
          }
        }
      }
      final HashMap<Long, Double> em = new HashMap<>();
      for(int i = 0; i < meter.ea.length; i++) {
        final int a = this.sg.group[meter.ea[i]], b = this.sg.group[meter.eb[i]];
        if(a == b || meter.rest[i] <= 1e-5) {
          continue;
        }
        em.merge(((long)Math.min(a, b) << 32) | Math.max(a, b), meter.rest[i], Math::min);
      }
      final long[] keys = new long[em.size()];
      int ki = 0;
      for(final long k : em.keySet()) {
        keys[ki++] = k;
      }
      Arrays.sort(keys);
      final int[] deg = new int[this.nodes];
      for(final long key : keys) {
        deg[(int)(key >> 32)]++;
        deg[(int)(key & 0xffffffffL)]++;
      }
      this.adjStart = new int[this.nodes + 1];
      for(int n = 0; n < this.nodes; n++) {
        this.adjStart[n + 1] = this.adjStart[n] + deg[n];
      }
      this.adjNode = new int[this.adjStart[this.nodes]];
      this.adjRest = new double[this.adjNode.length];
      final int[] fill = new int[this.nodes];
      final double[] all = new double[keys.length];
      for(int i = 0; i < keys.length; i++) {
        final int a = (int)(keys[i] >> 32), b = (int)(keys[i] & 0xffffffffL);
        final double r = em.get(keys[i]);
        this.adjNode[this.adjStart[a] + fill[a]] = b;
        this.adjRest[this.adjStart[a] + fill[a]++] = r;
        this.adjNode[this.adjStart[b] + fill[b]] = a;
        this.adjRest[this.adjStart[b] + fill[b]++] = r;
        all[i] = r;
      }
      Arrays.sort(all);
      this.medianRest = all.length == 0 ? 1 : all[all.length / 2];
      this.hop = new int[jc][jc];
      for(int s = 0; s < jc; s++) {
        Arrays.fill(this.hop[s], 1 << 20);
        final int[] queue = new int[jc];
        int qh = 0, qt = 0;
        queue[qt++] = s;
        this.hop[s][s] = 0;
        while(qh < qt) {
          final int u = queue[qh++];
          for(int w = 0; w < jc; w++) {
            if((parents[w] == u || parents[u] == w) && this.hop[s][w] > this.hop[s][u] + 1) {
              this.hop[s][w] = this.hop[s][u] + 1;
              queue[qt++] = w;
            }
          }
        }
      }
    }

    /** Nodes around torn edges, grown by rings, restricted to nodes whose members agree in the source. */
    int[] region(final boolean[] torn, final int rings) {
      // torn is per edge of the meter; recover the nodes through the vertex pairs
      final boolean[] in = new boolean[this.nodes];
      List<Integer> cur = new ArrayList<>();
      for(int i = 0; i < torn.length; i++) {
        if(torn[i]) {
          for(final int v : this.edgeVertices(i)) {
            final int n = this.sg.group[v];
            if(!in[n]) {
              in[n] = true;
              cur.add(n);
            }
          }
        }
      }
      for(int r = 0; r < rings; r++) {
        final List<Integer> next = new ArrayList<>();
        for(final int n : cur) {
          for(int e = this.adjStart[n]; e < this.adjStart[n + 1]; e++) {
            final int mm = this.adjNode[e];
            if(!in[mm]) {
              in[mm] = true;
              next.add(mm);
            }
          }
        }
        cur = next;
      }
      int cnt = 0;
      for(int n = 0; n < this.nodes; n++) {
        if(in[n] && this.consistent[n]) {
          cnt++;
        }
      }
      final int[] out = new int[cnt];
      int q = 0;
      for(int n = 0; n < this.nodes; n++) {
        if(in[n] && this.consistent[n]) {
          out[q++] = n;
        }
      }
      return out;
    }

    private int[] edgeEnds;

    void bindEdges(final StudioTearMeter meter) {
      this.edgeEnds = new int[meter.ea.length * 2];
      for(int i = 0; i < meter.ea.length; i++) {
        this.edgeEnds[i * 2] = meter.ea[i];
        this.edgeEnds[i * 2 + 1] = meter.eb[i];
      }
    }

    private int[] edgeVertices(final int i) {
      return new int[] {this.edgeEnds[i * 2], this.edgeEnds[i * 2 + 1]};
    }

    Cand candidate(final Qp qp, final double[] xs, final int[] joints, final float[] weights) {
      final int[] j = joints.clone();
      final float[] w = weights.clone();
      for(int i = 0; i < qp.n; i++) {
        final int s = qp.sz[i];
        final Integer[] ord = new Integer[s];
        for(int a = 0; a < s; a++) {
          ord[a] = a;
        }
        final int o = qp.off[i];
        Arrays.sort(ord, (a, b) -> {
          final int c = Double.compare(xs[o + b], xs[o + a]);
          return c != 0 ? c : Integer.compare(a, b);
        });
        final int take = Math.min(4, s);
        double sum = 0;
        for(int a = 0; a < take; a++) {
          sum += Math.max(0, xs[o + ord[a]]);
        }
        final int[] tj = new int[4];
        final float[] tw = new float[4];
        for(int a = 0; a < 4; a++) {
          if(a < take && sum > 1e-12) {
            tj[a] = qp.sup[i][ord[a]];
            tw[a] = (float)(Math.max(0, xs[o + ord[a]]) / sum);
          } else {
            tj[a] = a == 0 ? qp.sup[i][ord[0]] : 0;
            tw[a] = a == 0 && sum <= 1e-12 ? 1f : 0f;
          }
        }
        final int gn = qp.node[i];
        for(int mi = this.sg.start[gn]; mi < this.sg.start[gn + 1]; mi++) {
          final int v = this.sg.members[mi];
          System.arraycopy(tj, 0, j, v * 4, 4);
          System.arraycopy(tw, 0, w, v * 4, 4);
        }
      }
      return new Cand(j, w);
    }

    /** Number of edited nodes with weight on a joint farther than {@code cap} bones from every one of the node's source joints. */
    int capViolations(final Cand c, final int cap) {
      int viol = 0;
      for(int n = 0; n < this.nodes; n++) {
        final int v = this.sg.members[this.sg.start[n]];
        for(int k = 0; k < 4; k++) {
          if(c.weights[v * 4 + k] > 1e-4) {
            int best = 1 << 20;
            for(int q = 0; q < this.nj[n].length; q++) {
              best = Math.min(best, this.hop[c.joints[v * 4 + k]][this.nj[n][q]]);
            }
            if(best > cap) {
              viol++;
              break;
            }
          }
        }
      }
      return viol;
    }
  }

  // ---------------------------------------------------------------- pose set (shares the meter's joint transforms)
  private static final class Poses {
    final List<double[][]> lin, pos;
    final int[] keys;
    final double[][] pivots;

    Poses(final StudioTearMeter meter, final int want) {
      this.pivots = meter.m.pivots;
      this.lin = meter.keyLinears();
      this.pos = meter.keyOffsets();
      final int total = meter.keys();
      this.keys = new int[Math.min(total, want)];
      for(int i = 0; i < this.keys.length; i++) {
        this.keys[i] = total <= want ? i : (int)((long)i * total / this.keys.length);
      }
    }

    int count() {
      return this.keys.length;
    }

    void t(final int p, final int j, final double[] x, final double[] out) {
      final double[] l = this.lin.get(this.keys[p])[j], q = this.pos.get(this.keys[p])[j];
      final double[] pv = this.pivots[j];
      final double dx = x[0] - pv[0], dy = x[1] - pv[1], dz = x[2] - pv[2];
      out[0] = l[0] * dx + l[1] * dy + l[2] * dz + q[0];
      out[1] = l[3] * dx + l[4] * dy + l[5] * dz + q[1];
      out[2] = l[6] * dx + l[7] * dy + l[8] * dz + q[2];
    }
  }

  // ---------------------------------------------------------------- the regional QP
  private static final class Qp {
    final Graph g;
    final Poses ps;
    final Params prm;
    final boolean[] exempt;
    final int n;
    final int[] node, regIdx, off, sz;
    final int[][] sup;
    final double[][] w0, diag;
    final int[][] nbr;
    final double[][][] blk;
    final double[] c;
    double cst;
    final int dim;
    boolean cancelled;
    final Stop stop;

    Qp(final Graph g, final Poses ps, final int[] region, final Params prm, final boolean[] exempt) {
      this.g = g;
      this.ps = ps;
      this.prm = prm;
      this.exempt = exempt;
      this.stop = null;
      this.n = region.length;
      this.node = region;
      this.regIdx = new int[g.nodes];
      Arrays.fill(this.regIdx, -1);
      for(int i = 0; i < this.n; i++) {
        this.regIdx[region[i]] = i;
      }
      this.sup = new int[this.n][];
      this.w0 = new double[this.n][];
      this.off = new int[this.n + 1];
      this.sz = new int[this.n];
      for(int i = 0; i < this.n; i++) {
        this.buildSupport(i);
        this.sz[i] = this.sup[i].length;
        this.off[i + 1] = this.off[i] + this.sz[i];
      }
      this.dim = this.off[this.n];
      this.diag = new double[this.n][];
      this.nbr = new int[this.n][];
      this.blk = new double[this.n][][];
      this.c = new double[this.dim];
      for(int i = 0; i < this.n; i++) {
        this.diag[i] = new double[this.sz[i] * this.sz[i]];
        final int gn = this.node[i];
        int cnt = 0;
        for(int e = g.adjStart[gn]; e < g.adjStart[gn + 1]; e++) {
          if(this.regIdx[g.adjNode[e]] >= 0) {
            cnt++;
          }
        }
        this.nbr[i] = new int[cnt];
        this.blk[i] = new double[cnt][];
        int q = 0;
        for(int e = g.adjStart[gn]; e < g.adjStart[gn + 1]; e++) {
          final int r = this.regIdx[g.adjNode[e]];
          if(r >= 0) {
            this.nbr[i][q] = r;
            this.blk[i][q++] = new double[this.sz[i] * this.sz[r]];
          }
        }
      }
    }

    private void buildSupport(final int i) {
      final int gn = this.node[i];
      final int kMax = this.prm.supportK();
      final java.util.TreeMap<Integer, double[]> score = new java.util.TreeMap<>();
      for(int k = 0; k < this.g.nj[gn].length; k++) {
        score.computeIfAbsent(this.g.nj[gn][k], z -> new double[2])[0] = 1 + this.g.nw[gn][k];
      }
      final int deg = Math.max(1, this.g.adjStart[gn + 1] - this.g.adjStart[gn]);
      final boolean capped = this.prm.hopCap() > 0 && !(this.exempt != null && this.exempt[gn]);
      for(int e = this.g.adjStart[gn]; e < this.g.adjStart[gn + 1]; e++) {
        final int m = this.g.adjNode[e];
        for(int k = 0; k < this.g.nj[m].length; k++) {
          final int jn = this.g.nj[m][k];
          if(capped && !score.containsKey(jn)) {
            int best = 1 << 20;
            for(int q = 0; q < this.g.nj[gn].length; q++) {
              best = Math.min(best, this.g.hop[jn][this.g.nj[gn][q]]);
            }
            if(best > this.prm.hopCap()) {
              continue;
            }
          }
          score.computeIfAbsent(jn, z -> new double[2])[1] += this.g.nw[m][k] / deg;
        }
      }
      final List<Integer> js = new ArrayList<>(score.keySet());
      js.sort((a, b) -> {
        final int c = Double.compare(score.get(b)[0] + score.get(b)[1], score.get(a)[0] + score.get(a)[1]);
        return c != 0 ? c : Integer.compare(a, b);
      });
      final int take = Math.min(kMax, js.size());
      final int[] s = new int[take];
      for(int k = 0; k < take; k++) {
        s[k] = js.get(k);
      }
      Arrays.sort(s);
      this.sup[i] = s;
      final double[] w = new double[take];
      for(int k = 0; k < take; k++) {
        w[k] = this.srcW(gn, s[k]);
      }
      this.w0[i] = w;
    }

    private double srcW(final int m, final int j) {
      for(int k = 0; k < this.g.nj[m].length; k++) {
        if(this.g.nj[m][k] == j) {
          return this.g.nw[m][k];
        }
      }
      return 0;
    }

    private void srcPos(final int m, final int p, final double[] out) {
      final double[] t = new double[3];
      out[0] = out[1] = out[2] = 0;
      for(int k = 0; k < this.g.nj[m].length; k++) {
        this.ps.t(p, this.g.nj[m][k], this.g.x[m], t);
        for(int c = 0; c < 3; c++) {
          out[c] += this.g.nw[m][k] * t[c];
        }
      }
    }

    private int slot(final int i, final int r) {
      for(int q = 0; q < this.nbr[i].length; q++) {
        if(this.nbr[i][q] == r) {
          return q;
        }
      }
      throw new IllegalStateException();
    }

    /** Builds H, c and the constant. {@code cur == null}: targets are the source-posed edges. Otherwise band-hinge targets from the current iterate; edges inside the band get no term. */
    void assemble(final double[] cur) {
      for(int i = 0; i < this.n; i++) {
        Arrays.fill(this.diag[i], 0);
        for(final double[] b : this.blk[i]) {
          Arrays.fill(b, 0);
        }
      }
      Arrays.fill(this.c, 0);
      this.cst = 0;
      final double alpha = this.prm.alpha(), beta = this.prm.beta(), gamma = this.prm.gamma();
      final int P = this.ps.count();
      for(int i = 0; i < this.n; i++) {
        for(int k = 0; k < this.sz[i]; k++) {
          this.diag[i][k * this.sz[i] + k] += 2 * alpha;
          this.c[this.off[i] + k] += -2 * alpha * this.w0[i][k];
          this.cst += alpha * this.w0[i][k] * this.w0[i][k];
        }
      }
      final double[][] A = new double[this.n][], Psrc = new double[this.n][];
      final double[][] Pv = cur == null ? null : new double[this.n][];
      final double[] tmp = new double[3];
      for(int i = 0; i < this.n; i++) {
        A[i] = new double[P * this.sz[i] * 3];
        for(int p = 0; p < P; p++) {
          for(int k = 0; k < this.sz[i]; k++) {
            this.ps.t(p, this.sup[i][k], this.g.x[this.node[i]], tmp);
            System.arraycopy(tmp, 0, A[i], (p * this.sz[i] + k) * 3, 3);
          }
        }
        Psrc[i] = new double[P * 3];
        final double[] o = new double[3];
        for(int p = 0; p < P; p++) {
          this.srcPos(this.node[i], p, o);
          System.arraycopy(o, 0, Psrc[i], p * 3, 3);
        }
        if(cur != null) {
          Pv[i] = new double[P * 3];
          for(int p = 0; p < P; p++) {
            for(int k = 0; k < this.sz[i]; k++) {
              for(int cc = 0; cc < 3; cc++) {
                Pv[i][p * 3 + cc] += cur[this.off[i] + k] * A[i][(p * this.sz[i] + k) * 3 + cc];
              }
            }
          }
        }
      }
      final double[] pm = new double[3], ps2 = new double[3], tau = new double[3], es = new double[3];
      final double omega = 1.0 / (this.g.medianRest * this.g.medianRest);
      for(int i = 0; i < this.n; i++) {
        final int gn = this.node[i];
        for(int e = this.g.adjStart[gn]; e < this.g.adjStart[gn + 1]; e++) {
          final int m = this.g.adjNode[e];
          final int r = this.regIdx[m];
          final double rest = this.g.adjRest[e];
          final double om = omega / P;
          if(r < 0) {
            for(int k = 0; k < this.sz[i]; k++) {
              final double wm = this.srcW(m, this.sup[i][k]);
              this.diag[i][k * this.sz[i] + k] += 2 * beta;
              this.c[this.off[i] + k] += -2 * beta * wm;
              this.cst += beta * wm * wm;
            }
            for(int q = 0; q < this.g.nj[m].length; q++) {
              boolean in = false;
              for(int k = 0; k < this.sz[i]; k++) {
                if(this.sup[i][k] == this.g.nj[m][q]) {
                  in = true;
                }
              }
              if(!in) {
                this.cst += beta * this.g.nw[m][q] * this.g.nw[m][q];
              }
            }
          } else if(r > i) {
            for(int k = 0; k < this.sz[i]; k++) {
              this.diag[i][k * this.sz[i] + k] += 2 * beta;
            }
            for(int k = 0; k < this.sz[r]; k++) {
              this.diag[r][k * this.sz[r] + k] += 2 * beta;
            }
            final int ei = this.slot(i, r), er = this.slot(r, i);
            for(int a = 0; a < this.sz[i]; a++) {
              for(int b = 0; b < this.sz[r]; b++) {
                if(this.sup[i][a] == this.sup[r][b]) {
                  this.blk[i][ei][a * this.sz[r] + b] += -2 * beta;
                  this.blk[r][er][b * this.sz[i] + a] += -2 * beta;
                }
              }
            }
          }
          if(gamma <= 0 || (r >= 0 && r < i)) {
            continue;
          }
          for(int p = 0; p < P; p++) {
            if(r >= 0) {
              System.arraycopy(cur == null ? Psrc[r] : Pv[r], p * 3, ps2, 0, 3);
            } else {
              this.srcPos(m, p, ps2);
            }
            for(int c = 0; c < 3; c++) {
              es[c] = (cur == null ? Psrc : Pv)[i][p * 3 + c] - ps2[c];
            }
            final double len = Math.sqrt(es[0] * es[0] + es[1] * es[1] + es[2] * es[2]);
            if(cur != null && len <= this.prm.hi() * rest && len >= this.prm.lo() * rest) {
              continue;
            }
            final double target = Math.max(this.prm.lo() * rest, Math.min(this.prm.hi() * rest, len));
            if(len >= 0.2 * rest) {
              for(int c = 0; c < 3; c++) {
                tau[c] = es[c] / len * target;
              }
            } else {
              final double[] d = {this.g.x[gn][0] - this.g.x[m][0], this.g.x[gn][1] - this.g.x[m][1], this.g.x[gn][2] - this.g.x[m][2]};
              int dom = 0;
              for(int k = 1; k < this.g.nj[gn].length; k++) {
                if(this.g.nw[gn][k] > this.g.nw[gn][dom]) {
                  dom = k;
                }
              }
              final double[] l = this.ps.lin.get(this.ps.keys[p])[this.g.nj[gn][dom]];
              for(int c = 0; c < 3; c++) {
                tau[c] = l[c * 3] * d[0] + l[c * 3 + 1] * d[1] + l[c * 3 + 2] * d[2];
              }
              final double tl = Math.sqrt(tau[0] * tau[0] + tau[1] * tau[1] + tau[2] * tau[2]);
              for(int c = 0; c < 3; c++) {
                tau[c] = tau[c] / Math.max(tl, 1e-12) * target;
              }
            }
            final double s2 = 2 * gamma * om;
            final int sI = this.sz[i];
            final double[] Ai = A[i];
            if(r >= 0) {
              final int sR = this.sz[r];
              final double[] Ar = A[r];
              final int ei = this.slot(i, r), er = this.slot(r, i);
              for(int a = 0; a < sI; a++) {
                final int ia = (p * sI + a) * 3;
                for(int a2 = 0; a2 < sI; a2++) {
                  final int ib = (p * sI + a2) * 3;
                  this.diag[i][a * sI + a2] += s2 * (Ai[ia] * Ai[ib] + Ai[ia + 1] * Ai[ib + 1] + Ai[ia + 2] * Ai[ib + 2]);
                }
                this.c[this.off[i] + a] += -s2 * (Ai[ia] * tau[0] + Ai[ia + 1] * tau[1] + Ai[ia + 2] * tau[2]);
                for(int b = 0; b < sR; b++) {
                  final int jb = (p * sR + b) * 3;
                  final double d = -s2 * (Ai[ia] * Ar[jb] + Ai[ia + 1] * Ar[jb + 1] + Ai[ia + 2] * Ar[jb + 2]);
                  this.blk[i][ei][a * sR + b] += d;
                  this.blk[r][er][b * sI + a] += d;
                }
              }
              for(int b = 0; b < sR; b++) {
                final int jb = (p * sR + b) * 3;
                for(int b2 = 0; b2 < sR; b2++) {
                  final int jc = (p * sR + b2) * 3;
                  this.diag[r][b * sR + b2] += s2 * (Ar[jb] * Ar[jc] + Ar[jb + 1] * Ar[jc + 1] + Ar[jb + 2] * Ar[jc + 2]);
                }
                this.c[this.off[r] + b] += s2 * (Ar[jb] * tau[0] + Ar[jb + 1] * tau[1] + Ar[jb + 2] * tau[2]);
              }
              this.cst += gamma * om * (tau[0] * tau[0] + tau[1] * tau[1] + tau[2] * tau[2]);
            } else {
              for(int c = 0; c < 3; c++) {
                pm[c] = ps2[c] + tau[c];
              }
              for(int a = 0; a < sI; a++) {
                final int ia = (p * sI + a) * 3;
                for(int a2 = 0; a2 < sI; a2++) {
                  final int ib = (p * sI + a2) * 3;
                  this.diag[i][a * sI + a2] += s2 * (Ai[ia] * Ai[ib] + Ai[ia + 1] * Ai[ib + 1] + Ai[ia + 2] * Ai[ib + 2]);
                }
                this.c[this.off[i] + a] += -s2 * (Ai[ia] * pm[0] + Ai[ia + 1] * pm[1] + Ai[ia + 2] * pm[2]);
              }
              this.cst += gamma * om * (pm[0] * pm[0] + pm[1] * pm[1] + pm[2] * pm[2]);
            }
          }
        }
      }
    }

    void mul(final double[] x, final double[] y) {
      for(int i = 0; i < this.n; i++) {
        final int s = this.sz[i], o = this.off[i];
        for(int a = 0; a < s; a++) {
          double acc = 0;
          for(int b = 0; b < s; b++) {
            acc += this.diag[i][a * s + b] * x[o + b];
          }
          y[o + a] = acc;
        }
        for(int q = 0; q < this.nbr[i].length; q++) {
          final int r = this.nbr[i][q], sr = this.sz[r], orr = this.off[r];
          final double[] B = this.blk[i][q];
          for(int a = 0; a < s; a++) {
            double acc = 0;
            for(int b = 0; b < sr; b++) {
              acc += B[a * sr + b] * x[orr + b];
            }
            y[o + a] += acc;
          }
        }
      }
    }

    double objective(final double[] x) {
      final double[] hx = new double[this.dim];
      this.mul(x, hx);
      double v = this.cst;
      for(int k = 0; k < this.dim; k++) {
        v += 0.5 * x[k] * hx[k] + this.c[k] * x[k];
      }
      return v;
    }

    /** Frank-Wolfe gap: an upper bound on f(x) - min f for this convex QP. The gradient is returned in grad. */
    double fwGap(final double[] x, final double[] grad) {
      this.mul(x, grad);
      double gap = 0;
      for(int i = 0; i < this.n; i++) {
        double dot = 0, min = Double.POSITIVE_INFINITY;
        for(int a = 0; a < this.sz[i]; a++) {
          final int k = this.off[i] + a;
          grad[k] += this.c[k];
          dot += grad[k] * x[k];
          min = Math.min(min, grad[k]);
        }
        gap += dot - min;
      }
      return gap;
    }

    double[] source() {
      final double[] x = new double[this.dim];
      for(int i = 0; i < this.n; i++) {
        double s = 0;
        for(int a = 0; a < this.sz[i]; a++) {
          x[this.off[i] + a] = this.w0[i][a];
          s += this.w0[i][a];
        }
        if(s < 1e-9) {
          x[this.off[i]] = 1;
        } else {
          for(int a = 0; a < this.sz[i]; a++) {
            x[this.off[i] + a] /= s;
          }
        }
      }
      return x;
    }

    /** Symmetric block Gauss-Seidel; every block is solved exactly over its simplex. Stops at the certified tolerance, the sweep limit, or when cancelled (returning the best feasible iterate). */
    double[] s0(final double[] x0, final double relTol, final int maxSweeps, final Stop stopper) {
      final double[] x = x0.clone();
      final double f0 = this.objective(x);
      final double[] grad = new double[this.dim];
      for(int sweep = 0; sweep < maxSweeps; sweep++) {
        if(stopper != null && stopper.stop() || Thread.currentThread().isInterrupted()) {
          this.cancelled = true;
          return x;
        }
        final boolean fwd = (sweep & 1) == 0;
        for(int ii = 0; ii < this.n; ii++) {
          final int i = fwd ? ii : this.n - 1 - ii;
          final int s = this.sz[i], o = this.off[i];
          final double[] q = new double[s];
          System.arraycopy(this.c, o, q, 0, s);
          for(int e = 0; e < this.nbr[i].length; e++) {
            final int r = this.nbr[i][e], sr = this.sz[r], orr = this.off[r];
            final double[] B = this.blk[i][e];
            for(int a = 0; a < s; a++) {
              double acc = 0;
              for(int b = 0; b < sr; b++) {
                acc += B[a * sr + b] * x[orr + b];
              }
              q[a] += acc;
            }
          }
          final double[] w = new double[s];
          System.arraycopy(x, o, w, 0, s);
          simplexQp(this.diag[i], q, s, w);
          System.arraycopy(w, 0, x, o, s);
        }
        if(sweep % 5 == 4 || sweep == 0) {
          final double gap = this.fwGap(x, grad);
          final double f = this.objective(x);
          if(gap <= relTol * Math.max(f0 - f, 1e-12)) {
            break;
          }
        }
      }
      return x;
    }
  }

  /** min 1/2 w'Hw + q'w over the simplex, exact (primal active set; KKT systems of the free set). {@code w} is a feasible warm start and is overwritten. H is row-major s*s. */
  static void simplexQp(final double[] H, final double[] q, final int s, final double[] w) {
    final boolean[] free = new boolean[s];
    for(int a = 0; a < s; a++) {
      free[a] = w[a] > 1e-14;
    }
    final double[] gr = new double[s];
    for(int it = 0; it < 60 * s; it++) {
      int fc = 0;
      final int[] idx = new int[s];
      for(int a = 0; a < s; a++) {
        if(free[a]) {
          idx[fc++] = a;
        }
      }
      if(fc == 0) {
        free[0] = true;
        continue;
      }
      final int d = fc + 1;
      final double[][] M = new double[d][d + 1];
      for(int a = 0; a < fc; a++) {
        for(int b = 0; b < fc; b++) {
          M[a][b] = H[idx[a] * s + idx[b]];
        }
        M[a][a] += 1e-12;
        M[a][fc] = 1;
        M[a][d] = -q[idx[a]];
        M[fc][a] = 1;
      }
      M[fc][d] = 1;
      final double[] y = gauss(M, d);
      boolean neg = false;
      for(int a = 0; a < fc; a++) {
        if(y[a] < -1e-13) {
          neg = true;
        }
      }
      if(neg) {
        double t = 1;
        for(int a = 0; a < fc; a++) {
          if(y[a] < -1e-13) {
            final double xa = w[idx[a]];
            t = Math.min(t, xa / Math.max(xa - y[a], 1e-300));
          }
        }
        for(int a = 0; a < fc; a++) {
          w[idx[a]] = w[idx[a]] + t * (y[a] - w[idx[a]]);
        }
        for(int a = 0; a < fc; a++) {
          if(w[idx[a]] <= 1e-13) {
            w[idx[a]] = 0;
            free[idx[a]] = false;
          }
        }
        continue;
      }
      Arrays.fill(w, 0, s, 0);
      for(int a = 0; a < fc; a++) {
        w[idx[a]] = Math.max(0, y[a]);
      }
      final double mu = -y[fc];
      int worst = -1;
      double worstV = -1e-12;
      for(int a = 0; a < s; a++) {
        double v = q[a];
        for(int b = 0; b < s; b++) {
          v += H[a * s + b] * w[b];
        }
        gr[a] = v;
      }
      for(int a = 0; a < s; a++) {
        if(!free[a]) {
          final double lam = gr[a] - mu;
          if(lam < worstV) {
            worstV = lam;
            worst = a;
          }
        }
      }
      if(worst < 0) {
        return;
      }
      free[worst] = true;
    }
  }

  private static double[] gauss(final double[][] M, final int d) {
    for(int c = 0; c < d; c++) {
      int piv = c;
      for(int r = c + 1; r < d; r++) {
        if(Math.abs(M[r][c]) > Math.abs(M[piv][c])) {
          piv = r;
        }
      }
      final double[] t = M[c];
      M[c] = M[piv];
      M[piv] = t;
      final double dv = Math.abs(M[c][c]) < 1e-300 ? 1e-300 : M[c][c];
      for(int r = c + 1; r < d; r++) {
        final double fct = M[r][c] / dv;
        if(fct != 0) {
          for(int k = c; k <= d; k++) {
            M[r][k] -= fct * M[c][k];
          }
        }
      }
    }
    final double[] x = new double[d];
    for(int r = d - 1; r >= 0; r--) {
      double acc = M[r][d];
      for(int k = r + 1; k < d; k++) {
        acc -= M[r][k] * x[k];
      }
      x[r] = acc / (Math.abs(M[r][r]) < 1e-300 ? 1e-300 : M[r][r]);
    }
    return x;
  }
}
