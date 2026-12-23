package legend.game.combat.shana;

import com.google.gson.JsonParser;
import legend.game.types.Model124;
import org.joml.Matrix3f;
import org.joml.Vector3f;
import org.joml.Quaternionf;
import java.io.IOException;
import java.nio.*;
import java.nio.file.*;

/** Separate Shana bind: native part frames, immutable source, four measured influences. */
public final class ShanaSkin {
  private final float[] source;
  private final int[][] indices;
  private final float[][] weights;
  private final Vector3f[] pivots=new Vector3f[20],translations=new Vector3f[20];
  private final Vector3f[] nativeOffsets=new Vector3f[20];
  private final Matrix3f[] correction=new Matrix3f[20],linear=new Matrix3f[20],normal=new Matrix3f[20];
  private final float scale;
  private final boolean blendWrist;
  private final float[] wristTotal,wristFraction;
  private final Matrix3f foreRotation=new Matrix3f(),handRotation=new Matrix3f();
  private final Quaternionf foreQuaternion=new Quaternionf(),handQuaternion=new Quaternionf();
  private final Quaternionf wristReference=new Quaternionf();
  private final ShanaArmBlend armBlend;
  public ShanaSkin(float[] vertices,Path folder) throws Exception {
    source=vertices.clone();int nv=vertices.length/16;indices=new int[nv][4];weights=new float[nv][4];
    var j=JsonParser.parseString(Files.readString(folder.resolve("bind.json"))).getAsJsonObject();
    boolean sourceMatches=j.has("source_glb_sha256")?ShanaBattleModel.GLB_SHA.equals(j.get("source_glb_sha256").getAsString()):j.has("source_fbx_sha256")&&ShanaBattleModel.SOURCE_SHA.equals(j.get("source_fbx_sha256").getAsString());
    if(j.get("version").getAsInt()!=1 || j.get("native_part_count").getAsInt()!=20 || !sourceMatches)throw new IOException("Wrong Shana bind");
    if(!ShanaBattleModel.hash(folder.resolve("mesh.trls")).equals(j.get("mesh_sha256").getAsString()))throw new IOException("Wrong bind geometry");
    if(!ShanaBattleModel.hash(folder.resolve("weights.bin")).equals(j.get("weights_sha256").getAsString()))throw new IOException("Wrong Shana weights");
    scale=j.get("scale").getAsFloat();if(!Float.isFinite(scale)||scale<=0)throw new IOException("Invalid bind scale");
    for(int i=0;i<20;i++) {
      var p=j.getAsJsonArray("source_pivots").get(i).getAsJsonArray();pivots[i]=new Vector3f(p.get(0).getAsFloat(),p.get(1).getAsFloat(),p.get(2).getAsFloat());
      correction[i]=new Matrix3f();linear[i]=new Matrix3f();normal[i]=new Matrix3f();translations[i]=new Vector3f();
      var a=j.getAsJsonArray("corrections").get(i).getAsJsonArray();
      for(int row=0;row<3;row++)for(int col=0;col<3;col++)correction[i].set(col,row,a.get(row).getAsJsonArray().get(col).getAsFloat());
      if(!pivots[i].isFinite()||!correction[i].isFinite()||correction[i].determinant()<.0001f)throw new IOException("Invalid Shana bind matrix");
      nativeOffsets[i]=new Vector3f();
      if(j.has("native_bind_offsets")) {
        var offset=j.getAsJsonArray("native_bind_offsets").get(i).getAsJsonArray();
        nativeOffsets[i].set(offset.get(0).getAsFloat(),offset.get(1).getAsFloat(),offset.get(2).getAsFloat());
        if(!nativeOffsets[i].isFinite())throw new IOException("Invalid native socket offset");
      }
    }
    var b=ByteBuffer.wrap(Files.readAllBytes(folder.resolve("weights.bin"))).order(ByteOrder.LITTLE_ENDIAN);
    if(b.remaining()!=16+nv*32 || b.getInt()!=0x54574853 || b.getInt()!=1 || b.getInt()!=nv || b.getInt()!=4)throw new IOException("Invalid weight header");
    for(int v=0;v<nv;v++) {
      for(int k=0;k<4;k++){indices[v][k]=b.getInt();if(indices[v][k]<0||indices[v][k]>=20)throw new IOException("Invalid part influence");}
      float sum=0;for(int k=0;k<4;k++){float w=b.getFloat();if(!Float.isFinite(w)||w<0)throw new IOException("Invalid weight");weights[v][k]=w;sum+=w;}
      if(Math.abs(sum-1)>.00001f)throw new IOException("Unnormalized weights");
    }
    armBlend=j.has("bow_arm_rotation_blend")?new ShanaArmBlend(j.getAsJsonObject("bow_arm_rotation_blend"),indices,weights,pivots[0]):null;
    blendWrist=j.has("wrist_rotation_blend")&&armBlend==null;
    wristTotal=new float[nv];wristFraction=new float[nv];
    if(blendWrist) {
      var blend=j.getAsJsonObject("wrist_rotation_blend");
      if(blend.getAsJsonArray("parts").get(0).getAsInt()!=0||blend.getAsJsonArray("parts").get(1).getAsInt()!=10)throw new IOException("Wrong Shana wrist parts");
      var reference=blend.getAsJsonArray("relative_quaternion_reference");wristReference.set(reference.get(0).getAsFloat(),reference.get(1).getAsFloat(),reference.get(2).getAsFloat(),reference.get(3).getAsFloat());
      if(!wristReference.isFinite()||Math.abs(wristReference.lengthSquared()-1)>.00001f)throw new IOException("Invalid wrist reference rotation");
      for(int v=0;v<nv;v++) {
        float a=0,h=0;for(int k=0;k<4;k++){if(indices[v][k]==0)a+=weights[v][k];if(indices[v][k]==10)h+=weights[v][k];}
        if(a==0||h==0)continue;wristTotal[v]=a+h;wristFraction[v]=h/(a+h);
      }
    }
  }
  static void polarRotation(Matrix3f affine,Matrix3f rotation) {
    rotation.set(affine);
    for(int iteration=0;iteration<16;iteration++) {
      var inverse=new Matrix3f(rotation).invert().transpose();rotation.add(inverse).scale(.5f);
    }
  }
  public void apply(Model124 model,float[] output) {
    if(model.modelParts_00.length!=20 || output.length!=source.length)throw new IllegalArgumentException("Incompatible Shana model/buffer");
    for(int i=0;i<20;i++) {
      var c=model.modelParts_00[i].coord2_04.coord;
      linear[i].set(c).mul(correction[i]).scale(scale);
      normal[i].set(linear[i]).invert().transpose();
      linear[i].transform(pivots[i],translations[i]).negate().add(c.transfer);
      translations[i].add(new Matrix3f(c).transform(new Vector3f(nativeOffsets[i])));
    }
    var p=new Vector3f();var n=new Vector3f();var q=new Vector3f();var wrist0=new Vector3f();var wrist1=new Vector3f();var rotation=new Quaternionf();
    var s0=new Matrix3f();var s1=new Matrix3f();var stretch=new Matrix3f();var inverseStretch=new Matrix3f();
    var relative=new Quaternionf();float relativeLength=0,relativeHalfAngle=0;
    if(armBlend!=null)armBlend.begin(linear,translations,scale);
    if(blendWrist) {
      polarRotation(new Matrix3f(linear[0]).scale(1/scale),foreRotation);polarRotation(new Matrix3f(linear[10]).scale(1/scale),handRotation);
      foreRotation.getNormalizedRotation(foreQuaternion);handRotation.getNormalizedRotation(handQuaternion);
      relative.set(foreQuaternion).conjugate().mul(handQuaternion).normalize();
      if(relative.dot(wristReference)<0)relative.set(-relative.x,-relative.y,-relative.z,-relative.w);
      relativeLength=(float)Math.sqrt(relative.x*relative.x+relative.y*relative.y+relative.z*relative.z);relativeHalfAngle=(float)Math.atan2(relativeLength,relative.w);
      s0.set(foreRotation).transpose().mul(linear[0]);s1.set(handRotation).transpose().mul(linear[10]);
      linear[0].transform(pivots[10],wrist0).add(translations[0]);linear[10].transform(pivots[10],wrist1).add(translations[10]);
    }
    for(int v=0;v<indices.length;v++) {
      int o=v*16;p.zero();n.zero();
      for(int k=0;k<4;k++) {
        float w=weights[v][k];if(w==0)continue;int i=indices[v][k];
        if(armBlend!=null&&armBlend.includes(v,i))continue;
        if(blendWrist&&wristTotal[v]>0&&(i==0||i==10))continue;
        q.set(source[o],source[o+1],source[o+2]);linear[i].transform(q).add(translations[i]);p.fma(w,q);
        q.set(source[o+4],source[o+5],source[o+6]);normal[i].transform(q);n.fma(w,q);
      }
      if(armBlend!=null)armBlend.add(v,source,p,n);
      if(blendWrist&&wristTotal[v]>0) {
        // Fix the rotation branch to the measured idle reference. Choosing the
        // shortest arc independently each frame flips four native pose pairs
        // at pi and produces a visible wrist pop despite finite coordinates.
        if(relativeLength>1e-8f) {
          float sine=(float)Math.sin(relativeHalfAngle*wristFraction[v])/relativeLength;
          rotation.set(relative.x*sine,relative.y*sine,relative.z*sine,(float)Math.cos(relativeHalfAngle*wristFraction[v])).premul(foreQuaternion);
        }else rotation.set(foreQuaternion);
        stretch.set(s0).lerp(s1,wristFraction[v]);inverseStretch.set(stretch).invert().transpose();
        q.set(source[o],source[o+1],source[o+2]).sub(pivots[10]);stretch.transform(q);rotation.transform(q);
        q.add(wrist0.x+(wrist1.x-wrist0.x)*wristFraction[v],wrist0.y+(wrist1.y-wrist0.y)*wristFraction[v],wrist0.z+(wrist1.z-wrist0.z)*wristFraction[v]);p.fma(wristTotal[v],q);
        q.set(source[o+4],source[o+5],source[o+6]);inverseStretch.transform(q);rotation.transform(q);n.fma(wristTotal[v],q);
      }
      if(!p.isFinite()||!n.isFinite()||n.lengthSquared()<1e-12f)throw new IllegalStateException("Nonfinite/degenerate Shana deformation");
      n.normalize();output[o]=p.x;output[o+1]=p.y;output[o+2]=p.z;
      output[o+4]=n.x;output[o+5]=n.y;output[o+6]=n.z;
    }
  }
}
