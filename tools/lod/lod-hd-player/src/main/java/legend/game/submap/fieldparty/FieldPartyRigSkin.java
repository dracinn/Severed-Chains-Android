package legend.game.submap.fieldparty;

import com.google.gson.*;
import legend.core.gte.MV;
import legend.game.combat.hd.BattleCalibrationFingerprint;
import legend.game.types.Model124;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import java.nio.*;
import java.nio.charset.StandardCharsets;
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
  private int nativeParts;
  private final float scale;
  private final float restMinYStudio;
  private final int rootJoint;
  private final String calibrationFingerprint;
  private final boolean importedCalibration;
  public float maxBoneLengthError;
  private boolean studioShiftActive, studioGround;
  private float studioShiftX, studioShiftY, studioShiftZ;
  private String[] names=new String[0];
  private Matrix3f[] gripRel,poseRel;private boolean poseActive;
  /** Optional idle foot plant (bind "foot_plant"): while on and the feet are near the reference ground level, the whole pose is shifted so the foot centroid (x,z) and lowest foot (y) stay at the reference; removes root sway that makes idle look suspended. */private int[] plantJoints;private final Vector3f plantReference=new Vector3f();private float plantRange=6f;private boolean plantOn;public void setPlant(boolean on){plantOn=on;}
  private boolean captureFeet; private int heldAnimation=-1;
  /** Idle foot hold for a rig whose bind has no authored foot_plant: while the actor stands, its feet stay where the first standing pose put them, so native root sway does not move the body.
   *  The hold is taken again after the actor moves or changes animation. */
  public void holdIdleFeet(boolean standing,int animation){
    if(plantJoints==null){
      var found=new java.util.ArrayList<Integer>();
      for(String name:new String[]{"LeftFoot","LeftToe_End","RightFoot","RightToe_End"}){int j=jointIndex(name);if(j>=0)found.add(j);}
      if(found.size()!=4)return;
      plantJoints=found.stream().mapToInt(Integer::intValue).toArray();
    }
    standing&=animation!=1&&animation!=2; // a scripted walk or run can report no movement; the feet must not be held then
    if(standing&&(!plantOn||animation!=heldAnimation)){captureFeet=true;heldAnimation=animation;}
    plantOn=standing;
  }
  void setStudioRootShift(float dxMeters,float dyMeters,float dzMeters,boolean ground){studioShiftActive=true;studioShiftX=dxMeters;studioShiftY=dyMeters;studioShiftZ=dzMeters;studioGround=ground;}
  void clearStudioRootShift(){studioShiftActive=false;studioGround=false;studioShiftX=studioShiftY=studioShiftZ=0f;}
  Vector3f studioOriginInModel(){return new Vector3f(rootTarget.x-pivots[rootJoint].x*scale,rootTarget.y+pivots[rootJoint].y*scale,rootTarget.z+pivots[rootJoint].z*scale);}
