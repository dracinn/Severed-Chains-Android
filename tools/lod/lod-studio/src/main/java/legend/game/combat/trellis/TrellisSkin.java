package legend.game.combat.trellis;

import com.google.gson.JsonParser;
import com.google.gson.JsonObject;
import legend.game.types.Model124;
import org.joml.Matrix3f;
import org.joml.Vector3f;
import java.nio.file.*;
import java.io.IOException;

/** First CPU skinning derivative. The master and immutable source vertex array are never changed. */
public final class TrellisSkin {
  private final float[] source;
  private final float[][] weights;
  private final float[][] pivots=new float[17][3];
  private final Matrix3f[] corrections=new Matrix3f[17];
  private final Matrix3f[] linears=new Matrix3f[17];
  private final Matrix3f[] stretches=new Matrix3f[17];
  private final Matrix3f[] normalMatrices=new Matrix3f[17];
  private final float[][] translations=new float[17][3];
  private final float scale;
  private final Matrix3f[] gripCorrections=new Matrix3f[17],gripLinears=new Matrix3f[17];
  private final Vector3f[] gripCenters=new Vector3f[17],gripNativeCenters=new Vector3f[17],gripAxes=new Vector3f[17];
  private final float[][] gripTranslations=new float[17][3];
  private final float[] gripAmounts=new float[17];
  private Vector3f handleStart,handleEnd;
  private float wristFadeLo,wristFadeHi,releaseLo,releaseHi,alignmentLo,alignmentHi;
  public volatile float maxDisplacement;

