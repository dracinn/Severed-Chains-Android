package legend.game.posestudio;

import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Studio's compact-buffer adapter for the rigid blend in the engine's RigDualQuaternionSkin.
 * Source coordinates already use metres. Prepare in the runtime's output axes so that JOML's
 * matrix-to-quaternion branch and the hemisphere choice also agree near a half turn.
 */
final class StudioDualQuaternionSkin {
  private final float[] palette;

  StudioDualQuaternionSkin(final Matrix3f[] rotations, final Vector3f[] positions, final Vector3f[] pivots) {
    this.palette = new float[rotations.length * 8];
    final Matrix3f nativeRotation = new Matrix3f();
    final Quaternionf q = new Quaternionf();
    final Vector3f translation = new Vector3f();
    for(int joint = 0; joint < rotations.length; joint++) {
      final Matrix3f rotation = rotations[joint];
      nativeRotation.set(rotation).scaleLocal(1, -1, -1);
      q.setFromNormalized(nativeRotation).normalize();
      rotation.transform(pivots[joint], translation).negate().add(positions[joint]);
      final float x = translation.x, y = -translation.y, z = -translation.z;
      final int p = joint * 8;
      this.palette[p] = q.x;
      this.palette[p + 1] = q.y;
      this.palette[p + 2] = q.z;
      this.palette[p + 3] = q.w;
      // Dual part = 0.5 * translation quaternion * real part.
      this.palette[p + 4] = 0.5f * (x * q.w + y * q.z - z * q.y);
      this.palette[p + 5] = 0.5f * (-x * q.z + y * q.w + z * q.x);
      this.palette[p + 6] = 0.5f * (x * q.y - y * q.x + z * q.w);
      this.palette[p + 7] = -0.5f * (x * q.x + y * q.y + z * q.z);
    }
  }

  void apply(final float[] positions, final float[] normals, final int[] influences, final float[] weights, final float[] outPositions, final float[] outNormals) {
    final float[] q = this.palette;
    for(int v = 0; v < positions.length / 3; v++) {
      final int offset = v * 3, weightBase = v * 4;
      int best = weightBase;
      for(int k = weightBase + 1; k < weightBase + 4; k++) {
        if(weights[k] > weights[best]) {
          best = k;
        }
      }
      final int reference = influences[best] * 8;
      float x = 0, y = 0, z = 0, w = 0, dx = 0, dy = 0, dz = 0, dw = 0;
      for(int k = weightBase; k < weightBase + 4; k++) {
        final int p = influences[k] * 8;
        float weight = weights[k];
        if(q[reference] * q[p] + q[reference + 1] * q[p + 1] + q[reference + 2] * q[p + 2] + q[reference + 3] * q[p + 3] < 0) {
          weight = -weight;
        }
        x += weight * q[p];
        y += weight * q[p + 1];
        z += weight * q[p + 2];
        w += weight * q[p + 3];
        dx += weight * q[p + 4];
        dy += weight * q[p + 5];
        dz += weight * q[p + 6];
        dw += weight * q[p + 7];
      }
      final float length = (float)Math.sqrt(x * x + y * y + z * z + w * w);
      if(!Float.isFinite(length) || length < 1e-6f) {
        throw new IllegalArgumentException("Degenerate dual quaternion blend");
      }
      final float inv = 1f / length;
      x *= inv;
      y *= inv;
      z *= inv;
      w *= inv;
      dx *= inv;
      dy *= inv;
      dz *= inv;
      dw *= inv;
      final float px = positions[offset], py = positions[offset + 1], pz = positions[offset + 2];
      float tx = 2 * (y * pz - z * py), ty = 2 * (z * px - x * pz), tz = 2 * (x * py - y * px);
      final float sx = px + w * tx + y * tz - z * ty + 2 * (-dw * x + w * dx - dy * z + dz * y);
      final float sy = py + w * ty + z * tx - x * tz + 2 * (-dw * y + w * dy - dz * x + dx * z);
      final float sz = pz + w * tz + x * ty - y * tx + 2 * (-dw * z + w * dz - dx * y + dy * x);
      if(!Float.isFinite(sx) || !Float.isFinite(sy) || !Float.isFinite(sz)) {
        throw new IllegalArgumentException("Invalid dual quaternion position");
      }
      outPositions[offset] = sx;
      outPositions[offset + 1] = -sy;
      outPositions[offset + 2] = -sz;
      if(outNormals != null) {
        final float nx = normals[offset], ny = normals[offset + 1], nz = normals[offset + 2];
        tx = 2 * (y * nz - z * ny);
        ty = 2 * (z * nx - x * nz);
        tz = 2 * (x * ny - y * nx);
        final float vx = nx + w * tx + y * tz - z * ty;
        final float vy = ny + w * ty + z * tx - x * tz;
        final float vz = nz + w * tz + x * ty - y * tx;
        final float norm = (float)Math.sqrt(vx * vx + vy * vy + vz * vz);
        if(!Float.isFinite(norm) || norm < 1e-9f) {
          throw new IllegalArgumentException("Invalid dual quaternion normal");
        }
        outNormals[offset] = vx / norm;
        outNormals[offset + 1] = -vy / norm;
        outNormals[offset + 2] = -vz / norm;
      }
    }
  }
}
