package legend.game.submap.fieldparty;

import legend.core.gte.ModelPart10;
import legend.game.types.Keyframe0c;
import legend.game.types.Model124;
import org.joml.Quaternionf;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Phase 8.1F.3A.1 diagnostic (investigation only, default OFF): with {@code -Dhdbattle.timingTrace=<file>} every HD battle draw appends one CSV line comparing the engine animation counters with the
 * pose the native parts actually hold at draw time. The held pose is located INDEPENDENTLY of the counters by matching every native part's current pose quaternion ({@code coord2.transforms.quat}, what
 * {@code Models.applyKeyframe / applyInterpolationFrame} write and what the HD rig reads) against the decoded keyframes {@code keyframes_90}, scanning integer keys and fractional positions
 * (nlerp between neighbouring keys). Production behaviour is untouched: with the property absent nothing here runs.
 *
 * <p>Columns: {@code char, draw, clip(fingerprint prefix), keys, totalFrames, currentKeyframe, subFrame, remaining, animState, interpScale, disableInterp, loaderKeyPos, heldKey(best), heldResidDeg, heldKeyInt(best integer key),
 * heldIntResidDeg, predicted(max(0, c-1+s/fpk))}</p>
 */
public final class BattleTimingTrace {
  private static final String FILE = System.getProperty("hdbattle.timingTrace");
  public static final boolean ON = FILE != null && !FILE.isBlank();
  private static PrintWriter out;
  private static long draw;
  private static Object lastClip;
  private static String lastFp = "";
  private static final Quaternionf A = new Quaternionf(), B = new Quaternionf(), C = new Quaternionf();

  private BattleTimingTrace() { }

  public static synchronized void record(final int charId, final Model124 model) {
    if(!ON || model.keyframes_90 == null) {
      return;
    }
    try {
      if(out == null) {
        Files.createDirectories(Path.of(FILE).toAbsolutePath().getParent());
        out = new PrintWriter(Files.newBufferedWriter(Path.of(FILE)), true);
        out.println("# char,draw,clip,keys,totalFrames,currentKeyframe,subFrame,remaining,animState,interpScale,disableInterp,loaderKeyPos,heldKey,heldResidDeg,heldKeyInt,heldIntResidDeg,predicted,predResidDeg,loaderResidDeg,wrapResidDeg");
      }
      final Keyframe0c[][] keys = model.keyframes_90;
      if(lastClip != keys) {
        lastClip = keys;
        lastFp = BattleAnimationCorrection.fingerprint(keys).substring(0, 8);
      }
      final int n = keys.length;
      double bestInt = Double.MAX_VALUE;
      int bestIntKey = 0;
      for(int k = 0; k < n; k++) {
        final double e = residual(model, keys[k], null, 0f);
        if(e < bestInt) {
          bestInt = e;
          bestIntKey = k;
        }
      }
      double best = Double.MAX_VALUE;
      float bestPos = 0f;
      for(int k = 0; k < n; k++) {
        for(int f = 0; f < 8; f++) {
          if(k == n - 1 && f > 0) {
            break;
          }
          final float t = f / 8f;
          final double e = f == 0 ? residual(model, keys[k], null, 0f) : residual(model, keys[k], keys[k + 1], t);
          if(e < best) {
            best = e;
            bestPos = k + t;
          }
        }
      }
      final int perKey = Math.max(1, Math.round(2 * model.interpolationScale));
      final int fpk = model.disableInterpolation_a2 ? Math.max(1, perKey / 2) : perKey;
      final float predicted = Math.max(0f, model.currentKeyframe_94 - 1 + (float)model.subFrameIndex / fpk);
      final int parts = Math.max(1, model.modelParts_00.length);
      final double residPred = residualAt(model, keys, predicted) / parts;
      final double residLoader = residualAt(model, keys, BattleAnimationCorrection.keyPos(model)) / parts;
      // wrap segment (the engine's loop restart interpolates from the LAST key toward key 0): residual of that candidate at the current sub-frame
      final double residWrap = n > 1 ? residual(model, keys[n - 1], keys[0], Math.min(1f, (float)model.subFrameIndex / fpk)) / parts : Double.NaN;
      out.println(charId + "," + draw++ + "," + lastFp + "," + n + "," + model.totalFrames_9a + "," + model.currentKeyframe_94 + "," + model.subFrameIndex + "," + model.remainingFrames_9e + "," + model.animationState_9c + ","
        + model.interpolationScale + "," + model.disableInterpolation_a2 + "," + BattleAnimationCorrection.keyPos(model) + "," + bestPos + "," + (best / Math.max(1, model.modelParts_00.length)) + "," + bestIntKey + ","
        + (bestInt / Math.max(1, model.modelParts_00.length)) + "," + predicted + "," + residPred + "," + residLoader + "," + residWrap);
    } catch(final IOException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Sum over parts of the residual at a (possibly fractional) key position, clamped to the clip. */
  private static double residualAt(final Model124 model, final Keyframe0c[][] keys, final float pos) {
    final float p = Math.max(0f, Math.min(keys.length - 1, pos));
    final int k = (int)Math.floor(p);
    final float f = p - k;
    return f < 1e-5f || k + 1 >= keys.length ? residual(model, keys[k], null, 0f) : residual(model, keys[k], keys[k + 1], f);
  }

  /** Sum over parts of the angle (degrees) between the part's current pose quaternion and the (optionally nlerp'ed) key quaternion. */
  private static double residual(final Model124 model, final Keyframe0c[] a, final Keyframe0c[] b, final float t) {
    double sum = 0;
    final ModelPart10[] parts = model.modelParts_00;
    for(int i = 0; i < parts.length; i++) {
      A.set(a[i].quat);
      if(b != null) {
        B.set(b[i].quat);
        A.nlerp(B, t, C);
      } else {
        C.set(A);
      }
      final Quaternionf q = parts[i].coord2_04.transforms.quat;
      final double dot = Math.min(1.0, Math.abs(C.x * q.x + C.y * q.y + C.z * q.z + C.w * q.w));
      sum += Math.toDegrees(2 * Math.acos(dot));
    }
    return sum;
  }
}