  public TrellisSkin(float[] vertices,Path bind,float minY,float maxY) throws IOException {
    this(vertices,bind,minY,maxY,Boolean.getBoolean("dart.trellis.grip"));
  }
  public TrellisSkin(float[] vertices,Path bind,float minY,float maxY,boolean gripEnabled) throws IOException {
    source=vertices.clone();weights=new float[vertices.length/16][];
    var j=JsonParser.parseString(Files.readString(bind)).getAsJsonObject();
    if(!j.get("master_sha256").getAsString().equals(TrellisBattleModel.MASTER_SHA)) throw new IOException("Wrong skin master");
    scale=j.get("height").getAsFloat()/(maxY-minY);
    for(int i=0;i<17;i++) {
      var p=j.getAsJsonArray("source_pivots").get(i).getAsJsonArray();
      for(int c=0;c<3;c++) pivots[i][c]=p.get(c).getAsFloat();
      var a=j.getAsJsonArray("rotation_corrections").get(i).getAsJsonArray();
      corrections[i]=new Matrix3f();linears[i]=new Matrix3f();
      for(int row=0;row<3;row++)for(int col=0;col<3;col++)corrections[i].set(col,row,a.get(row).getAsJsonArray().get(col).getAsFloat());
      if(Math.abs(corrections[i].determinant()-1)>0.001f)throw new IOException("Invalid bind rotation");
      stretches[i]=new Matrix3f();normalMatrices[i]=new Matrix3f();
      if(j.has("source_stretches") && j.getAsJsonObject("source_stretches").has(Integer.toString(i))) {
        var stretch=j.getAsJsonObject("source_stretches").getAsJsonArray(Integer.toString(i));
        for(int row=0;row<3;row++)for(int col=0;col<3;col++) {
          float value=stretch.get(row).getAsJsonArray().get(col).getAsFloat();
          if(!Float.isFinite(value))throw new IOException("Invalid source stretch");
          stretches[i].set(col,row,value);
        }
        if(!Float.isFinite(stretches[i].determinant()) || stretches[i].determinant()<.0001f)throw new IOException("Singular/inverted source stretch");
      }
    }
    var assignments=loadAssignments(j,bind.getParent());
    for(int i=0;i<weights.length;i++) {
      var arm=assignments.get(Position.of(source[i*16],source[i*16+1],source[i*16+2]));
      weights[i]=weights(source[i*16],source[i*16+1],arm==null?Float.NaN:arm);
    }
    if(gripEnabled) {
      if(!j.has("grip_registration"))throw new IOException("Prepare whole-hand grip registration first");
      var grip=j.getAsJsonObject("grip_registration");
      if(grip.get("version").getAsInt()!=1)throw new IOException("Unsupported grip registration");
      handleStart=vector(grip,"handle_start");handleEnd=vector(grip,"handle_end");
      if(handleStart.distance(handleEnd)<1)throw new IOException("Invalid grip handle axis");
      var fade=grip.getAsJsonArray("wrist_fade_y");wristFadeLo=fade.get(0).getAsFloat();wristFadeHi=fade.get(1).getAsFloat();
      var release=grip.getAsJsonArray("release_distance");releaseLo=release.get(0).getAsFloat();releaseHi=release.get(1).getAsFloat();
      var alignment=grip.getAsJsonArray("release_axis_alignment");alignmentLo=alignment.get(0).getAsFloat();alignmentHi=alignment.get(1).getAsFloat();
      if(!(wristFadeLo<wristFadeHi && releaseLo>=0 && releaseLo<releaseHi && alignmentLo>=0 && alignmentLo<alignmentHi && alignmentHi<=1))throw new IOException("Invalid grip fade/gate");
      for(int p:new int[]{5,6}) {
        var hand=grip.getAsJsonObject("hands").getAsJsonObject(Integer.toString(p));
        gripCenters[p]=vector(hand,"source_center");gripNativeCenters[p]=vector(hand,"native_center");gripAxes[p]=vector(hand,"source_axis");
        if(Math.abs(gripAxes[p].length()-1)>.001f)throw new IOException("Invalid source grip axis");
        var values=hand.getAsJsonArray("rotation_correction");var matrix=new Matrix3f();
        for(int row=0;row<3;row++)for(int col=0;col<3;col++)matrix.set(col,row,values.get(row).getAsJsonArray().get(col).getAsFloat());
        var orthogonal=new Matrix3f(matrix).transpose().mul(matrix);
        if(!matrix.isFinite() || Math.abs(matrix.determinant()-1)>.001f || !orthogonal.equals(new Matrix3f(),.001f))throw new IOException("Invalid grip rotation");
        gripCorrections[p]=matrix;gripLinears[p]=new Matrix3f();
      }
    }
  }
  private static Vector3f vector(JsonObject object,String name) throws IOException {
    var array=object.getAsJsonArray(name);var value=new Vector3f(array.get(0).getAsFloat(),array.get(1).getAsFloat(),array.get(2).getAsFloat());
    if(!value.isFinite())throw new IOException("Invalid grip vector "+name);return value;
  }
  /** Development release heuristic: position AND orientation must agree with the native handle. */
  public float gripAmount(Model124 model,int hand) {
    if(gripCorrections[hand]==null)return 0;
    var coord=model.modelParts_00[hand].coord2_04.coord;
    var sword=model.modelParts_00[14].coord2_04.coord;
    var center=coord.transform(new Vector3f(gripNativeCenters[hand])).add(coord.transfer).sub(sword.transfer);
    new Matrix3f(sword).transpose().transform(center);
    var delta=new Vector3f(handleEnd).sub(handleStart);
    float fraction=Math.max(0,Math.min(1,new Vector3f(center).sub(handleStart).dot(delta)/delta.lengthSquared()));
    float distance=center.distance(new Vector3f(delta).mul(fraction).add(handleStart));
    var axis=gripCorrections[hand].transform(new Vector3f(gripAxes[hand]));coord.transform(axis).normalize();
    var swordAxis=sword.transform(delta.normalize()).normalize();
    float alignment=Math.abs(axis.dot(swordAxis));
    return (1-smooth(distance,releaseLo,releaseHi))*smooth(alignment,alignmentLo,alignmentHi);
  }
  private record Position(int x,int y,int z) {
    private static int bits(float value) {return value==0?0:Float.floatToIntBits(value);}
    static Position of(float x,float y,float z) {return new Position(bits(x),bits(y),bits(z));}
  }
  private static java.util.Map<Position,Float> loadAssignments(JsonObject bind,Path folder) throws IOException {
    var result=new java.util.HashMap<Position,Float>();
    if(!bind.has("anatomical_assignment"))return result;
    var metadata=bind.getAsJsonObject("anatomical_assignment");
    var raw=Files.readAllBytes(folder.resolve(metadata.get("file").getAsString()));
    try {
      var hash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(raw));
      if(!hash.equals(metadata.get("sha256").getAsString()))throw new IOException("Anatomical assignment hash mismatch");
    } catch(java.security.NoSuchAlgorithmException e) {throw new IOException(e);}
    var bytes=java.nio.ByteBuffer.wrap(raw).order(java.nio.ByteOrder.LITTLE_ENDIAN);
    if(raw.length<8 || bytes.getInt()!=0x414c5254)throw new IOException("Invalid anatomical assignment header");
    int count=bytes.getInt();
    if(count<0 || count!=metadata.get("records").getAsInt() || raw.length!=8L+count*16L)throw new IOException("Invalid anatomical assignment size");
    for(int i=0;i<count;i++) {
      float x=bytes.getFloat(),y=bytes.getFloat(),z=bytes.getFloat(),arm=bytes.getFloat();
      if(!Float.isFinite(x)||!Float.isFinite(y)||!Float.isFinite(z)||!Float.isFinite(arm)||arm<0||arm>1)throw new IOException("Invalid anatomical assignment value");
      if(result.put(Position.of(x,y,z),arm)!=null)throw new IOException("Duplicate anatomical assignment position");
    }
    return result;
  }
  private static float smooth(float v,float lo,float hi) {float t=Math.max(0,Math.min(1,(v-lo)/(hi-lo)));return t*t*(3-2*t);}
  public static float[] weights(float x,float y) {
    return weights(x,y,Float.NaN);
  }
  private static float[] weights(float x,float y,float assignedArm) {
    float[] w=new float[17];boolean left=x>=0;
    float head=smooth(y,.275f,.31f)*Math.max(1-smooth(Math.abs(x),.075f,.11f),smooth(y,.32f,.35f));
    // Below the elbows the arms move outwards in the source pose. A constant
    // .125 boundary catches the outer thighs and drags them into hand space.
    // Follow that separation without changing the upper-arm/shoulder mask.
    float lowerHand=1-smooth(y,-.04f,.01f);
    float boundary=.115f+Math.min(.01f,Math.max(0,.22f-y)*.14f)+.05f*lowerHand;
    // The longest fingers reach below -.12; keep the lower cutoff beneath them.
    float arm=smooth(Math.abs(x),boundary,boundary+.03f-.02f*lowerHand)*smooth(y,-.16f,-.145f);
    if(Float.isFinite(assignedArm))arm=assignedArm;
    if(arm>0) {
      int upper=left?12:13,fore=left?0:1,hand=left?5:6;
      float elbow=smooth(y,.105f,.15f),wrist=smooth(y,-.035f,-.005f);
      w[upper]=arm*elbow;w[fore]=arm*(1-elbow)*wrist;w[hand]=arm*(1-elbow)*(1-wrist);
      if(left && y>.195f) {float armor=smooth(y,.195f,.22f);w[9]=w[upper]*armor;w[upper]*=1-armor;}
    } else arm=0;
    float rest=1-arm,chest=smooth(y,.035f,.11f),pelvis=smooth(y,-.04f,.02f);
    w[2]+=rest*chest;
    w[8]+=rest*(1-chest)*pelvis;
    float legs=rest*(1-chest)*(1-pelvis),leftLeg=smooth(x,-.03f,.03f);
    float knee=smooth(y,-.215f,-.145f),ankle=smooth(y,-.425f,-.375f);
    // Continuous waist and crotch weights avoid splitting adjacent vertices
    // between unrelated native part frames at a hard coordinate threshold.
    for(int side=0;side<2;side++) {
      float amount=legs*(side==0?leftLeg:1-leftLeg);
      w[15+side]+=amount*knee;
      w[10+side]+=amount*(1-knee)*ankle;
      w[3+side]+=amount*(1-knee)*(1-ankle);
    }
    // Blend into the existing body assignment rather than abruptly replacing arm
    // weights as soon as a vertex enters the neck transition.
    for(int p=0;p<17;p++)w[p]*=1-head;
    w[7]=head;
    return w;
  }
  /** Output is in model-root space in engine units. Part coordinates are children of that root. */
  public void apply(Model124 model,float[] output) {
    for(int p=0;p<17;p++) {
      var coord=model.modelParts_00[p].coord2_04.coord;
      linears[p].set(coord).mul(corrections[p]).mul(stretches[p]);
      normalMatrices[p].set(linears[p]).invert().transpose();
      var m=linears[p];var v=pivots[p];
      translations[p][0]=coord.transfer.x-scale*(m.m00()*v[0]+m.m10()*v[1]+m.m20()*v[2]);
      translations[p][1]=coord.transfer.y-scale*(m.m01()*v[0]+m.m11()*v[1]+m.m21()*v[2]);
      translations[p][2]=coord.transfer.z-scale*(m.m02()*v[0]+m.m12()*v[1]+m.m22()*v[2]);
      if(gripCorrections[p]!=null) {
        gripAmounts[p]=gripAmount(model,p);
        gripLinears[p].set(coord).mul(gripCorrections[p]);
        var offset=gripLinears[p].transform(new Vector3f(gripCenters[p])).mul(-scale);
        var center=coord.transform(new Vector3f(gripNativeCenters[p])).add(coord.transfer);
        var sword=model.modelParts_00[14].coord2_04.coord;
        var start=sword.transform(new Vector3f(handleStart)).add(sword.transfer);
        var delta=sword.transform(new Vector3f(handleEnd).sub(handleStart));
        float fraction=Math.max(0,Math.min(1,new Vector3f(center).sub(start).dot(delta)/delta.lengthSquared()));
        offset.add(delta.mul(fraction).add(start));
        gripTranslations[p][0]=offset.x;gripTranslations[p][1]=offset.y;gripTranslations[p][2]=offset.z;
      }
    }
    float max=0;
    for(int i=0;i<weights.length;i++) {
      int o=i*16;float x=source[o]*scale,y=source[o+1]*scale,z=source[o+2]*scale;
      float nx=source[o+4],ny=source[o+5],nz=source[o+6];
      float px=0,py=0,pz=0,rx=0,ry=0,rz=0;
      for(int p=0;p<17;p++) {
        float w=weights[i][p];if(w==0)continue;var m=linears[p];var n=normalMatrices[p];var t=translations[p];
        px+=w*(m.m00()*x+m.m10()*y+m.m20()*z+t[0]);
        py+=w*(m.m01()*x+m.m11()*y+m.m21()*z+t[1]);
        pz+=w*(m.m02()*x+m.m12()*y+m.m22()*z+t[2]);
        rx+=w*(n.m00()*nx+n.m10()*ny+n.m20()*nz);
        ry+=w*(n.m01()*nx+n.m11()*ny+n.m21()*nz);
        rz+=w*(n.m02()*nx+n.m12()*ny+n.m22()*nz);
        if(gripAmounts[p]>0) {
          float amount=w*gripAmounts[p]*(1-smooth(source[o+1],wristFadeLo,wristFadeHi));
          var g=gripLinears[p];var gt=gripTranslations[p];
          px+=amount*((g.m00()-m.m00())*x+(g.m10()-m.m10())*y+(g.m20()-m.m20())*z+gt[0]-t[0]);
          py+=amount*((g.m01()-m.m01())*x+(g.m11()-m.m11())*y+(g.m21()-m.m21())*z+gt[1]-t[1]);
          pz+=amount*((g.m02()-m.m02())*x+(g.m12()-m.m12())*y+(g.m22()-m.m22())*z+gt[2]-t[2]);
          // Both hand transforms are rotations. Preserve the existing normalized
          // blend convention while fading into the unchanged wrist/forearm.
          rx+=amount*((g.m00()-n.m00())*nx+(g.m10()-n.m10())*ny+(g.m20()-n.m20())*nz);
          ry+=amount*((g.m01()-n.m01())*nx+(g.m11()-n.m11())*ny+(g.m21()-n.m21())*nz);
          rz+=amount*((g.m02()-n.m02())*nx+(g.m12()-n.m12())*ny+(g.m22()-n.m22())*nz);
        }
      }
      max=Math.max(max,Math.abs(px-output[o])+Math.abs(py-output[o+1])+Math.abs(pz-output[o+2]));
      output[o]=px;output[o+1]=py;output[o+2]=pz;
      float len=(float)Math.sqrt(rx*rx+ry*ry+rz*rz);if(len>0){output[o+4]=rx/len;output[o+5]=ry/len;output[o+6]=rz/len;}
    }
    maxDisplacement=max;
  }
}
