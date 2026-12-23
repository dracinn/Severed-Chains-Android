package legend.game.submap.fieldparty;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import legend.game.types.Model124;
import org.joml.Matrix3f;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

/** Party field-only native-frame skin; immutable source input and per-instance pose arrays. */
public final class FieldPartySkin {
  /** Proper swing and positive source-axis stretch, matching the offline v2 contract. */
  static void fitEndpoint(Matrix3f linear,Vector3f direction,Vector3f target) {
    var current=linear.transform(new Vector3f(direction));
    float length=current.length(),wanted=target.length();
    if(length<1e-7f||wanted<1e-7f)throw new IllegalArgumentException("Degenerate native endpoint");
    var swing=new org.joml.Quaternionf().rotationTo(new Vector3f(current).div(length),new Vector3f(target).div(wanted));
    var stretch=new Matrix3f();var axis=new Vector3f(direction).normalize();float scale=wanted/length-1;
    for(int r=0;r<3;r++)for(int c=0;c<3;c++)stretch.set(c,r,(r==c?1:0)+scale*axis.get(r)*axis.get(c));
    new Matrix3f().rotation(swing).mul(linear,linear);linear.mul(stretch);
  }

  private final float[] source,weights;
  private final int nativeParts,count;
  private final int[] drivers=new int[15],children=new int[15],childRoles=new int[15];
  private final Vector3f[] pivots=new Vector3f[15],offsets=new Vector3f[15],endpoints=new Vector3f[15];
  private final Matrix3f[] base=new Matrix3f[15],linears=new Matrix3f[15],normalMatrices=new Matrix3f[15];
  private final Vector3f[] translations=new Vector3f[15];
  private final float[][] affines=new float[15][12],normals=new float[15][9];
  public float maxEndpointError;

  private static Vector3f vector(JsonObject j,String key,int index) {
    var a=j.getAsJsonArray(key).get(index).getAsJsonArray();
    return new Vector3f(a.get(0).getAsFloat(),a.get(1).getAsFloat(),a.get(2).getAsFloat());
  }
  public FieldPartySkin(float[] vertices,Path assets,String expectedSource) throws IOException {
    source=vertices.clone();count=vertices.length/16;
    var bind=JsonParser.parseString(Files.readString(assets.resolve("bind.json"))).getAsJsonObject();
    if(!expectedSource.equals(bind.get("source_sha256").getAsString())||bind.get("version").getAsInt()!=2)throw new IOException("Wrong party field bind source/version");
    nativeParts=15;
    if(!"proper_rotation_positive_axial_scale".equals(bind.get("endpoint_mode").getAsString()))throw new IOException("Wrong endpoint algorithm");
    java.util.Arrays.fill(children,-1);
    for(int role=0;role<15;role++) {
      drivers[role]=bind.has("native_drivers")?bind.getAsJsonArray("native_drivers").get(role).getAsInt():role;
      if(drivers[role]<0||drivers[role]>=nativeParts)throw new IOException("Invalid native driver");
      for(int prior=0;prior<role;prior++)if(drivers[prior]==drivers[role])throw new IOException("Duplicate native driver");
      pivots[role]=vector(bind,"source_pivots",role);
      offsets[role]=bind.has("native_local_offsets")?vector(bind,"native_local_offsets",role):new Vector3f();
      base[role]=new Matrix3f();linears[role]=new Matrix3f();normalMatrices[role]=new Matrix3f();translations[role]=new Vector3f();
      var values=bind.getAsJsonArray("source_to_part_linears").get(role).getAsJsonArray();
      for(int r=0;r<3;r++)for(int c=0;c<3;c++)base[role].set(c,r,values.get(r).getAsJsonArray().get(c).getAsFloat());
      if(!pivots[role].isFinite()||!offsets[role].isFinite()||!base[role].isFinite()||base[role].determinant()<=0)throw new IOException("Invalid bind affine");
    }
    for(var value:bind.getAsJsonArray("endpoint_constraints")) {
      var item=value.getAsJsonObject();int role=item.get("role").getAsInt(),child=item.get("native_child").getAsInt();
      if(role<0||role>=15||child<0||child>=nativeParts||children[role]>=0)throw new IOException("Invalid endpoint constraint");
      var a=item.getAsJsonArray("source_endpoint");
      endpoints[role]=new Vector3f(a.get(0).getAsFloat(),a.get(1).getAsFloat(),a.get(2).getAsFloat()).sub(pivots[role]);
      if(!endpoints[role].isFinite()||endpoints[role].lengthSquared()<1e-10)throw new IOException("Degenerate endpoint");
      children[role]=child;
      childRoles[role]=-1;
      for(int other=0;other<15;other++)if(drivers[other]==child)childRoles[role]=other;
      if(childRoles[role]<0)throw new IOException("Endpoint child has no body role");
    }
    var b=ByteBuffer.wrap(Files.readAllBytes(assets.resolve("native-weights.bin"))).order(ByteOrder.LITTLE_ENDIAN);
    if(b.remaining()!=16L+count*15L*4||b.getInt()!=0x57534c50||b.getInt()!=1||b.getInt()!=count||b.getInt()!=15)throw new IOException("Invalid native weights");
    weights=new float[count*15];
    for(int i=0;i<count;i++) {
      float sum=0;
      for(int role=0;role<15;role++) {
        float w=b.getFloat();if(!Float.isFinite(w)||w<0)throw new IOException("Invalid weight");weights[i*15+role]=w;sum+=w;
      }
      if(Math.abs(sum-1)>3e-7)throw new IOException("Unnormalized weights");
    }
  }

