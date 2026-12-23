package legend.game.submap.dartfield;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import legend.game.submap.fieldparty.ArmPose;
import legend.game.submap.fieldparty.PoseCorrections;
import legend.game.types.Model124;
import org.joml.Matrix3f;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

/** Dart field-only native-frame skin; immutable source input and per-instance pose arrays. */
public final class DartFieldSkin {
  public static final String SOURCE_SHA="8e8c8e0381fbf64b5e1ed60ad46a794f03f4aa82340e4b38a3a8eb8b61080942";
  private final float[] source,weights;
  private final int nativeParts,count;
  private final float scale;
  private final String calibrationFingerprint;
  private final int[] drivers=new int[15],children=new int[15],childRoles=new int[15];
  private final Vector3f[] pivots=new Vector3f[15],offsets=new Vector3f[15],endpoints=new Vector3f[15];
  private final Matrix3f[] base=new Matrix3f[15],linears=new Matrix3f[15],normalMatrices=new Matrix3f[15];
  private final Vector3f[] translations=new Vector3f[15];
  private final float[][] affines=new float[15][12],normals=new float[15][9];
  public float maxEndpointError;
  /** Optional battle animation correction / live preview hook (default null: zero effect on production or field Dart). */
  @FunctionalInterface
  public interface PoseOverride {
    void apply(Model124 model, DartFieldSkin skin, Matrix3f[] linears, Vector3f[] translations);
  }
  private PoseOverride poseOverride;
  private final Vector3f lastHipsTrans=new Vector3f();
  /** Rigid motion (x' = rot x + shift, model frame) that the HD Pose Editor's arm correction applied to a hand role this frame; rigid props held by that hand (the HD sword) follow it. */
  public record HandDelta(Matrix3f rot,Vector3f shift) { }
  private final HandDelta[] handDeltas=new HandDelta[15];
  private static final java.util.Set<String> LOGGED=java.util.concurrent.ConcurrentHashMap.newKeySet();
  private String poseSpec="dart",poseSha="";
  private static final Vector3f FRONT=new Vector3f(0,0,-1),UP=new Vector3f(0,-1,0); // native model frame: -Z forward, -Y up (character's left is +X)
  /** Identity the live pose corrections are keyed to (spec name and the native sha of the model in the scene). */
  public void setPoseIdentity(String spec,String sha){poseSpec=spec;poseSha=sha;}
  public void setPoseOverride(PoseOverride override){this.poseOverride=override;}
  public String calibrationFingerprint(){return this.calibrationFingerprint;}
  public float scale(){return this.scale;}
  public int driverOf(int role){return this.drivers[role];}
  public Vector3f pivotOf(int role){return new Vector3f(this.pivots[role]);}
  public Matrix3f roleLinear(int role){return new Matrix3f(this.linears[role]);}
  public Vector3f roleTranslation(int role){return new Vector3f(this.translations[role]);}
  /** Native hips displacement from the bind rest reference (model frame), used for battle visual root offsets and live capture. */
  public Vector3f nativeHipsDelta(Model124 model){
    int hp=this.drivers[8];
    Vector3f t=this.primed&&hp<this.smoothT.length/3?smoothed(hp):new Vector3f(model.modelParts_00[hp].coord2_04.coord.transfer);
    return t.sub(this.pivots[8].x*this.scale,-this.pivots[8].y*this.scale,-this.pivots[8].z*this.scale);
  }
  public Vector3f lastHipsDelta(){
    return new Vector3f(this.lastHipsTrans).sub(this.pivots[8].x*this.scale,-this.pivots[8].y*this.scale,-this.pivots[8].z*this.scale);
  }
  /** World transform of a role's posed affine (maps source-rest metres to world space), matching FieldPartyRigSkin.jointWorld. */
  public void roleWorld(int role,legend.core.gte.MV root,legend.core.gte.MV out){
    Matrix3f lin=this.linears[role];
    Vector3f origin=lin.transform(new Vector3f(this.pivots[role])).negate().add(this.translations[role]);
    out.set(root).mul(lin);
    out.transfer.set(root.transform(origin)).add(root.transfer);
  }
  /** The correction applied this frame to the hand role driven by the given native part, or null. */
  public HandDelta deltaForPart(int part){for(int role=0;role<15;role++)if(drivers[role]==part)return handDeltas[role];return null;}

