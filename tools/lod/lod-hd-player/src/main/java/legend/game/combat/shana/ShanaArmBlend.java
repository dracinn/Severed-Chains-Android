package legend.game.combat.shana;

import com.google.gson.JsonObject;
import org.joml.*;
import java.io.IOException;

/** Optional Shana bow-arm volume blend; native frames and source remain immutable. */
final class ShanaArmBlend {
  private static final int[] PARTS={16,0,10};
  private final float[][] fractions;
  private final float[] mass;
  private final Quaternionf[] references=new Quaternionf[3],relative=new Quaternionf[3];
  private final Matrix3f[] stretches=new Matrix3f[3];
  private final Vector3f[] centers=new Vector3f[3];
  private final Vector3f pivot;
  private final Quaternionf base=new Quaternionf(),mixed=new Quaternionf(),world=new Quaternionf();
  private final Matrix3f stretch=new Matrix3f(),normal=new Matrix3f();
  private final Vector3f point=new Vector3f(),center=new Vector3f();
  ShanaArmBlend(JsonObject descriptor,int[][] ids,float[][] weights,Vector3f sourceElbow) throws IOException {
    pivot=new Vector3f(sourceElbow);fractions=new float[ids.length][3];mass=new float[ids.length];
    var refs=descriptor.getAsJsonArray("relative_quaternion_references");
    for(int i=0;i<3;i++) {
      var a=refs.get(i).getAsJsonArray();references[i]=new Quaternionf(a.get(0).getAsFloat(),a.get(1).getAsFloat(),a.get(2).getAsFloat(),a.get(3).getAsFloat());
      if(!references[i].isFinite()||java.lang.Math.abs(references[i].lengthSquared()-1)>.00001f)throw new IOException("Invalid bow arm reference");
      relative[i]=new Quaternionf();stretches[i]=new Matrix3f();centers[i]=new Vector3f();
    }
    for(int v=0;v<ids.length;v++) {
      int count=0;
      for(int i=0;i<3;i++){for(int k=0;k<4;k++)if(ids[v][k]==PARTS[i])fractions[v][i]+=weights[v][k];if(fractions[v][i]>0)count++;mass[v]+=fractions[v][i];}
      if(count<2){mass[v]=0;continue;}for(int i=0;i<3;i++)fractions[v][i]/=mass[v];
    }
  }
  boolean includes(int vertex,int part){return mass[vertex]>0&&(part==16||part==0||part==10);}
  void begin(Matrix3f[] linear,Vector3f[] translations,float scale) {
    var rotations=new Matrix3f[3];
    for(int i=0;i<3;i++) {
      int p=PARTS[i];rotations[i]=new Matrix3f(linear[p]).scale(1/scale);ShanaSkin.polarRotation(rotations[i],rotations[i]);
      stretches[i].set(rotations[i]).transpose().mul(linear[p]);linear[p].transform(pivot,centers[i]).add(translations[p]);
    }
    rotations[0].getNormalizedRotation(base);
    for(int i=0;i<3;i++) {
      rotations[i].getNormalizedRotation(world);relative[i].set(base).conjugate().mul(world).normalize();
      if(relative[i].dot(references[i])<0)relative[i].set(-relative[i].x,-relative[i].y,-relative[i].z,-relative[i].w);
    }
  }
  void add(int v,float[] source,Vector3f position,Vector3f vertexNormal) {
    if(mass[v]==0)return;int o=v*16;mixed.set(0,0,0,0);stretch.zero();center.zero();
    for(int i=0;i<3;i++) {
      float f=fractions[v][i];mixed.add(relative[i].x*f,relative[i].y*f,relative[i].z*f,relative[i].w*f);
      for(int row=0;row<3;row++)for(int col=0;col<3;col++)stretch.set(col,row,stretch.get(col,row)+stretches[i].get(col,row)*f);
      center.fma(f,centers[i]);
    }
    if(mixed.lengthSquared()<1e-10f)throw new IllegalStateException("Ambiguous bow arm rotation");
    world.set(base).mul(mixed.normalize());
    point.set(source[o],source[o+1],source[o+2]).sub(pivot);stretch.transform(point);world.transform(point).add(center);position.fma(mass[v],point);
    normal.set(stretch).invert().transpose();point.set(source[o+4],source[o+5],source[o+6]);normal.transform(point);world.transform(point);vertexNormal.fma(mass[v],point);
  }
}