/** Position of the Pose Studio scene origin in the model frame (public form of the origin used by field WORLD weapons). Studio scene space is where the body is drawn at forward kinematics PLUS the clip's root offset (the exporter's root offset is the native hips displacement), so authored weapon positions need no extra hips term: engine model point = origin + flip(scene point) * scale. */  public Vector3f studioSceneOrigin(){return studioOriginInModel();}
  private int hipsPart=8;private int[] limitJoint=new int[0],limitReference=new int[0];private float[] limitCap=new float[0];
  private static Vector3f vector(JsonArray a){return new Vector3f(a.get(0).getAsFloat(),a.get(1).getAsFloat(),a.get(2).getAsFloat());}
  /**
   * Re-indexes the calibrated drivers for a native model of the same rig that carries extra parts (Dart's ax form).
   * {@code map[calibratedPart]} is the part index on the live model; the calibration itself is unchanged.
   */
  public void remapNativeParts(final int[] map, final int liveParts) {
    if(map.length != this.nativeParts || liveParts < map.length || liveParts > 32) throw new IllegalArgumentException("Invalid native part remap");
    for(final int part : map) if(part < 0 || part >= liveParts) throw new IllegalArgumentException("Native part remap outside the model");
    for(int j = 0; j < this.joints; j++) this.drivers[j] = map[this.drivers[j]];
    this.hipsPart = map[this.hipsPart];
    this.nativeParts = liveParts;
  }
  public FieldPartyRigSkin(float[] vertices,Path assets,String expectedSource)throws IOException {
    this(vertices, assets, expectedSource, null);
  }

  /** Per-actor palette for a verified, in-memory NPC bind. Geometry and weights are shared read-only. */
  public FieldPartyRigSkin(final float[] vertices, final legend.game.posestudio.StudioCharacterGlb.Model mesh,
                           final legend.game.posestudio.StudioCharacterMapper.Mapping mapping,
                           final legend.game.npc.NpcAnalysisProfile profile, final Matrix3f[] rotationBases,
                           final float uniformScale, final Vector3f reference, final Vector3f target) throws IOException {
    source = vertices;
    count = mesh.vertexCount;
    influences = mesh.joints;
    weights = mesh.weights;
    joints = mesh.jointCount;
    nativeParts = profile.partCount();
    hipsPart = profile.drivers().get("Hips");
    scale = uniformScale;
    hipsReference = new Vector3f(reference);
    rootTarget = new Vector3f(target);
    rootJoint = mapping.anchors[legend.game.posestudio.StudioCharacterMapper.HIPS];
    restMinYStudio = mesh.boundsMin[1];
    calibrationFingerprint = "";
    importedCalibration = false;
    if(!mapping.accepted() || joints != profile.jointDrivers().size() || joints != rotationBases.length
      || vertices.length != count * 16 || !Float.isFinite(scale) || scale <= 0
      || !reference.isFinite() || !target.isFinite()) throw new IOException("Invalid NPC skin inputs");
    parents = mapping.parents.clone();
    names = mesh.jointNames.clone();
    drivers = profile.jointDrivers().stream().mapToInt(Integer::intValue).toArray();
    order = new int[joints];
    pivots = new Vector3f[joints];
    positions = new Vector3f[joints];
    mappings = new Matrix3f[joints];
    bases = rotationBases;
    affines = new float[joints][12];
    normals = new float[joints][9];
    for(int j = 0; j < joints; j++) {
      final double[] p = mesh.pivots[j];
      pivots[j] = new Vector3f((float)p[0], (float)p[1], (float)p[2]);
      positions[j] = new Vector3f();
      mappings[j] = new Matrix3f();
      if(!pivots[j].isFinite() || !bases[j].isFinite() || Math.abs(bases[j].determinant() - 1) > 1e-4f
        || (parents[j] < 0) != (j == rootJoint) || parents[j] >= joints) throw new IOException("Invalid NPC joint basis or parent");
    }
    sortParents();
  }

  public FieldPartyRigSkin(final float[] vertices, final Path assets, final String expectedSource, final String meshSha) throws IOException {
    source=vertices.clone();count=source.length/16;
    final byte[] bindBytes = Files.readAllBytes(assets.resolve("bind.json"));
    var b=JsonParser.parseString(new String(bindBytes, StandardCharsets.UTF_8)).getAsJsonObject();
    if(b.get("version").getAsInt()!=3||!"source_rig_preserve_lengths".equals(b.get("mode").getAsString())||!expectedSource.equals(b.get("source_sha256").getAsString()))throw new IOException("Wrong source rig contract");
    joints=b.getAsJsonArray("parents").size();if(joints<40||joints>80)throw new IOException("Unverified rig joint count");
    nativeParts=b.has("native_parts")?b.get("native_parts").getAsInt():0;
    if(nativeParts<0||nativeParts>32)throw new IOException("Invalid native part count");
    if(b.has("joint_names")){var nm=b.getAsJsonArray("joint_names");names=new String[nm.size()];for(int j=0;j<names.length;j++)names[j]=nm.get(j).getAsString();}
    scale=b.get("scale").getAsFloat();if(!Float.isFinite(scale)||scale<=0)throw new IOException("Invalid uniform scale");
    rootTarget=vector(b.getAsJsonArray("root_target"));hipsReference=vector(b.getAsJsonArray("native_hips_reference"));
    if(!rootTarget.isFinite()||!hipsReference.isFinite())throw new IOException("Invalid source root");
    drivers=new int[joints];parents=new int[joints];order=new int[joints];pivots=new Vector3f[joints];positions=new Vector3f[joints];bases=new Matrix3f[joints];mappings=new Matrix3f[joints];affines=new float[joints][12];normals=new float[joints][9];
    int roots=0;int rootIdx=0;
    for(int j=0;j<joints;j++){
      drivers[j]=b.getAsJsonArray("native_drivers").get(j).getAsInt();parents[j]=b.getAsJsonArray("parents").get(j).getAsInt();
      if(drivers[j]<0||drivers[j]>=(nativeParts==0?32:nativeParts)||parents[j]<-1||parents[j]>=joints||parents[j]==j)throw new IOException("Invalid source-rig hierarchy/driver");
      if(parents[j]<0){roots++;rootIdx=j;}
      pivots[j]=vector(b.getAsJsonArray("source_pivots").get(j).getAsJsonArray());positions[j]=new Vector3f();bases[j]=new Matrix3f();mappings[j]=new Matrix3f();
      var values=b.getAsJsonArray("rotation_bases").get(j).getAsJsonArray();for(int r=0;r<3;r++)for(int c=0;c<3;c++)bases[j].set(c,r,values.get(r).getAsJsonArray().get(c).getAsFloat());
      if(!pivots[j].isFinite()||!bases[j].isFinite()||Math.abs(bases[j].determinant()-1)>1e-4)throw new IOException("Invalid rigid calibration");
    }
    if(roots!=1)throw new IOException("Expected one source hips root");
    rootJoint=rootIdx;
    float minY=Float.POSITIVE_INFINITY;for(int i=1;i<source.length;i+=16)minY=Math.min(minY,source[i]);
    restMinYStudio=Float.isFinite(minY)?minY:0f;
    if(b.has("hips_part"))hipsPart=b.get("hips_part").getAsInt();
    if(b.has("foot_plant")){var fp=b.getAsJsonObject("foot_plant");var pj=fp.getAsJsonArray("joints");plantJoints=new int[pj.size()];for(int i=0;i<plantJoints.length;i++){plantJoints[i]=pj.get(i).getAsInt();if(plantJoints[i]<0||plantJoints[i]>=joints)throw new IOException("Invalid foot plant joint");}plantReference.set(vector(fp.getAsJsonArray("reference")));if(!plantReference.isFinite())throw new IOException("Invalid foot plant reference");if(fp.has("range"))plantRange=fp.get("range").getAsFloat();}
    if(b.has("joint_limits")){var list=b.getAsJsonArray("joint_limits");limitJoint=new int[list.size()];limitReference=new int[list.size()];limitCap=new float[list.size()];
      for(int i=0;i<list.size();i++){var o=list.get(i).getAsJsonObject();limitJoint[i]=o.get("joint").getAsInt();limitReference[i]=o.get("reference").getAsInt();limitCap[i]=(float)Math.toRadians(o.get("max_degrees").getAsDouble());
        if(limitJoint[i]<0||limitJoint[i]>=joints||limitReference[i]<0||limitReference[i]>=joints||limitCap[i]<0)throw new IOException("Invalid joint limit");}}
    sortParents();
    final byte[] weightBytes = Files.readAllBytes(assets.resolve("native-weights.bin"));
    var data=ByteBuffer.wrap(weightBytes).order(ByteOrder.LITTLE_ENDIAN);
    if(data.remaining()!=20L+count*32L||data.getInt()!=0x52574754||data.getInt()!=1||data.getInt()!=count||data.getInt()!=4||data.getInt()!=joints)throw new IOException("Invalid source rig weights");
    influences=new int[count*4];weights=new float[count*4];
    for(int i=0;i<influences.length;i++){influences[i]=data.getInt();if(influences[i]<0||influences[i]>=joints)throw new IOException("Joint index outside rig");}
    for(int i=0;i<count;i++){float sum=0;for(int k=0;k<4;k++){float w=data.getFloat();if(!Float.isFinite(w)||w<0)throw new IOException("Invalid source weight");weights[i*4+k]=w;sum+=w;}if(Math.abs(sum-1)>1e-6)throw new IOException("Unnormalized source weights");}
    if(b.has("native_fingerprint")) {
      final String geometry = meshSha != null ? meshSha : BattleCalibrationFingerprint.sha256(Files.readAllBytes(assets.resolve("mesh.trls")));
      this.calibrationFingerprint = BattleCalibrationFingerprint.of(bindBytes, geometry, weightBytes);
      final Path manifestFile = assets.resolve("manifest.json");
      final JsonObject manifest = Files.isRegularFile(manifestFile) ? JsonParser.parseString(Files.readString(manifestFile)).getAsJsonObject() : new JsonObject();
      this.importedCalibration = manifest.has("studio_only_imported") && manifest.get("studio_only_imported").getAsBoolean();
    } else {
      this.calibrationFingerprint = "";
      this.importedCalibration = false;
    }
  }
  private void sortParents() throws IOException {
    final boolean[] visited = new boolean[joints];
    int next = 0;
    while(next < joints) {
      final int start = next;
      for(int j = 0; j < joints; j++) {
        if(!visited[j] && (parents[j] < 0 || visited[parents[j]])) {
          order[next++] = j;
          visited[j] = true;
        }
      }
      if(next == start) throw new IOException("Cyclic source rig");
    }
  }

  public String calibrationFingerprint() { return this.calibrationFingerprint; }
  public boolean importedCalibration() { return this.importedCalibration; }
  public int joints(){return joints;}
  // Read-only inspection of the rig (anatomy measurement and pose dumps; nothing here changes the pose).
  public String jointName(int j){return j<names.length?names[j]:"j"+j;}
  public int parentOf(int j){return parents[j];}
  public int[] jointOrder(){return order.clone();}
  public int driverOf(int j){return drivers[j];}
  public Vector3f pivotOf(int j){return new Vector3f(pivots[j]);}
  public float scale(){return scale;}
  public int vertexCount(){return count;}
  public int influenceOf(int vertex,int k){return influences[vertex*4+k];}
  public float weightOf(int vertex,int k){return weights[vertex*4+k];}
  /** Source (rest) position of a vertex. */
  public Vector3f sourceVertex(int v){return new Vector3f(source[v*16],source[v*16+1],source[v*16+2]);}
  /** Joint pivot in model space after the latest apply(). */
  public Vector3f jointPosition(int j){return new Vector3f(positions[j]);}
  /** Rotation mapping of a joint (native part rotation x rotation base, before scale) after the latest apply(). */
  public Matrix3f jointMapping(int j){return new Matrix3f(mappings[j]);}
  /** Joint affine (row-major 3x4: linear incl. scale, then translation) after the latest apply(). */
  public float[] jointAffine(int j){return affines[j].clone();}
  /** Static grip pose: curls the four fingers of one hand about the knuckle line, segment 1..3 by curlDegrees[0..2] (relative to the parent segment). Axis and direction come from the
   *  rest skeleton: knuckle line = Index1 -> Pinky1, curl toward the palm (rest pose assumed palms down). */
  public void setGrip(String hand,String[] fingers,float[] curlDegrees){setGrips(new String[]{hand},fingers,curlDegrees);}
  /** Same static grip pose for several hands at once (e.g. both fists of a bare-handed fighter); replaces any previous grip pose. */
  public void setGrips(String[] hands,String[] fingers,float[] curlDegrees){
    var rel=new Matrix3f[joints];
    for(String hand:hands)curl(rel,hand,fingers,curlDegrees,false);
    gripRel=rel;
  }
  /** setGrip for a hand with an incomplete finger skeleton: curls the joints the rig has and skips the rest. Returns false, leaving the hand open, when the
   *  joints that define the knuckle line (Index1, Index2, Pinky1) are absent. */
  public boolean setAvailableGrip(String hand,String[] fingers,float[] curlDegrees){
    var rel=new Matrix3f[joints];
    boolean posed=curl(rel,hand,fingers,curlDegrees,true);
    gripRel=rel;
    return posed;
  }
  private static boolean usable(Vector3f v){return v.isFinite()&&v.lengthSquared()>1e-12f;}
  /** Removes any grip pose; the hands follow their native joints again. */
  public void clearGrip(){gripRel=null;}
  private boolean curl(Matrix3f[] rel,String hand,String[] fingers,float[] curlDegrees,boolean skipMissing){
    int i1=jointIndex(hand+"Index1"),i2=jointIndex(hand+"Index2"),p1=jointIndex(hand+"Pinky1");
    if(i1<0||i2<0||p1<0){if(skipMissing)return false;throw new IllegalArgumentException("Grip joints not in the rig: "+hand);}
    // Trimmed or collapsed finger skeletons give no direction to curl about: the hand stays open instead of receiving non-finite matrices.
    // A collapsed finger skeleton gives no direction to curl about: the hand stays open instead of receiving non-finite matrices.
    var d=new Vector3f(pivots[i2]).sub(pivots[i1]);if(!usable(d))return false;d.normalize();
    var k=new Vector3f(pivots[p1]).sub(pivots[i1]);k.sub(new Vector3f(d).mul(k.dot(d)));if(!usable(k))return false;k.normalize();
    var n=new Vector3f(d).cross(k);if(!usable(n))return false;n.normalize();
    if(hand.startsWith("Left"))n.negate();
    else if(!hand.startsWith("Right")&&n.y>0)n.negate();
    var axis=new Vector3f(k);if(new Vector3f(axis).cross(d).dot(n)<0)axis.negate();
    for(var finger:fingers)for(int s=1;s<=3;s++){int j=jointIndex(hand+finger+s);
      if(j<0){if(skipMissing)continue;throw new IllegalArgumentException("Grip finger joint missing: "+hand+finger+s);}
      rel[j]=new Matrix3f().rotation((float)Math.toRadians(curlDegrees[s-1]),axis.x,axis.y,axis.z);}
    return true;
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
  /** Optional draw-time anatomy correction (battle HD bodies, default none = exactly the previous behaviour). Called inside every pose solve after the native-driven (and wrist-capped) joint
   *  rotations are known and before any prop reach, grip or pose override; it edits the absolute joint mappings (use {@link #rotateSubtree}); positions are derived afterwards. */
  public interface Corrector{void correct(FieldPartyRigSkin rig,Matrix3f[] mappings,Model124 model);}
  private Corrector corrector;
  public void setCorrector(Corrector c){corrector=c;}
  private Corrector finalCorrector;
  /** Overrides the composed local rotations after the standard grip and prop-pose stages. */
  public void setFinalCorrector(Corrector corrector){finalCorrector=corrector;}
  private RigDualQuaternionSkin dualQuaternion;
  public void setDualQuaternion(boolean enabled){dualQuaternion=enabled?new RigDualQuaternionSkin(joints):null;}
  public boolean usesDualQuaternion(){return dualQuaternion!=null;}
  /** Skin-only joint rotation (cleared at the start of every pose solve): the joint's skin turns with this rotation while joint POSITIONS keep following the native-driven mappings (twist split without moving the chain). */
  private Matrix3f[] skinMap;
  private int reachTwistFore=-1,reachTwistHand=-1;private float reachTwistShare;
  public void setSkinMapping(int j,Matrix3f m){if(skinMap==null)skinMap=new Matrix3f[joints];skinMap[j]=new Matrix3f(m);}
  /** Shares a fraction of the post-reach forearm-to-hand axial roll onto the forearm skin only (positions stay rigid). */
  public void setReachTwistShare(int foreJoint,int handJoint,float share){reachTwistFore=foreJoint;reachTwistHand=handJoint;reachTwistShare=share;}
  /** Rotates joint j and every joint below it by the world-frame rotation d (about the joint's own pivot, because positions are chained from the mappings). */
  public void rotateSubtree(Matrix3f[] m,int j,Matrix3f d){for(int k=0;k<joints;k++)if(inSubtree(k,j))m[k].set(new Matrix3f(d).mul(m[k]));}
  /** Joint pivots in model space relative to the root for the given mappings (forward kinematics only; the root is at the origin). */
  public Vector3f[] chainPositions(Matrix3f[] m){var p=new Vector3f[joints];for(int j:order){int parent=parents[j];if(parent<0)p[j]=new Vector3f();else{var d=new Vector3f(pivots[j]).sub(pivots[parent]);m[parent].transform(d).mul(scale);p[j]=new Vector3f(p[parent]).add(d);}}return p;}
  public boolean isInSubtree(int j,int root){return inSubtree(j,root);}
  /** Model-space position of the root joint (hips) for the current native pose; chainPositions are relative to it. */
  public Vector3f rootPosition(Model124 model){return new Vector3f(model.modelParts_00[hipsPart].coord2_04.coord.transfer).sub(hipsReference).add(rootTarget);}
  /** Native hips displacement of the current pose from the hips reference, in model units (what the exporters call the clip root offset before the 1/scale and the y/z sign flip). Read-only; Phase 8.1F.4 uses it as the BASELINE root of a visual root correction. */
  public Vector3f nativeHipsDelta(Model124 model){return new Vector3f(model.modelParts_00[hipsPart].coord2_04.coord.transfer).sub(hipsReference);}
  /** Phase 8.1F.4 visual root correction: shifts the skinned pose (joints and mesh) by a Pose Studio root offset in Studio units (the same mathematics as the field root shift: x as is, y and z negated, times the rig scale). Never touches the model's entity transform. */
  public void setVisualRootShift(float studioX,float studioY,float studioZ){setStudioRootShift(studioX,studioY,studioZ,false);}
  public void clearVisualRootShift(){clearStudioRootShift();}
  private boolean inSubtree(int j,int root){for(int k=j;k>=0;k=parents[k])if(k==root)return true;return false;}
  /** Joint index by source-rig name (e.g. "RightHand"), or -1. */
  public int jointIndex(String name){for(int j=0;j<names.length;j++)if(names[j].equals(name))return j;return -1;}
  private final Matrix3f tmpLin=new Matrix3f(),tmpRootMat=new Matrix3f();
  private final Vector3f tmpOrigin=new Vector3f();
  /** World transform of a joint after the latest apply() or applyPalette(): root * affine, for rigid props expressed in the joint's source-rest space. */
  public void jointWorld(int j,MV root,MV out){
    var a=affines[j];for(int r=0;r<3;r++)for(int c=0;c<3;c++)tmpLin.set(c,r,a[r*4+c]);
    tmpRootMat.set(root).mul(tmpLin);
    out.set(tmpRootMat);
    tmpOrigin.set(a[3],a[7],a[11]);
    out.transfer.set(root.transform(tmpOrigin)).add(root.transfer);
  }
  /** Skins with a prepared native-frame palette (21 floats per joint: 3x4 affine row-major, then 3x3 normal matrix) sharing this rig's weights. */
  public void applyPalette(float[] p,int base,float[] output){
    if(output.length!=source.length)throw new IllegalArgumentException("Wrong output");
    for(int j=0;j<joints;j++){
      int a=base+j*21;
      System.arraycopy(p,a,affines[j],0,12);
      System.arraycopy(p,a+12,normals[j],0,9);
      for(int r=0;r<3;r++)for(int c=0;c<3;c++)tmpLin.set(c,r,affines[j][r*4+c]);
      tmpLin.transform(pivots[j],positions[j]).add(affines[j][3],affines[j][7],affines[j][11]);
    }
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
    this.apply(model, output, null);
  }

  /** Draw-only NPC override. The ordinary apply path never creates or applies one. */
  public record NpcPose(Matrix3f[] mappings, Vector3fc hips, float alpha, float floorY, int[] leftPlant, int[] rightPlant) { }

  public void applyNpc(final Model124 model, final float[] output, final NpcPose pose) {
    this.apply(model, output, pose.alpha() == 0 ? null : pose);
  }

  /** FK and the same linear blend weights as apply(), without posing unrelated vertices. */
  public Vector3f soleCentroid(final Matrix3f[] rotations, final int[] patch, final Vector3fc hips) {
    return this.measureSole(rotations, patch, hips, false);
  }

  public float soleMaxY(final Matrix3f[] rotations, final int[] patch, final Vector3fc hips) {
    return this.measureSole(rotations, patch, hips, true).y;
  }

  private Vector3f measureSole(final Matrix3f[] rotations, final int[] patch, final Vector3fc hips, final boolean lowest) {
    final var jointsRelative = this.chainPositions(rotations);
    final var result = new Vector3f();
    final var rest = new Vector3f();
    final var offset = new Vector3f();
    final var posed = lowest ? new Vector3f() : result;
    float maxY = Float.NEGATIVE_INFINITY;
    for(final int vertex : patch) {
      if(lowest) posed.zero();
      rest.set(source[vertex * 16], source[vertex * 16 + 1], source[vertex * 16 + 2]);
      for(int k = vertex * 4; k < vertex * 4 + 4; k++) {
        if(weights[k] == 0) continue;
        final int j = influences[k];
        rotations[j].transform(rest.sub(pivots[j], offset)).mul(scale).add(jointsRelative[j]);
        posed.fma(weights[k], offset);
      }
      if(lowest) maxY = Math.max(maxY, posed.y);
    }
    return lowest ? result.set(0, maxY + hips.y(), 0) : result.div(patch.length).add(hips);
  }

  private void apply(final Model124 model, final float[] output, final NpcPose npc) {
    int parts=model.modelParts_00.length;
    boolean knownLayout=nativeParts==0?(parts==15||parts==16||parts==17||parts==18||parts==22||parts==23||parts==25||parts==27||parts==28||parts==29):parts==nativeParts;
    if(!knownLayout||output.length!=source.length)throw new IllegalArgumentException("Wrong native layout/output");
    solvePose(model,null,npc);
    if(reach!=null){var extra=reach.solve(this,model);if(extra!=null)solvePose(model,extra,npc);}
    if(dualQuaternion!=null){dualQuaternion.prepare(affines,scale);dualQuaternion.apply(source,influences,weights,scale,output);return;}
    float posedMaxY=Float.NEGATIVE_INFINITY;
    for(int i=0;i<count;i++){
      int o=i*16;float x=source[o],y=source[o+1],z=source[o+2],nx=source[o+4],ny=source[o+5],nz=source[o+6];float px=0,py=0,pz=0,vx=0,vy=0,vz=0;
      for(int k=0;k<4;k++){int j=influences[i*4+k];float w=weights[i*4+k];if(w==0)continue;var a=affines[j];var n=normals[j];px+=w*(a[0]*x+a[1]*y+a[2]*z+a[3]);py+=w*(a[4]*x+a[5]*y+a[6]*z+a[7]);pz+=w*(a[8]*x+a[9]*y+a[10]*z+a[11]);vx+=w*(n[0]*nx+n[1]*ny+n[2]*nz);vy+=w*(n[3]*nx+n[4]*ny+n[5]*nz);vz+=w*(n[6]*nx+n[7]*ny+n[8]*nz);}
      float length=(float)Math.sqrt(vx*vx+vy*vy+vz*vz);if(!Float.isFinite(px)||!Float.isFinite(py)||!Float.isFinite(pz)||!Float.isFinite(length)||length<1e-9)throw new IllegalArgumentException("Invalid skinned source rig");
      output[o]=px;output[o+1]=py;output[o+2]=pz;output[o+4]=vx/length;output[o+5]=vy/length;output[o+6]=vz/length;
      if(studioShiftActive&&studioGround&&py>posedMaxY)posedMaxY=py;
    }
    if(studioShiftActive&&studioGround&&Float.isFinite(posedMaxY)){
      float restFloorNative=(-restMinYStudio+pivots[rootJoint].y)*scale+rootTarget.y;
      float dy=restFloorNative-posedMaxY;
      for(int i=0;i<count;i++)output[i*16+1]+=dy;
      for(int j=0;j<joints;j++){affines[j][7]+=dy;positions[j].y+=dy;}
    }
    if(npc != null && (npc.leftPlant() != null || npc.rightPlant() != null)) {
      float soleY = Float.NEGATIVE_INFINITY;
      if(npc.leftPlant() != null) for(final int v : npc.leftPlant()) soleY = Math.max(soleY, output[v * 16 + 1]);
      if(npc.rightPlant() != null) for(final int v : npc.rightPlant()) soleY = Math.max(soleY, output[v * 16 + 1]);
      final float dy = npc.alpha() * (npc.floorY() - soleY);
      if(!Float.isFinite(dy)) throw new IllegalArgumentException("Invalid NPC sole grounding");
      for(int i = 0; i < count; i++) output[i * 16 + 1] += dy;
      for(int j = 0; j < joints; j++) {
        affines[j][7] += dy;
        positions[j].y += dy;
      }
    }
  }
  private String motionFamily,motionWeapon;
  private int motionSlot=-1;
  /** Default corrections of this field family's native animations; applied before any saved correction, which wins. */
  public void setMotionFixes(String familyId,String weapon){motionFamily=familyId;motionWeapon=weapon;}
  /** Native animation slot about to be posed, for the corrections that apply to particular animations. */
  public void setMotionSlot(int slot){motionSlot=slot;}
  /** Where the sword handle belongs in the curled right hand after the latest apply(), or null without usable fingers. */
  public Vector3f swordGrip(){return legend.game.combat.hd.FieldMotionFixes.swordGrip(names,pivots,mappings,positions,scale);}
  private void solvePose(Model124 model,Matrix3f[] dyn,NpcPose npc){
    maxBoneLengthError=0;
    if(skinMap!=null)java.util.Arrays.fill(skinMap,null);
    for(int j=0;j<joints;j++)mappings[j].set(model.modelParts_00[drivers[j]].coord2_04.coord).mul(bases[j]);
    for(int i=0;i<limitJoint.length;i++){ // cap rotation of a joint away from its reference (wrist flexion), mirrors prepare_lavitz_rig.palette
      var reference=mappings[limitReference[i]];var rel=new Matrix3f(reference).transpose().mul(mappings[limitJoint[i]]);
      float angle=(float)Math.acos(Math.max(-1,Math.min(1,(rel.m00()+rel.m11()+rel.m22()-1)/2)));
      if(angle>limitCap[i]){var axis=new org.joml.AxisAngle4f().set(rel);mappings[limitJoint[i]].set(reference).mul(new Matrix3f().rotation(new org.joml.AxisAngle4f(limitCap[i],axis.x,axis.y,axis.z)));}
    }
    legend.game.combat.hd.FieldMotionFixes.apply(motionFamily,motionWeapon,motionSlot,names,parents,pivots,mappings);
    if(corrector!=null)corrector.correct(this,mappings,model);
    if(dyn!=null)for(int j:order)if(dyn[j]!=null)for(int k=0;k<joints;k++)if(inSubtree(k,j))mappings[k].set(new Matrix3f(dyn[j]).mul(mappings[k]));
    for(int j:order){
      int parent=parents[j];
      if(poseActive&&poseRel!=null&&poseRel[j]!=null&&parent>=0)mappings[j].set(mappings[parent]).mul(poseRel[j]);
      if(gripRel!=null&&gripRel[j]!=null&&parent>=0)mappings[j].set(mappings[parent]).mul(gripRel[j]);
    }
    if(finalCorrector!=null)finalCorrector.correct(this,mappings,model);
    if(dyn!=null&&reachTwistFore>=0&&reachTwistHand>=0&&reachTwistShare>0f&&dyn[reachTwistHand]!=null){
      var axisLocal=new Vector3f(pivots[reachTwistHand]).sub(pivots[reachTwistFore]);
      if(axisLocal.lengthSquared()>1e-12f){
        axisLocal.normalize();
        var rel=new Matrix3f(mappings[reachTwistFore]).transpose().mul(mappings[reachTwistHand]);
        var q=new org.joml.Quaternionf().setFromNormalized(rel);
        float tw=2f*(float)Math.atan2(q.x*axisLocal.x+q.y*axisLocal.y+q.z*axisLocal.z,q.w);
        while(tw>Math.PI)tw-=(float)(2.0*Math.PI);
        while(tw<-Math.PI)tw+=(float)(2.0*Math.PI);
        if(Math.abs(tw)>1e-3f){
          var worldAxis=mappings[reachTwistFore].transform(new Vector3f(axisLocal)).normalize();
          setSkinMapping(reachTwistFore,new Matrix3f().rotation(tw*reachTwistShare,worldAxis.x,worldAxis.y,worldAxis.z).mul(mappings[reachTwistFore]));
        }
      }
    }
    if(npc != null) {
      if(npc.alpha() == 1) {
        for(int j = 0; j < joints; j++) mappings[j].set(npc.mappings()[j]);
      } else {
        final var nativeRotation = new Quaternionf();
        final var overrideRotation = new Quaternionf();
        for(int j = 0; j < joints; j++) {
          nativeRotation.setFromNormalized(mappings[j]).slerp(overrideRotation.setFromNormalized(npc.mappings()[j]), npc.alpha()).normalize();
          mappings[j].rotation(nativeRotation);
        }
      }
    }
    for(int j:order){
      int parent=parents[j];
      if(parent<0){
        positions[j].set(model.modelParts_00[hipsPart].coord2_04.coord.transfer).sub(hipsReference).add(rootTarget);
        if(npc != null) {
          if(npc.alpha() == 1) positions[j].set(npc.hips());
          else positions[j].lerp(npc.hips(), npc.alpha());
        }
      }
      else {
        var delta=new Vector3f(pivots[j]).sub(pivots[parent]);float expected=delta.length()*scale;
        mappings[parent].transform(delta).mul(scale);positions[j].set(positions[parent]).add(delta);
        maxBoneLengthError=Math.max(maxBoneLengthError,Math.abs(delta.length()-expected));
      }
      var linear=new Matrix3f(skinMap!=null&&skinMap[j]!=null?skinMap[j]:mappings[j]).scale(scale);if(!linear.isFinite()||linear.determinant()<=0)throw new IllegalArgumentException("Invalid rigid source pose");
      var origin=linear.transform(new Vector3f(pivots[j])).negate().add(positions[j]);var normal=new Matrix3f(linear).invert().transpose();
      for(int r=0;r<3;r++){for(int c=0;c<3;c++){affines[j][r*4+c]=linear.get(c,r);normals[j][r*3+c]=normal.get(c,r);}affines[j][r*4+3]=origin.get(r);}
    }
    if(studioShiftActive){
      float sx=studioShiftX*scale,sy=studioGround?0f:-studioShiftY*scale,sz=-studioShiftZ*scale;
      for(int j=0;j<joints;j++){affines[j][3]+=sx;affines[j][7]+=sy;affines[j][11]+=sz;positions[j].add(sx,sy,sz);}
    }else if(plantOn&&plantJoints!=null){float cx=0,cz=0,low=-Float.MAX_VALUE;for(int j:plantJoints){cx+=positions[j].x;cz+=positions[j].z;low=Math.max(low,positions[j].y);}cx/=plantJoints.length;cz/=plantJoints.length;
      if(captureFeet){plantReference.set(cx,low,cz);captureFeet=false;}
      if(Math.abs(low-plantReference.y)<=plantRange){float dx=plantReference.x-cx,dy=plantReference.y-low,dz=plantReference.z-cz;for(int j=0;j<joints;j++){affines[j][3]+=dx;affines[j][7]+=dy;affines[j][11]+=dz;positions[j].add(dx,dy,dz);}}}
  }
}
