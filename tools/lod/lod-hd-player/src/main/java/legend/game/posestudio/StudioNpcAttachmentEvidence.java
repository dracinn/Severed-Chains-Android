package legend.game.posestudio;

import org.joml.Matrix3d;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Measures a directed native attachment without assuming a skeleton in the native part table. */
final class StudioNpcAttachmentEvidence {
  static final double MAX_AUTOMATIC_RESIDUAL = 0.03;
  static final double RADIANS_PER_UNIT = 2.0 * Math.PI / 4096.0;

  record Residual(int slot, double p90OverHeight) { }

  private StudioNpcAttachmentEvidence() { }

  static List<Residual> measure(final int parent, final int child, final double height,
                                final List<StudioNativeReference.NativeClip> fit,
                                final List<StudioNativeReference.NativeClip> heldOut) {
    if(parent < 0 || child < 0 || parent == child || !Double.isFinite(height) || height <= 0
      || fit.size() < 2 || heldOut.isEmpty()) {
      throw new IllegalArgumentException("NPC attachment requires separate drivers, a positive body height, and independent motions");
    }

    final var seen = new ArrayList<short[][][]>();
    final var samples = new ArrayList<Vector3d>();
    for(final var clip : fit) {
      samples.addAll(offsets(clip, parent, child, seen));
    }
    final var pivot = pivot(samples);

    final var measurements = new ArrayList<Residual>(heldOut.size());
    for(final var clip : heldOut) {
      final double[] errors = offsets(clip, parent, child, seen).stream()
        .mapToDouble(offset -> pivot.distance(offset) / height).sorted().toArray();
      final double p90 = errors[(int)Math.ceil(errors.length * 0.90) - 1];
      if(!Double.isFinite(p90)) throw new IllegalArgumentException("Non-finite NPC attachment residual");
      measurements.add(new Residual(clip.slot, p90));
    }
    return List.copyOf(measurements);
  }

  static double fitResidual(final int parent, final int child, final double height,
                            final List<StudioNativeReference.NativeClip> fit) {
    final var seen = new ArrayList<short[][][]>();
    final var samples = new ArrayList<Vector3d>();
    final var byClip = new ArrayList<List<Vector3d>>();
    for(final var clip : fit) {
      final var offsets = offsets(clip, parent, child, seen);
      byClip.add(offsets);
      samples.addAll(offsets);
    }
    final var pivot = pivot(samples);
    return byClip.stream().mapToDouble(clip -> {
      final var errors = clip.stream().mapToDouble(offset -> pivot.distance(offset) / height).sorted().toArray();
      return errors[(int)Math.ceil(errors.length * 0.90) - 1];
    }).max().orElseThrow();
  }

  private static Vector3d pivot(final List<Vector3d> samples) {
    return new Vector3d(median(samples.stream().mapToDouble(v -> v.x).toArray()),
      median(samples.stream().mapToDouble(v -> v.y).toArray()),
      median(samples.stream().mapToDouble(v -> v.z).toArray()));
  }

  private static List<Vector3d> offsets(final StudioNativeReference.NativeClip clip, final int parent,
                                         final int child, final List<short[][][]> seen) {
    if(clip.bpe || clip.partCount > 32 || Math.max(parent, child) >= clip.partCount
      || clip.poses == null || clip.poses.length == 0) {
      throw new IllegalArgumentException("Unsupported NPC attachment clip");
    }
    for(final short[][][] motion : seen) {
      if(Arrays.deepEquals(motion, clip.poses)) {
        throw new IllegalArgumentException("Duplicate decoded motion in NPC attachment evidence");
      }
    }
    seen.add(clip.poses);

    final var offsets = new ArrayList<Vector3d>(clip.poses.length);
    final var inverse = new Matrix3d();
    for(final short[][] key : clip.poses) {
      if(key.length != clip.partCount || key[parent].length != 6 || key[child].length != 6) {
        throw new IllegalArgumentException("Inconsistent NPC attachment pose");
      }
      final short[] from = key[parent];
      final short[] to = key[child];
      inverse.rotationZYX(from[2] * RADIANS_PER_UNIT, from[1] * RADIANS_PER_UNIT,
        from[0] * RADIANS_PER_UNIT).transpose();
      offsets.add(inverse.transform(new Vector3d(to[3] - from[3], to[4] - from[4], to[5] - from[5])));
    }
    return offsets;
  }

  private static double median(final double[] values) {
    Arrays.sort(values);
    return (values[(values.length - 1) / 2] + values[values.length / 2]) / 2.0;
  }
}
