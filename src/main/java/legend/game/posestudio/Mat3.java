package legend.game.posestudio;

import java.util.Arrays;

/** Phase 12B.1: tiny 3x3 double-precision matrix helpers (row-major {@code double[9]}) for the calibration; the numpy operations of the accepted preparation scripts need nothing more. */
final class Mat3 {
  private Mat3() { }

  static double[] identity() {
    return new double[] {1, 0, 0, 0, 1, 0, 0, 0, 1};
  }

  static double[] mul(final double[] a, final double[] b) {
    final double[] o = new double[9];
    for(int r = 0; r < 3; r++) {
      for(int c = 0; c < 3; c++) {
        o[r * 3 + c] = a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c];
      }
    }
    return o;
  }

  static double[] transpose(final double[] a) {
    return new double[] {a[0], a[3], a[6], a[1], a[4], a[7], a[2], a[5], a[8]};
  }

  static double[] mulVec(final double[] a, final double[] v) {
    return new double[] {a[0] * v[0] + a[1] * v[1] + a[2] * v[2], a[3] * v[0] + a[4] * v[1] + a[5] * v[2], a[6] * v[0] + a[7] * v[1] + a[8] * v[2]};
  }

  static double[] scale(final double[] a, final double s) {
    final double[] o = new double[9];
    for(int i = 0; i < 9; i++) {
      o[i] = a[i] * s;
    }
    return o;
  }

  static double det(final double[] a) {
    return a[0] * (a[4] * a[8] - a[5] * a[7]) - a[1] * (a[3] * a[8] - a[5] * a[6]) + a[2] * (a[3] * a[7] - a[4] * a[6]);
  }

  static double[] inverse(final double[] a) {
    final double d = det(a);
    if(!(Math.abs(d) > 1e-300) || !Double.isFinite(d)) {
      return null;
    }
    final double id = 1.0 / d;
    return new double[] {
      (a[4] * a[8] - a[5] * a[7]) * id, (a[2] * a[7] - a[1] * a[8]) * id, (a[1] * a[5] - a[2] * a[4]) * id,
      (a[5] * a[6] - a[3] * a[8]) * id, (a[0] * a[8] - a[2] * a[6]) * id, (a[2] * a[3] - a[0] * a[5]) * id,
      (a[3] * a[7] - a[4] * a[6]) * id, (a[1] * a[6] - a[0] * a[7]) * id, (a[0] * a[4] - a[1] * a[3]) * id
    };
  }

  /** Matrix with the given columns. */
  static double[] columns(final double[] c0, final double[] c1, final double[] c2) {
    return new double[] {c0[0], c1[0], c2[0], c0[1], c1[1], c2[1], c0[2], c1[2], c2[2]};
  }

  static double[] diag(final double a, final double b, final double c) {
    return new double[] {a, 0, 0, 0, b, 0, 0, 0, c};
  }

  static double dot(final double[] a, final double[] b) {
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
  }

  static double[] cross(final double[] a, final double[] b) {
    return new double[] {a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
  }

  static double norm(final double[] v) {
    return Math.sqrt(dot(v, v));
  }

  static double[] normalized(final double[] v) {
    final double l = norm(v);
    return new double[] {v[0] / l, v[1] / l, v[2] / l};
  }

  static double[] sub(final double[] a, final double[] b) {
    return new double[] {a[0] - b[0], a[1] - b[1], a[2] - b[2]};
  }

  static double[] add(final double[] a, final double[] b) {
    return new double[] {a[0] + b[0], a[1] + b[1], a[2] + b[2]};
  }

  static double[] mulS(final double[] a, final double s) {
    return new double[] {a[0] * s, a[1] * s, a[2] * s};
  }

  /** Frame with columns x = d, y = forward made orthogonal to x, z = x cross y ({@code frame()} of prepare_rig_battle_bind.py). */
  static double[] frame(final double[] d, final double[] forward) {
    final double[] x = normalized(d);
    final double[] y = normalized(sub(forward, mulS(x, dot(x, forward))));
    return columns(x, y, cross(x, y));
  }

  /** Orthogonal polar factor U*Vt of a nonsingular matrix (what {@code u @ vt} of the SVD is in the accepted scripts), by Newton iteration. Null when singular. */
  static double[] polar(final double[] a) {
    double[] x = a.clone();
    for(int i = 0; i < 100; i++) {
      final double[] inv = inverse(x);
      if(inv == null) {
        return null;
      }
      final double[] t = transpose(inv);
      final double[] next = new double[9];
      double diff = 0;
      for(int k = 0; k < 9; k++) {
        next[k] = 0.5 * (x[k] + t[k]);
        diff = Math.max(diff, Math.abs(next[k] - x[k]));
      }
      x = next;
      if(diff < 1e-15) {
        break;
      }
    }
    return x;
  }

  /** Eigenvector of the largest eigenvalue of a symmetric 3x3 matrix (Jacobi rotations). */
  static double[] principalAxis(final double[] sym) {
    final double[] a = sym.clone();
    final double[] v = identity();
    for(int sweep = 0; sweep < 60; sweep++) {
      double off = Math.abs(a[1]) + Math.abs(a[2]) + Math.abs(a[5]);
      if(off < 1e-18) {
        break;
      }
      for(int p = 0; p < 2; p++) {
        for(int q = p + 1; q < 3; q++) {
          if(Math.abs(a[p * 3 + q]) < 1e-300) {
            continue;
          }
          final double theta = (a[q * 3 + q] - a[p * 3 + p]) / (2 * a[p * 3 + q]);
          final double t = Math.signum(theta == 0 ? 1 : theta) / (Math.abs(theta) + Math.sqrt(theta * theta + 1));
          final double c = 1 / Math.sqrt(t * t + 1), s = t * c;
          for(int k = 0; k < 3; k++) {
            final double akp = a[k * 3 + p], akq = a[k * 3 + q];
            a[k * 3 + p] = c * akp - s * akq;
            a[k * 3 + q] = s * akp + c * akq;
          }
          for(int k = 0; k < 3; k++) {
            final double apk = a[p * 3 + k], aqk = a[q * 3 + k];
            a[p * 3 + k] = c * apk - s * aqk;
            a[q * 3 + k] = s * apk + c * aqk;
          }
          for(int k = 0; k < 3; k++) {
            final double vkp = v[k * 3 + p], vkq = v[k * 3 + q];
            v[k * 3 + p] = c * vkp - s * vkq;
            v[k * 3 + q] = s * vkp + c * vkq;
          }
        }
      }
    }
    int best = 0;
    for(int i = 1; i < 3; i++) {
      if(a[i * 3 + i] > a[best * 3 + best]) {
        best = i;
      }
    }
    return new double[] {v[best], v[3 + best], v[6 + best]};
  }

  /** numpy.median of a list of values. */
  static double median(final double[] values) {
    final double[] s = values.clone();
    Arrays.sort(s);
    final int n = s.length;
    return n % 2 == 1 ? s[n / 2] : 0.5 * (s[n / 2 - 1] + s[n / 2]);
  }
}