  public void apply(Model124 model,float[] output) {
    if(model.modelParts_00.length!=nativeParts||output.length!=source.length)throw new IllegalArgumentException("Wrong native layout/output");
    maxEndpointError=0;
    for(int role=0;role<15;role++) {
      var coord=model.modelParts_00[drivers[role]].coord2_04.coord;
      var linear=linears[role].set(coord).mul(base[role]);
      var translation=coord.transform(new Vector3f(offsets[role])).add(coord.transfer);translations[role].set(translation);
      if(children[role]>=0) {
        var d=endpoints[role];
        var child=model.modelParts_00[children[role]].coord2_04.coord; var desired=child.transform(new Vector3f(offsets[childRoles[role]])).add(child.transfer).sub(translation);
        fitEndpoint(linear,d,desired);
        maxEndpointError=Math.max(maxEndpointError,linear.transform(new Vector3f(d)).distance(desired));
      }
      if(!linear.isFinite()||linear.determinant()<1e-5)throw new IllegalArgumentException("Nonfinite/inverted native affine");
      var normal=normalMatrices[role].set(linear).invert().transpose();
      var origin=linear.transform(new Vector3f(pivots[role])).negate().add(translation);
      for(int r=0;r<3;r++) {
        for(int c=0;c<3;c++) {affines[role][r*4+c]=linear.get(c,r);normals[role][r*3+c]=normal.get(c,r);}
        affines[role][r*4+3]=origin.get(r);
      }
    }
    for(int i=0;i<count;i++) {
      int o=i*16;float x=source[o],y=source[o+1],z=source[o+2],nx=source[o+4],ny=source[o+5],nz=source[o+6];
      float px=0,py=0,pz=0,vx=0,vy=0,vz=0;
      for(int role=0;role<15;role++) {
        float w=weights[i*15+role];if(w==0)continue;var a=affines[role];var n=normals[role];
        px+=w*(a[0]*x+a[1]*y+a[2]*z+a[3]);py+=w*(a[4]*x+a[5]*y+a[6]*z+a[7]);pz+=w*(a[8]*x+a[9]*y+a[10]*z+a[11]);
        vx+=w*(n[0]*nx+n[1]*ny+n[2]*nz);vy+=w*(n[3]*nx+n[4]*ny+n[5]*nz);vz+=w*(n[6]*nx+n[7]*ny+n[8]*nz);
      }
      float length=(float)Math.sqrt(vx*vx+vy*vy+vz*vz);
      if(!Float.isFinite(px)||!Float.isFinite(py)||!Float.isFinite(pz)||!Float.isFinite(length)||length<1e-9)throw new IllegalArgumentException("Invalid skinned geometry");
      output[o]=px;output[o+1]=py;output[o+2]=pz;output[o+4]=vx/length;output[o+5]=vy/length;output[o+6]=vz/length;
    }
  }
}
