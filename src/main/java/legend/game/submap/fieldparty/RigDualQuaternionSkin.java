package legend.game.submap.fieldparty;

import org.joml.Matrix3f;
import org.joml.Quaternionf;

/** Optional rigid-transform blend. Keeps uniform source scale separate from rotation/translation. */
public final class RigDualQuaternionSkin {
  private final float[][] palette;

  public RigDualQuaternionSkin(final int joints) {
    this.palette = new float[joints][8];
  }

  public void prepare(final float[][] affines, final float scale) {
    final Matrix3f m = new Matrix3f();
    final Quaternionf q = new Quaternionf();
    for(int j = 0; j < affines.length; j++) {
      final float[] a = affines[j], p = this.palette[j];
      for(int r = 0; r < 3; r++) for(int c = 0; c < 3; c++) m.set(c, r, a[r * 4 + c] / scale);
      q.setFromNormalized(m).normalize();
      p[0] = q.x; p[1] = q.y; p[2] = q.z; p[3] = q.w;
      final float x = a[3], y = a[7], z = a[11];
      p[4] = 0.5f * (x*q.w + y*q.z - z*q.y);
      p[5] = 0.5f * (-x*q.z + y*q.w + z*q.x);
      p[6] = 0.5f * (x*q.y - y*q.x + z*q.w);
      p[7] = -0.5f * (x*q.x + y*q.y + z*q.z);
    }
  }

  public void apply(final float[] source, final int[] influences, final float[] weights, final float scale, final float[] output) {
    for(int i = 0; i < source.length / 16; i++) {
      final int o = i * 16, wbase = i * 4;
      int best = 0;
      for(int k = 1; k < 4; k++) if(weights[wbase+k] > weights[wbase+best]) best = k;
      final float[] reference = this.palette[influences[wbase+best]];
      float x=0, y=0, z=0, w=0, dx=0, dy=0, dz=0, dw=0;
      for(int k = 0; k < 4; k++) {
        final float[] p = this.palette[influences[wbase+k]];
        float weight = weights[wbase+k];
        if(reference[0]*p[0] + reference[1]*p[1] + reference[2]*p[2] + reference[3]*p[3] < 0) weight = -weight;
        x+=weight*p[0]; y+=weight*p[1]; z+=weight*p[2]; w+=weight*p[3];
        dx+=weight*p[4]; dy+=weight*p[5]; dz+=weight*p[6]; dw+=weight*p[7];
      }
      final float length = (float)Math.sqrt(x*x+y*y+z*z+w*w);
      if(!Float.isFinite(length) || length < 1e-6f) throw new IllegalArgumentException("Degenerate dual quaternion blend");
      final float inv = 1f / length;
      x*=inv; y*=inv; z*=inv; w*=inv; dx*=inv; dy*=inv; dz*=inv; dw*=inv;
      final float px=source[o]*scale, py=source[o+1]*scale, pz=source[o+2]*scale;
      float tx=2*(y*pz-z*py), ty=2*(z*px-x*pz), tz=2*(x*py-y*px);
      output[o]=px+w*tx+y*tz-z*ty + 2*(-dw*x+w*dx-dy*z+dz*y);
      output[o+1]=py+w*ty+z*tx-x*tz + 2*(-dw*y+w*dy-dz*x+dx*z);
      output[o+2]=pz+w*tz+x*ty-y*tx + 2*(-dw*z+w*dz-dx*y+dy*x);
      final float nx=source[o+4], ny=source[o+5], nz=source[o+6];
      tx=2*(y*nz-z*ny); ty=2*(z*nx-x*nz); tz=2*(x*ny-y*nx);
      float vx=nx+w*tx+y*tz-z*ty, vy=ny+w*ty+z*tx-x*tz, vz=nz+w*tz+x*ty-y*tx;
      final float nl=(float)Math.sqrt(vx*vx+vy*vy+vz*vz);
      if(!Float.isFinite(output[o]) || !Float.isFinite(output[o+1]) || !Float.isFinite(output[o+2]) || !Float.isFinite(nl) || nl<1e-9f) throw new IllegalArgumentException("Invalid dual quaternion skin");
      output[o+4]=vx/nl; output[o+5]=vy/nl; output[o+6]=vz/nl;
    }
  }
}
