package legend.game.combat.meru;

import com.google.gson.JsonParser;
import legend.game.types.Model124;
import org.joml.Matrix3f;
import org.joml.Vector3f;
import java.io.IOException;
import java.nio.*;
import java.nio.file.*;

/** Meru-specific measured native frames. Immutable source, no native pose edits. */
public final class MeruSkin {
  private final float[] source;
  private final int[][] indices;
  private final float[][] weights;
  private final Vector3f[] pivots=new Vector3f[22],offsets=new Vector3f[22],translations=new Vector3f[22];
  private final Matrix3f[] correction=new Matrix3f[22],linear=new Matrix3f[22],normal=new Matrix3f[22];
  private final float scale;
  private final Vector3f p=new Vector3f(),n=new Vector3f(),q=new Vector3f();

  public MeruSkin(float[] vertices,Path folder) throws Exception {
    source=vertices.clone();int count=source.length/16;indices=new int[count][4];weights=new float[count][4];
    var j=JsonParser.parseString(Files.readString(folder.resolve("bind.json"))).getAsJsonObject();
    if(j.get("version").getAsInt()!=1||j.get("native_part_count").getAsInt()!=22
      ||!MeruBattleModel.GLB_SHA.equals(j.get("source_glb_sha256").getAsString())
      ||!MeruBattleModel.hash(folder.resolve("mesh.trls")).equals(j.get("mesh_sha256").getAsString())
      ||!MeruBattleModel.hash(folder.resolve("weights.bin")).equals(j.get("weights_sha256").getAsString()))throw new IOException("Wrong Meru bind/weights/source");
    scale=j.get("scale").getAsFloat();if(!Float.isFinite(scale)||scale<=0)throw new IOException("Invalid Meru scale");
    for(int i=0;i<22;i++) {
      var a=j.getAsJsonArray("source_pivots").get(i).getAsJsonArray();pivots[i]=new Vector3f(a.get(0).getAsFloat(),a.get(1).getAsFloat(),a.get(2).getAsFloat());
      a=j.getAsJsonArray("native_bind_offsets").get(i).getAsJsonArray();offsets[i]=new Vector3f(a.get(0).getAsFloat(),a.get(1).getAsFloat(),a.get(2).getAsFloat());
      correction[i]=new Matrix3f();linear[i]=new Matrix3f();normal[i]=new Matrix3f();translations[i]=new Vector3f();
      var rows=j.getAsJsonArray("corrections").get(i).getAsJsonArray();
      for(int row=0;row<3;row++)for(int col=0;col<3;col++)correction[i].set(col,row,rows.get(row).getAsJsonArray().get(col).getAsFloat());
      if(!pivots[i].isFinite()||!offsets[i].isFinite()||!correction[i].isFinite()||correction[i].determinant()<.00001f)throw new IOException("Invalid Meru frame");
    }
    var bytes=ByteBuffer.wrap(Files.readAllBytes(folder.resolve("weights.bin"))).order(ByteOrder.LITTLE_ENDIAN);
    if(bytes.remaining()!=16+count*32||bytes.getInt()!=0x5457524d||bytes.getInt()!=1||bytes.getInt()!=count||bytes.getInt()!=4)throw new IOException("Invalid Meru weight header");
    for(int v=0;v<count;v++) {
      for(int k=0;k<4;k++){indices[v][k]=bytes.getInt();if(indices[v][k]<0||indices[v][k]>=22)throw new IOException("Invalid Meru part index");}
      float sum=0;
      for(int k=0;k<4;k++){float w=bytes.getFloat();if(!Float.isFinite(w)||w<0)throw new IOException("Invalid Meru weight");weights[v][k]=w;sum+=w;}
      if(Math.abs(sum-1)>.00001f)throw new IOException("Unnormalized Meru weights");
    }
  }

  public void apply(Model124 model,float[] output) {
    if(model.modelParts_00.length!=22||output.length!=source.length)throw new IllegalArgumentException("Incompatible Meru model/buffer");
    for(int i=0;i<22;i++) {
      var c=model.modelParts_00[i].coord2_04.coord;
      linear[i].set(c).mul(correction[i]).scale(scale);
      normal[i].set(linear[i]).invert().transpose();
      linear[i].transform(pivots[i],translations[i]).negate().add(c.transfer);
      new Matrix3f(c).transform(offsets[i],q);translations[i].add(q);
    }
    for(int v=0;v<indices.length;v++) {
      int o=v*16;p.zero();n.zero();
      for(int k=0;k<4;k++) {
        float w=weights[v][k];if(w==0)continue;int i=indices[v][k];
        q.set(source[o],source[o+1],source[o+2]);linear[i].transform(q).add(translations[i]);p.fma(w,q);
        q.set(source[o+4],source[o+5],source[o+6]);normal[i].transform(q);n.fma(w,q);
      }
      n.normalize();output[o]=p.x;output[o+1]=p.y;output[o+2]=p.z;
      output[o+4]=n.x;output[o+5]=n.y;output[o+6]=n.z;
    }
  }
}