  private static Vector3f vector(JsonObject j,String key,int index) {
    var a=j.getAsJsonArray(key).get(index).getAsJsonArray();
    return new Vector3f(a.get(0).getAsFloat(),a.get(1).getAsFloat(),a.get(2).getAsFloat());
  }
  public DartFieldSkin(float[] vertices,Path assets) throws IOException {
    source=vertices.clone();count=vertices.length/16;
    this.calibrationFingerprint=legend.game.combat.hd.BattleCalibrationFingerprint.of(assets);
    var bind=JsonParser.parseString(Files.readString(assets.resolve("bind.json"))).getAsJsonObject();
    if(!SOURCE_SHA.equals(bind.get("source_sha256").getAsString())||bind.get("version").getAsInt()!=2)throw new IOException("Wrong Dart field bind source/version");
    scale=bind.has("scale")?bind.get("scale").getAsFloat():1334.3347449838207f;
    nativeParts=bind.get("native_parts").getAsInt();
    if(nativeParts!=15&&nativeParts!=16&&nativeParts!=17)throw new IOException("Wrong Dart field variant");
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

  /** Native part translations move in whole units: the PS1 renderer hides a one-unit hop, but at HD it reads as a flick (Dart's right hand in the wait idle
   *  hops 1 unit every loop). Dead-band filter: a part translation only moves once it is more than DEAD_BAND units from the held value, then follows at
   *  that distance, so hops of up to one unit vanish and real motion passes with at most DEAD_BAND units of lag (-Ddartfield.translationDeadBand; default 1.01, 0 = off). */
  private static final float DEAD_BAND=Float.parseFloat(System.getProperty("dartfield.translationDeadBand","1.01"));
  private float[] prevT,smoothT;private boolean primed;
  private void smoothTranslations(Model124 model){
    int n=model.modelParts_00.length;if(prevT==null||prevT.length!=n*3){prevT=new float[n*3];smoothT=new float[n*3];primed=false;}
    for(int p=0;p<n;p++){
      var t=model.modelParts_00[p].coord2_04.coord.transfer;float[] cur={t.x,t.y,t.z};
      for(int k=0;k<3;k++){float v=cur[k];if(primed&&DEAD_BAND>0f){float d=v-prevT[p*3+k];v=prevT[p*3+k]+(d-Math.max(-DEAD_BAND,Math.min(DEAD_BAND,d)));}smoothT[p*3+k]=v;}
    }
    System.arraycopy(smoothT,0,prevT,0,n*3);primed=true;
  }
  private Vector3f smoothed(int part){return new Vector3f(smoothT[part*3],smoothT[part*3+1],smoothT[part*3+2]);}

  /** Rotates a role about a model-frame pivot (its linear part and its joint position). */
  private void rotateRole(int role,Matrix3f r,Vector3f pivot){
    linears[role].set(new Matrix3f(r).mul(linears[role]));
    var t=translations[role];t.set(pivot).add(r.transform(new Vector3f(t).sub(pivot)));
  }
  /** HD Pose Editor hook: additive anatomical arm corrections (shoulder, elbow, wrist per arm) for the listed native animations, applied to the native-driven pose before skinning.
   *  Roles: 11/12 upper arms, 0/1 forearms, 5/6 hands; each role's posed translation is its joint position. The character's left is the +X side of the native frame. */
  private void applyArmCorrections(int animation){
    java.util.Arrays.fill(handDeltas,null);
    if(!PoseCorrections.active())return;
    if(PoseCorrections.path()!=null&&poseSpec.equals(System.getProperty("fieldparty.poseEditorSpec","lavitz112"))){PoseCorrections.liveAnimation=animation;PoseCorrections.liveSpec=poseSpec;PoseCorrections.liveLowered=false;}
    var snap=PoseCorrections.find(poseSpec,poseSha,animation);
    if(snap==null||(snap.left().isZero()&&snap.right().isZero()))return;
    if(LOGGED.add(poseSpec+":"+animation))org.apache.logging.log4j.LogManager.getLogger(DartFieldSkin.class).info("PoseCorrections applied to {} native animation {} (pose {})",poseSpec,animation,snap.pose());
    int[][] arms={{11,0,5},{12,1,6}};int left=translations[11].x>=translations[12].x?0:1;
    for(int side=0;side<2;side++){
      var a=side==0?snap.left():snap.right();if(a.isZero())continue;
      int[] r=arms[side==0?left:1-left],o=arms[side==0?1-left:left];
      var s=new Vector3f(translations[r[0]]);var e=new Vector3f(translations[r[1]]);var w=new Vector3f(translations[r[2]]);
      var outward=new Vector3f(s).sub(translations[o[0]]);if(outward.lengthSquared()<1e-8f)continue;outward.normalize();
      var m=ArmPose.solve(s,e,w,outward,FRONT,UP,a);
      var oldHand=new Vector3f(translations[r[2]]);
      rotateRole(r[0],m[0],s);rotateRole(r[1],m[0],s);rotateRole(r[2],m[0],s);
      var e2=new Vector3f(translations[r[1]]);
      rotateRole(r[1],m[1],e2);rotateRole(r[2],m[1],e2);
      var w2=new Vector3f(translations[r[2]]);
      rotateRole(r[2],m[2],w2);
      var total=new Matrix3f(m[2]).mul(m[1]).mul(m[0]);
      handDeltas[r[2]]=new HandDelta(total,new Vector3f(translations[r[2]]).sub(total.transform(new Vector3f(oldHand))));
    }
  }
  public void apply(Model124 model,float[] output) {apply(model,output,-1);}
  public void apply(Model124 model,float[] output,int animation) {
    if(model.modelParts_00.length!=nativeParts||output.length!=source.length)throw new IllegalArgumentException("Wrong native layout/output");
    smoothTranslations(model);
    maxEndpointError=0;
    for(int role=0;role<15;role++) {
      var coord=model.modelParts_00[drivers[role]].coord2_04.coord;
      var linear=linears[role].set(coord).mul(base[role]);
      var translation=coord.transform(new Vector3f(offsets[role])).add(smoothed(drivers[role]));translations[role].set(translation);
      if(children[role]>=0) {
        var d=endpoints[role];
        var child=model.modelParts_00[children[role]].coord2_04.coord; var desired=child.transform(new Vector3f(offsets[childRoles[role]])).add(smoothed(children[role])).sub(translation);
        var delta=new Vector3f(desired).sub(linear.transform(new Vector3f(d))).div(d.lengthSquared());
        for(int r=0;r<3;r++)for(int c=0;c<3;c++)linear.set(c,r,linear.get(c,r)+delta.get(r)*d.get(c));
        maxEndpointError=Math.max(maxEndpointError,linear.transform(new Vector3f(d)).distance(desired));
      }
    }
    applyArmCorrections(animation);
    if(this.poseOverride!=null){this.poseOverride.apply(model,this,this.linears,this.translations);}
    this.lastHipsTrans.set(this.translations[8]);
    for(int role=0;role<15;role++) {
      var linear=linears[role];var translation=translations[role];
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
