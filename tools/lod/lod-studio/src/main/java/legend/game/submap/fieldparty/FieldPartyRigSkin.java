package legend.game.submap.fieldparty;

import com.google.gson.*;
import legend.core.gte.MV;
import legend.game.types.Model124;
import org.joml.Matrix3f;
import org.joml.Vector3f;
import java.nio.*;
import java.nio.file.*;
import java.io.IOException;

/** Keep the supplied skeleton and weights. Native rotations suggest motion; source bone lengths remain fixed. */
public final class FieldPartyRigSkin {
  private final float[] source,weights;
  private final int[] influences,drivers,parents,order;
  private final Vector3f[] pivots,positions;
  private final Matrix3f[] bases,mappings;
  private final float[][] affines,normals;
  private final Vector3f rootTarget,hipsReference;
  private final int count,joints;
  private final int nativeParts;
  private final float scale;
  public float maxBoneLengthError;
  private String[] names=new String[0];
  private Matrix3f[] gripRel,poseRel;private boolean poseActive;
  /** Optional idle foot plant (bind "foot_plant"): while on and the feet are near the reference ground level, the whole pose is shifted so the foot centroid (x,z) and lowest foot (y) stay at the reference; removes root sway that makes idle look suspended. */private int[] plantJoints;private final Vector3f plantReference=new Vector3f();private float plantRange=6f;private boolean plantOn;public void setPlant(boolean on){plantOn=on;}private int hipsPart=8;private int[] limitJoint=new int[0],limitReference=new int[0];private float[] limitCap=new float[0];
  private static Vector3f vector(JsonArray a){return new Vector3f(a.get(0).getAsFloat(),a.get(1).getAsFloat(),a.get(2).getAsFloat());}
  public FieldPartyRigSkin(float[] vertices,Path assets,String expectedSource)throws IOException {
    source=vertices.clone();count=source.length/16;
    var b=JsonParser.parseString(Files.readString(assets.resolve("bind.json"))).getAsJsonObject();
    if(b.get("version").getAsInt()!=3||!"source_rig_preserve_lengths".equals(b.get("mode").getAsString())||!expectedSource.equals(b.get("source_sha256").getAsString()))throw new IOException("Wrong source rig contract");
    joints=b.getAsJsonArray("parents").size();if(joints<40||joints>80)throw new IOException("Unverified rig joint count");
    nativeParts=b.has("native_parts")?b.get("native_parts").getAsInt():0;
    if(nativeParts<0||nativeParts>32)throw new IOException("Invalid native part count");
    if(b.has("joint_names")){var nm=b.getAsJsonArray("joint_names");names=new String[nm.size()];for(int j=0;j<names.length;j++)names[j]=nm.get(j).getAsString();}
    scale=b.get("scale").getAsFloat();if(!Float.isFinite(scale)||scale<=0)throw new IOException("Invalid uniform scale");
    rootTarget=vector(b.getAsJsonArray("root_target"));hipsReference=vector(b.getAsJsonArray("native_hips_reference"));
    if(!rootTarget.isFinite()||!hipsReference.isFinite())throw new IOException("Invalid source root");
    drivers=new int[joints];parents=new int[joints];order=new int[joints];pivots=new Vector3f[joints];positions=new Vector3f[joints];bases=new Matrix3f[joints];mappings=new Matrix3f[joints];affines=new float[joints][12];normals=new float[joints][9];
    int roots=0;
    for(int j=0;j<joints;j++){
      drivers[j]=b.getAsJsonArray("native_drivers").get(j).getAsInt();parents[j]=b.getAsJsonArray("parents").get(j).getAsInt();
      if(drivers[j]<0||drivers[j]>=(nativeParts==0?32:nativeParts)||parents[j]<-1||parents[j]>=joints||parents[j]==j)throw new IOException("Invalid source-rig hierarchy/driver");
      if(parents[j]<0)roots++;
      pivots[j]=vector(b.getAsJsonArray("source_pivots").get(j).getAsJsonArray());positions[j]=new Vector3f();bases[j]=new Matrix3f();mappings[j]=new Matrix3f();
      var values=b.getAsJsonArray("rotation_bases").get(j).getAsJsonArray();for(int r=0;r<3;r++)for(int c=0;c<3;c++)bases[j].set(c,r,values.get(r).getAsJsonArray().get(c).getAsFloat());
      if(!pivots[j].isFinite()||!bases[j].isFinite()||Math.abs(bases[j].determinant()-1)>1e-4)throw new IOException("Invalid rigid calibration");
    }
    if(roots!=1)throw new IOException("Expected one source hips root");
    if(b.has("hips_part"))hipsPart=b.get("hips_part").getAsInt();
    if(b.has("foot_plant")){var fp=b.getAsJsonObject("foot_plant");var pj=fp.getAsJsonArray("joints");plantJoints=new int[pj.size()];for(int i=0;i<plantJoints.length;i++){plantJoints[i]=pj.get(i).getAsInt();if(plantJoints[i]<0||plantJoints[i]>=joints)throw new IOException("Invalid foot plant joint");}plantReference.set(vector(fp.getAsJsonArray("reference")));if(!plantReference.isFinite())throw new IOException("Invalid foot plant reference");if(fp.has("range"))plantRange=fp.get("range").getAsFloat();}
    if(b.has("joint_limits")){var list=b.getAsJsonArray("joint_limits");limitJoint=new int[list.size()];limitReference=new int[list.size()];limitCap=new float[list.size()];
      for(int i=0;i<list.size();i++){var o=list.get(i).getAsJsonObject();limitJoint[i]=o.get("joint").getAsInt();limitReference[i]=o.get("reference").getAsInt();limitCap[i]=(float)Math.toRadians(o.get("max_degrees").getAsDouble());
        if(limitJoint[i]<0||limitJoint[i]>=joints||limitReference[i]<0||limitReference[i]>=joints||limitCap[i]<0)throw new IOException("Invalid joint limit");}}
    var visited=new boolean[joints];int next=0;
    while(next<joints){boolean progress=false;for(int j=0;j<joints;j++)if(!visited[j]&&(parents[j]<0||visited[parents[j]])){order[next++]=j;visited[j]=true;progress=true;}if(!progress)throw new IOException("Cyclic source rig");}
    var data=ByteBuffer.wrap(Files.readAllBytes(assets.resolve("native-weights.bin"))).order(ByteOrder.LITTLE_ENDIAN);
    if(data.remaining()!=20L+count*32L||data.getInt()!=0x52574754||data.getInt()!=1||data.getInt()!=count||data.getInt()!=4||data.getInt()!=joints)throw new IOException("Invalid source rig weights");
    influences=new int[count*4];weights=new float[count*4];
    for(int i=0;i<influences.length;i++){influences[i]=data.getInt();if(influences[i]<0||influences[i]>=joints)throw new IOException("Joint index outside rig");}
    for(int i=0;i<count;i++){float sum=0;for(int k=0;k<4;k++){float w=data.getFloat();if(!Float.isFinite(w)||w<0)throw new IOException("Invalid source weight");weights[i*4+k]=w;sum+=w;}if(Math.abs(sum-1)>1e-6)throw new IOException("Unnormalized source weights");}
  }
  public int joints(){return joints;}
  /** Static grip pose: curls the four fingers of one hand about the knuckle line, segment 1..3 by curlDegrees[0..2] (relative to the parent segment). Axis and direction come from the
   *  rest skeleton: knuckle line = Index1 -> Pinky1, curl toward the palm (rest pose assumed palms down). */
  public void setGrip(String hand,String[] fingers,float[] curlDegrees){setGrips(new String[]{hand},fingers,curlDegrees);}
  /** Same static grip pose for several hands at once (e.g. both fists of a bare-handed fighter); replaces any previous grip pose. */
  public void setGrips(String[] hands,String[] fingers,float[] curlDegrees){
    var rel=new Matrix3f[joints];
    for(String hand:hands){
      int i1=jointIndex(hand+"Index1"),i2=jointIndex(hand+"Index2"),p1=jointIndex(hand+"Pinky1");
      if(i1<0||i2<0||p1<0)throw new IllegalArgumentException("Grip joints not in the rig: "+hand);
      var d=new Vector3f(pivots[i2]).sub(pivots[i1]).normalize();
      var k=new Vector3f(pivots[p1]).sub(pivots[i1]);k.sub(new Vector3f(d).mul(k.dot(d))).normalize();
      var n=new Vector3f(d).cross(k).normalize();if(n.y>0)n.negate();
      var axis=new Vector3f(k);if(new Vector3f(axis).cross(d).dot(n)<0)axis.negate();
      for(var finger:fingers)for(int s=1;s<=3;s++){int j=jointIndex(hand+finger+s);if(j<0)throw new IllegalArgumentException("Grip finger joint missing: "+hand+finger+s);
        rel[j]=new Matrix3f().rotation((float)Math.toRadians(curlDegrees[s-1]),axis.x,axis.y,axis.z);}
    }
    gripRel=rel;
  }
  /** Optional arm pose while a prop is carried: joint rotated relative to its parent about a rest-frame axis (replaces the native rotation of that joint while active). */
  public void setPose(String joint,float[] axis,float degrees){
    int j=jointIndex(joint);if(j<0)throw new IllegalArgumentException("Pose joint not in the rig: "+joint);
    if(poseRel==null)poseRel=new Matrix3f[joints];
    var a=new Vector3f(axis[0],axis[1],axis[2]).normalize();poseRel[j]=new Matrix3f().rotation((float)Math.toRadians(degrees),a.x,a.y,a.z);
  }
  public void setPoseActive(boolean active){poseActive=active;}
  private Reach reach;
  /** Per-joint extra rotations (native model frame, null entries = none) computed from the first pose pass. Each rotation turns the joint and its whole subtree rigidly about that joint's own pivot, after the native-driven rotation (additive, never replacing it). */
  public interface Reach{Matrix3f[] solve(FieldPartyRigSkin rig,Model124 model);}
  public void setReach(Reach r){reach=r;}
  private boolean inSubtree(int j,int root){for(int k=j;k>=0;k=parents[k])if(k==root)return true;return false;}
  /** Joint index by source-rig name (e.g. "RightHand"), or -1. */
  public int jointIndex(String name){for(int j=0;j<names.length;j++)if(names[j].equals(name))return j;return -1;}
  /** World transform of a joint after the latest apply(): root * affine, for rigid props expressed in the joint's source-rest space. */
  public void jointWorld(int j,MV root,MV out){
    var a=affines[j];var lin=new Matrix3f();for(int r=0;r<3;r++)for(int c=0;c<3;c++)lin.set(c,r,a[r*4+c]);
    out.set(new Matrix3f(root).mul(lin));
    out.transfer.set(root.transform(new Vector3f(a[3],a[7],a[11]))).add(root.transfer);
  }
  /** Skins with a prepared native-frame palette (21 floats per joint: 3x4 affine row-major, then 3x3 normal matrix) sharing this rig's weights. */
  public void applyPalette(float[] p,int base,float[] output){
    if(output.length!=source.length)throw new IllegalArgumentException("Wrong output");
    for(int i=0;i<count;i++){
      int o=i*16;float x=source[o],y=source[o+1],z=source[o+2],nx=source[o+4],ny=source[o+5],nz=source[o+6];float px=0,py=0,pz=0,vx=0,vy=0,vz=0;
      for(int k=0;k<4;k++){float w=weights[i*4+k];if(w==0)continue;int a=base+influences[i*4+k]*21;
        px+=w*(p[a]*x+p[a+1]*y+p[a+2]*z+p[a+3]);py+=w*(p[a+4]*x+p[a+5]*y+p[a+6]*z+p[a+7]);pz+=w*(p[a+8]*x+p[a+9]*y+p[a+10]*z+p[a+11]);
        vx+=w*(p[a+12]*nx+p[a+13]*ny+p[a+14]*nz);vy+=w*(p[a+15]*nx+p[a+16]*ny+p[a+17]*nz);vz+=w*(p[a+18]*nx+p[a+19]*ny+p[a+20]*nz);}
      float length=(float)Math.sqrt(vx*vx+vy*vy+vz*vz);if(!Float.isFinite(px)||!Float.isFinite(py)||!Float.isFinite(pz)||!Float.isFinite(length)||length<1e-9)throw new IllegalArgumentException("Invalid skinned turn palette");
      output[o]=px;output[o+1]=py;output[o+2]=pz;output[o+4]=vx/length;output[o+5]=vy/length;output[o+6]=vz/length;
    }
  }
  public void apply(Model124 model,float[] output){
    int parts=model.modelParts_00.length;
    boolean knownLayout=nativeParts==0?(parts==15||parts==16||parts==17||parts==18||parts==22||parts==23||parts==25||parts==27):parts==nativeParts;
    if(!knownLayout||output.length!=source.length)throw new IllegalArgumentException("Wrong native layout/output");
    solvePose(model,null);
    if(reach!=null){var extra=reach.solve(this,model);if(extra!=null)solvePose(model,extra);}
    for(int i=0;i<count;i++){
      int o=i*16;float x=source[o],y=source[o+1],z=source[o+2],nx=source[o+4],ny=source[o+5],nz=source[o+6];float px=0,py=0,pz=0,vx=0,vy=0,vz=0;
      for(int k=0;k<4;k++){int j=influences[i*4+k];float w=weights[i*4+k];if(w==0)continue;var a=affines[j];var n=normals[j];px+=w*(a[0]*x+a[1]*y+a[2]*z+a[3]);py+=w*(a[4]*x+a[5]*y+a[6]*z+a[7]);pz+=w*(a[8]*x+a[9]*y+a[10]*z+a[11]);vx+=w*(n[0]*nx+n[1]*ny+n[2]*nz);vy+=w*(n[3]*nx+n[4]*ny+n[5]*nz);vz+=w*(n[6]*nx+n[7]*ny+n[8]*nz);}
      float length=(float)Math.sqrt(vx*vx+vy*vy+vz*vz);if(!Float.isFinite(px)||!Float.isFinite(py)||!Float.isFinite(pz)||!Float.isFinite(length)||length<1e-9)throw new IllegalArgumentException("Invalid skinned source rig");
      output[o]=px;output[o+1]=py;output[o+2]=pz;output[o+4]=vx/length;output[o+5]=vy/length;output[o+6]=vz/length;
    }
  }
  private void solvePose(Model124 model,Matrix3f[] dyn){
    maxBoneLengthError=0;
    for(int j=0;j<joints;j++)mappings[j].set(model.modelParts_00[drivers[j]].coord2_04.coord).mul(bases[j]);
    for(int i=0;i<limitJoint.length;i++){ // cap rotation of a joint away from its reference (wrist flexion), mirrors prepare_lavitz_rig.palette
      var reference=mappings[limitReference[i]];var rel=new Matrix3f(reference).transpose().mul(mappings[limitJoint[i]]);
      float angle=(float)Math.acos(Math.max(-1,Math.min(1,(rel.m00()+rel.m11()+rel.m22()-1)/2)));
      if(angle>limitCap[i]){var axis=new org.joml.AxisAngle4f().set(rel);mappings[limitJoint[i]].set(reference).mul(new Matrix3f().rotation(new org.joml.AxisAngle4f(limitCap[i],axis.x,axis.y,axis.z)));}
    }
    if(dyn!=null)for(int j:order)if(dyn[j]!=null)for(int k=0;k<joints;k++)if(inSubtree(k,j))mappings[k].set(new Matrix3f(dyn[j]).mul(mappings[k]));
    for(int j:order){
      int parent=parents[j];
      if(poseActive&&poseRel!=null&&poseRel[j]!=null&&parent>=0)mappings[j].set(mappings[parent]).mul(poseRel[j]);
      if(gripRel!=null&&gripRel[j]!=null&&parent>=0)mappings[j].set(mappings[parent]).mul(gripRel[j]);
      if(parent<0)positions[j].set(model.modelParts_00[hipsPart].coord2_04.coord.transfer).sub(hipsReference).add(rootTarget);
      else {
        var delta=new Vector3f(pivots[j]).sub(pivots[parent]);float expected=delta.length()*scale;
        mappings[parent].transform(delta).mul(scale);positions[j].set(positions[parent]).add(delta);
        maxBoneLengthError=Math.max(maxBoneLengthError,Math.abs(delta.length()-expected));
      }
      var linear=new Matrix3f(mappings[j]).scale(scale);if(!linear.isFinite()||linear.determinant()<=0)throw new IllegalArgumentException("Invalid rigid source pose");
      var origin=linear.transform(new Vector3f(pivots[j])).negate().add(positions[j]);var normal=new Matrix3f(linear).invert().transpose();
      for(int r=0;r<3;r++){for(int c=0;c<3;c++){affines[j][r*4+c]=linear.get(c,r);normals[j][r*3+c]=normal.get(c,r);}affines[j][r*4+3]=origin.get(r);}
    }
    if(plantOn&&plantJoints!=null){float cx=0,cz=0,low=-Float.MAX_VALUE;for(int j:plantJoints){cx+=positions[j].x;cz+=positions[j].z;low=Math.max(low,positions[j].y);}cx/=plantJoints.length;cz/=plantJoints.length;
      if(Math.abs(low-plantReference.y)<=plantRange){float dx=plantReference.x-cx,dy=plantReference.y-low,dz=plantReference.z-cz;for(int j=0;j<joints;j++){affines[j][3]+=dx;affines[j][7]+=dy;affines[j][11]+=dz;}}}
  }
}
