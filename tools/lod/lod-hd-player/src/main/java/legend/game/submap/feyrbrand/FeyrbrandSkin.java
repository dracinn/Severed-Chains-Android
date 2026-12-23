package legend.game.submap.feyrbrand;

import com.google.gson.JsonParser;
import legend.game.types.Model124;
import legend.core.MathHelper;
import org.joml.Matrix3f;
import org.joml.Vector3f;
import java.nio.*;
import java.nio.file.*;
import java.io.IOException;

/** Field-only native absolute-part deltas; source arrays are immutable. */
public final class FeyrbrandSkin {
  public static final String SOURCE_SHA="03618ae99e890ad8a1ade343e56b7442a585e4e01b380b8295abfcd679712db6";
  public static final String NATIVE_SHA="1f01d97a9a866bfeef1981a60cc249df540088320a316a31ae2351124c977f28";
  private final float[] source,weights;
  private final int[] joints;
  private final Matrix3f[] inverseReference=new Matrix3f[53],linear=new Matrix3f[53],normal=new Matrix3f[53];
  private final Vector3f[] reference=new Vector3f[53],translation=new Vector3f[53];
  private final Matrix3f registration;
  private final Vector3f offset;
  public FeyrbrandSkin(float[] vertices,Path assets)throws IOException {
    source=vertices.clone();int count=vertices.length/16;
    var j=JsonParser.parseString(Files.readString(assets.resolve("bind.json"))).getAsJsonObject();
    if(j.get("version").getAsInt()!=1||!SOURCE_SHA.equals(j.get("source_sha256").getAsString())||!NATIVE_SHA.equals(j.get("native_sha256").getAsString())||j.get("native_parts").getAsInt()!=53)throw new IOException("Wrong Feyrbrand bind identity");
    float scale=j.get("source_scale").getAsFloat();if(!Float.isFinite(scale)||scale<=0)throw new IOException("Invalid source scale");
    var axis=j.getAsJsonArray("source_axis_diagonal");if(axis.size()!=3||axis.get(0).getAsInt()!=1||axis.get(1).getAsInt()!=-1||axis.get(2).getAsInt()!=-1)throw new IOException("Wrong source axes");
    registration=new Matrix3f().scaling(scale,-scale,-scale);var v=j.getAsJsonArray("source_offset");offset=new Vector3f(v.get(0).getAsFloat(),v.get(1).getAsFloat(),v.get(2).getAsFloat());if(!offset.isFinite())throw new IOException("Invalid offset");
    var ref=j.getAsJsonArray("reference_raw_xyz_translation");if(ref.size()!=53)throw new IOException("Wrong reference parts");
    for(int i=0;i<53;i++){
      var a=ref.get(i).getAsJsonArray();inverseReference[i]=new Matrix3f().rotationZYX(MathHelper.psxDegToRad(a.get(2).getAsInt()),MathHelper.psxDegToRad(a.get(1).getAsInt()),MathHelper.psxDegToRad(a.get(0).getAsInt())).transpose();
      reference[i]=new Vector3f(a.get(3).getAsFloat(),a.get(4).getAsFloat(),a.get(5).getAsFloat());if(!reference[i].isFinite())throw new IOException("Invalid reference");
      linear[i]=new Matrix3f();normal[i]=new Matrix3f();translation[i]=new Vector3f();
    }
    var b=ByteBuffer.wrap(Files.readAllBytes(assets.resolve("weights.bin"))).order(ByteOrder.LITTLE_ENDIAN);
    if(b.remaining()!=16L+24L*count||b.getInt()!=0x57525946||b.getInt()!=1||b.getInt()!=count||b.getInt()!=4)throw new IOException("Wrong weight header/length");
    joints=new int[count*4];weights=new float[count*4];for(int i=0;i<joints.length;i++){joints[i]=b.getShort()&0xffff;if(joints[i]>=53)throw new IOException("Invalid driver");}
    for(int i=0;i<count;i++){float sum=0;for(int k=0;k<4;k++){float w=b.getFloat();if(!Float.isFinite(w)||w<0)throw new IOException("Invalid weight");weights[i*4+k]=w;sum+=w;}if(Math.abs(sum-1)>2e-6)throw new IOException("Unnormalized weights");}
  }
  public void apply(Model124 model,float[] output){
    if(model.modelParts_00.length!=53||output.length!=source.length)throw new IllegalArgumentException("Wrong field layout/output");
    for(int i=0;i<53;i++){
      var coord=model.modelParts_00[i].coord2_04.coord;var delta=linear[i].set(coord).mul(inverseReference[i]);
      delta.transform(new Vector3f(offset).sub(reference[i]),translation[i]);translation[i].add(coord.transfer);
      delta.mul(registration);if(!delta.isFinite()||delta.determinant()<=0)throw new IllegalArgumentException("Invalid native affine");normal[i].set(delta).invert().transpose();
    }
    for(int i=0;i<source.length/16;i++){
      int o=i*16;float x=source[o],y=source[o+1],z=source[o+2],nx=source[o+4],ny=source[o+5],nz=source[o+6];float px=0,py=0,pz=0,vx=0,vy=0,vz=0;
      for(int k=0;k<4;k++){
        int at=i*4+k;float w=weights[at];if(w==0)continue;int bone=joints[at];var a=linear[bone];var t=translation[bone];var n=normal[bone];
        px+=w*(a.m00()*x+a.m10()*y+a.m20()*z+t.x);py+=w*(a.m01()*x+a.m11()*y+a.m21()*z+t.y);pz+=w*(a.m02()*x+a.m12()*y+a.m22()*z+t.z);
        vx+=w*(n.m00()*nx+n.m10()*ny+n.m20()*nz);vy+=w*(n.m01()*nx+n.m11()*ny+n.m21()*nz);vz+=w*(n.m02()*nx+n.m12()*ny+n.m22()*nz);
      }
      float length=(float)Math.sqrt(vx*vx+vy*vy+vz*vz);if(!Float.isFinite(px)||!Float.isFinite(py)||!Float.isFinite(pz)||!Float.isFinite(length)||length<1e-9)throw new IllegalArgumentException("Invalid skinned vertex");
      output[o]=px;output[o+1]=py;output[o+2]=pz;output[o+4]=vx/length;output[o+5]=vy/length;output[o+6]=vz/length;
    }
  }
}
