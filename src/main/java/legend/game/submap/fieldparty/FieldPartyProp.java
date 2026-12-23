package legend.game.submap.fieldparty;

import org.joml.Vector3f;
import com.google.gson.JsonParser;
import legend.core.gte.MV;
import legend.core.renderer.*;
import legend.game.combat.trellis.HdRenderContext;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.submap.dartfield.DartFieldMod;
import legend.game.types.Model124;
import java.nio.file.*;
import java.util.Set;
import static legend.core.GameEngine.*;
import static legend.game.Graphics.GsGetLw;

/**
 * Rigid HD prop (e.g. Kongol's axe) baked in the local frame of a native model part and drawn with that part's own transform, so the native
 * animation moves it exactly like the native blade it replaces. Payload from tools/fieldintake/prepare_kongol_axe.py (hash-checked).
 */
public final class FieldPartyProp {
  private final MeshObj object;private final Texture texture;private final Mesh mesh;private final MV world=new MV();
  public final int nativePart;
  /** two_part mode (Shana's bow): the prop frame is built every frame from two native limb parts (see tools/fieldintake/prepare_shana_bow.py). */
  private int[] twoPart;private final Vector3f tipLocal=new Vector3f(),bellyA=new Vector3f(),bellyB=new Vector3f();private final MV partA=new MV(),partB=new MV();
  private int joint=-1;private String specName="",nativeShaName="";private int animation=-1;private boolean armed,haveLock;private final org.joml.Matrix3f lockRot=new org.joml.Matrix3f();private final Vector3f lockPos=new Vector3f();private boolean referenceFrame;private String lastDiagKey="";private int guardedAnimation=-1,lastGuardLog=-1;private float rigidAlpha;private final java.util.ArrayList<Vector3f> jitterWindow=new java.util.ArrayList<>();private boolean rigidInit;private final org.joml.Quaternionf rigidQ=new org.joml.Quaternionf();private final Vector3f rigidPos=new Vector3f();
  /** Sticky guard: once the locked spear would point opposite to the native spear in an animation, that animation uses the native placement throughout (no popping at the boundary). */
  private boolean guard(int anim){guardedAnimation=anim;return true;}
  private boolean hasPose;private final MV axisMv=new MV(),axisRoot=new MV();private float uprightCos=0.88f;
  /** Optional per-frame correction (attach.json hand_*): shift the part-attached prop by (HD fist point - native hand part point) so it passes through the HD hand while keeping the native orientation. */
  private int handPart=-1,handJoint=-1,handJoint2=-1;private final org.joml.Vector3f handLocal=new org.joml.Vector3f(),handPoint=new org.joml.Vector3f(),handPointLowered=new org.joml.Vector3f(),handPoint2=new org.joml.Vector3f();private final MV handWorld=new MV(),jointMv=new MV(),jointMv2=new MV(),rootMv=new MV();private float frontOffset,frontOffsetLowered,loweredYaw;private final org.joml.Vector3f pivot=new org.joml.Vector3f();private boolean upright=true;
  private static final float LOCAL_ROLL=Float.parseFloat(System.getProperty("fieldparty.propLocalRoll","0"));private static final boolean LOCAL_FLIP=Boolean.getBoolean("fieldparty.propLocalFlip");
  public long queuedFrames;private float extMin=-53f,extMax=57f;
  private final org.joml.Matrix4f standardWorld=new org.joml.Matrix4f();
  private final MV propRotation=new MV();
  private final MV diagRoot=new MV();
  /** Latest {tip xyz, butt xyz, HD fist xyz} of a correctable prop in the model root frame (native units); null before the first queue. */
  public static volatile float[] diag;
  /** Specs (-Dfieldparty.correctSpecs=albert689,...) whose props take part in the pose-correction pipeline without the Lavitz-style carry "pose" block (e.g. Albert's spear): arm and weapon corrections from PoseCorrections apply for every animation listed in the JSON. */
  private boolean correctable;
  private final LavitzSpearPose lavitzSpearPose;
  private final String manifestSha;

  public FieldPartyProp(Path dir,FieldPartyModel.Spec spec,FieldPartyModel body)throws Exception {
    this.manifestSha=FieldPartyModel.hash(dir.resolve("manifest.json"));
    var m=JsonParser.parseString(Files.readString(dir.resolve("manifest.json"))).getAsJsonObject();
    if(m.get("version").getAsInt()!=1||!spec.nativeSha().equals(m.get("native_sha256").getAsString())||!"affcef0cba71819515fdf05521c1fedb1d7a92f0".equals(m.get("baseline_commit").getAsString()))throw new IllegalArgumentException("Prop identity mismatch");
    var files=m.getAsJsonObject("files");if(!files.keySet().equals(Set.of("mesh.trls","basecolor.png","attach.json")))throw new IllegalArgumentException("Prop file contract");
    for(var name:files.keySet())if(!FieldPartyModel.hash(dir.resolve(name)).equals(files.get(name).getAsString()))throw new IllegalArgumentException("Prop hash mismatch: "+name);
    nativePart=m.get("native_part").getAsInt();specName=spec.name();nativeShaName=spec.nativeSha();correctable=java.util.Arrays.asList(System.getProperty("fieldparty.correctSpecs","").split(",")).contains(spec.name());
    var attach=JsonParser.parseString(Files.readString(dir.resolve("attach.json"))).getAsJsonObject();
    if(attach.has("mode")&&"joint".equals(attach.get("mode").getAsString())){joint=body.jointIndex(attach.get("joint").getAsString());if(joint<0)throw new IllegalArgumentException("Prop joint not in the rig");}
    if(attach.has("hand_part")){handPart=attach.get("hand_part").getAsInt();handJoint=body.jointIndex(attach.get("hand_joint").getAsString());if(handJoint<0)throw new IllegalArgumentException("Prop hand joint not in the rig");
      var l=attach.getAsJsonArray("hand_part_centroid_local");handLocal.set(l.get(0).getAsFloat(),l.get(1).getAsFloat(),l.get(2).getAsFloat());
      var q=attach.getAsJsonArray("hand_joint_point");handPoint.set(q.get(0).getAsFloat(),q.get(1).getAsFloat(),q.get(2).getAsFloat());
      var ql=attach.has("hand_joint_point_lowered")?attach.getAsJsonArray("hand_joint_point_lowered"):q;handPointLowered.set(ql.get(0).getAsFloat(),ql.get(1).getAsFloat(),ql.get(2).getAsFloat());
      if(attach.has("hand_joint_2")){handJoint2=body.jointIndex(attach.get("hand_joint_2").getAsString());if(handJoint2<0)throw new IllegalArgumentException("Prop hand_joint_2 not in the rig");
        var q2=attach.getAsJsonArray("hand_joint_2_point");handPoint2.set(q2.get(0).getAsFloat(),q2.get(1).getAsFloat(),q2.get(2).getAsFloat());}}
    if(attach.has("mode")&&"two_part".equals(attach.get("mode").getAsString())){var pa=attach.getAsJsonArray("parts");twoPart=new int[]{pa.get(0).getAsInt(),pa.get(1).getAsInt()};
      var tl=attach.getAsJsonArray("tip_local");tipLocal.set(tl.get(0).getAsFloat(),tl.get(1).getAsFloat(),tl.get(2).getAsFloat());
      var bl=attach.getAsJsonArray("belly_local");var b0=bl.get(0).getAsJsonArray();var b1=bl.get(1).getAsJsonArray();bellyA.set(b0.get(0).getAsFloat(),b0.get(1).getAsFloat(),b0.get(2).getAsFloat());bellyB.set(b1.get(0).getAsFloat(),b1.get(1).getAsFloat(),b1.get(2).getAsFloat());}
    if(attach.has("grip")){var g=attach.getAsJsonObject("grip");var f=g.getAsJsonArray("fingers");var c=g.getAsJsonArray("curl_degrees");String[] fingers=new String[f.size()];for(int i=0;i<fingers.length;i++)fingers[i]=f.get(i).getAsString();
      float[] curls=new float[]{c.get(0).getAsFloat(),c.get(1).getAsFloat(),c.get(2).getAsFloat()};
      if(g.has("hands")){var ha=g.getAsJsonArray("hands");String[] hands=new String[ha.size()];for(int i=0;i<hands.length;i++)hands[i]=ha.get(i).getAsString();body.setGrips(hands,fingers,curls);}
      else{body.setGrip(g.get("hand").getAsString(),fingers,curls);}}
    if(attach.has("pose")){hasPose=true;if(attach.has("pose_upright_cos"))uprightCos=attach.get("pose_upright_cos").getAsFloat();
      for(var e:attach.getAsJsonArray("pose")){var o=e.getAsJsonObject();var ax=o.getAsJsonArray("axis");body.setPose(o.get("joint").getAsString(),new float[]{ax.get(0).getAsFloat(),ax.get(1).getAsFloat(),ax.get(2).getAsFloat()},o.get("degrees").getAsFloat());}}
    if(attach.has("front_offset"))frontOffset=attach.get("front_offset").getAsFloat();frontOffsetLowered=attach.has("front_offset_lowered")?attach.get("front_offset_lowered").getAsFloat():frontOffset;
    if(attach.has("lowered_yaw_degrees"))loweredYaw=attach.get("lowered_yaw_degrees").getAsFloat(); // while not upright: rotate the prop about the model up axis through the HD hand so the tip swings clear of the body // native units toward the model front (-Z) so the prop clears worn cloth/armour
    if((PoseCorrections.path()!=null&&hasPose)||(correctable&&PoseCorrections.active())){body.setReach(this::armCorrections);PoseEditorLauncher.openOnce();} // live pose editor (opt-in)
    if(attach.has("extent_native")){var ex=attach.getAsJsonObject("extent_native").getAsJsonArray("X");extMin=ex.get(0).getAsFloat();extMax=ex.get(1).getAsFloat();}
    if(attach.has("hand_rigid_alpha"))rigidAlpha=attach.get("hand_rigid_alpha").getAsFloat();var rigidOverride=System.getProperty("fieldparty.propRigidAlpha");if(rigidOverride!=null)rigidAlpha=Float.parseFloat(rigidOverride); // > 0: attach to the HD hand joint with the grip offset averaged over time (removes the native hand jitter)
    var data=TrellisMeshData.read(dir.resolve("mesh.trls"));
    if(data.vertices().length!=m.get("vertices").getAsInt()*16||data.indices().length!=m.get("triangles").getAsInt()*3)throw new IllegalArgumentException("Prop density mismatch");
    Texture loaded=null;Mesh made=null;
    try {
      loaded=Texture.filteredPng("Field party prop "+spec.name(),dir.resolve("basecolor.png"));
      if(FieldPartyModel.standardRender){made=RENDERER.api().makeMesh("Field party prop "+spec.name(),VertexOrder.TRIANGLES,legend.game.combat.trellis.HdLighting.vertices(data),data.indices(),true,false,null,BufferUsage.STATIC);}
      else{int[] adjacency=new int[data.indices().length*2];for(int i=0;i<data.indices().length;i++)adjacency[i*2]=adjacency[i*2+1]=data.indices()[i];
      made=RENDERER.api().makeMesh("Field party prop "+spec.name(),VertexOrder.TRIANGLES_ADJACENCY,legend.game.combat.trellis.HdLighting.vertices(data),adjacency,true,false,null,BufferUsage.STATIC);}
      int offset=0;int[] sizes={4,3,2,1,1,4,1};for(int i=0;i<sizes.length;i++){made.attribute(i,offset,sizes[i],16);offset+=sizes[i];}
      object=new MeshObj("Field party prop "+spec.name(),new Mesh[]{made},false);mesh=made;texture=loaded;
    }catch(Throwable e){if(made!=null)made.delete();if(loaded!=null)loaded.delete();throw e;}
    LavitzSpearPose authored = null;
    if(spec == FieldPartyModel.LAVITZ112 && body.rig() != null
      && "531bd4938703fbc2de69286e720bdaec7d99d5c17bc708fa3eeac5c68f60e34e".equals(files.get("mesh.trls").getAsString())) {
      try {
        authored = new LavitzSpearPose(body.rig(), spec.sourceSha(), this.handPointLowered);
        body.rig().setFinalCorrector(authored::apply);
      } catch(final Exception e) {
        org.apache.logging.log4j.LogManager.getLogger(FieldPartyProp.class).warn("Lavitz spear pose unavailable; using existing placement", e);
      }
    }
    this.lavitzSpearPose = authored;
  }
  /** Before the body is posed: enables the carry arm pose only while the native prop part is near upright (axis within acos(uprightCos) of the model's up). */
  public void prepare(Model124 model,FieldPartyModel body,int animationIndex){
    animation=animationIndex;
    if(this.lavitzSpearPose != null) {
      this.lavitzSpearPose.prepare(model);
    }
    if(correctable&&PoseCorrections.path()!=null){PoseCorrections.liveAnimation=animation;PoseCorrections.liveSpec=specName;PoseCorrections.liveLowered=false;}
    if(!hasPose||model.modelParts_00.length<=nativePart)return;
    DartFieldMod.invalidateNativeCoordinates(model);GsGetLw(model.modelParts_00[nativePart].coord2_04,axisMv);GsGetLw(model.coord2_14,axisRoot);
    var shaft=axisMv.transform(new org.joml.Vector3f(1,0,0));var up=axisRoot.transform(new org.joml.Vector3f(0,-1,0));
    if(shaft.lengthSquared()<1e-9f||up.lengthSquared()<1e-9f){body.setPoseActive(false);upright=false;return;}
    float tipUp=shaft.normalize().dot(up.normalize());
    upright=Math.abs(tipUp)>uprightCos;body.setPoseActive(upright);
    if(Boolean.getBoolean("fieldparty.propDiag")){int sign=tipUp>0.5f?1:tipUp<-0.5f?-1:0;String k=animation+":"+sign+":"+upright+":"+haveLock+":"+armed;if(!k.equals(lastDiagKey)){lastDiagKey=k;org.apache.logging.log4j.LogManager.getLogger(FieldPartyProp.class).info("SpearDiag spec={} anim={} nativeTipUp={} ({}) upright={} haveLock={} armed={}",specName,animation,sign,String.format("%.2f",tipUp),upright,haveLock,armed);}}
    if(PoseCorrections.path()!=null&&specName.equals(System.getProperty("fieldparty.poseEditorSpec","lavitz112"))){if(PoseCorrections.liveAnimation!=animation||PoseCorrections.liveLowered==upright)org.apache.logging.log4j.LogManager.getLogger(FieldPartyProp.class).info("PoseLive spec={} nativeAnimation={} lowered={}",specName,animation,!upright);PoseCorrections.liveAnimation=animation;PoseCorrections.liveSpec=specName;PoseCorrections.liveLowered=!upright;}
  }
  private void resolveAnimCorrWeapon(FieldAnimationCorrection.Keyframe kf,int handJoint,FieldPartyModel body,Model124 model,Vector3f outPos,org.joml.Matrix3f outRot){
    final var rig=body.rig();final float scale=rig.scale();
    if(kf.weaponAttachMode==FieldAnimationCorrection.WeaponAttachMode.NATIVE){outPos.set(world.transfer);outRot.set(world);return;}
    if(kf.weaponAttachMode==FieldAnimationCorrection.WeaponAttachMode.HAND_RELATIVE&&handJoint>=0&&body.jointWorld(handJoint,model,jointMv)){
      final var handRot=new org.joml.Matrix3f(jointMv).scale(1f/scale);
      outRot.set(handRot).mul(kf.handRelRotNative);
      outPos.set(jointMv.transform(rig.pivotOf(handJoint).add(kf.handRelPosM)).add(jointMv.transfer));
      return;
    }
    GsGetLw(model.coord2_14,diagRoot);
    StudioWeaponMath.studioToWorld(diagRoot,rig.studioOriginInModel(),scale,kf.weaponPosM,kf.weaponRotStudio,outPos,outRot);   // shared with the battle replay; same arithmetic as before
  }
  MV queuedTransform() {
    return this.world;
  }

  /** Queues the prop at the transform of the model's native part (the native blade part, whose own draw the HD body mask skips). */
  public boolean queue(Model124 model,FieldPartyModel body){
    final var snap=activeCorrection();final boolean slide=snap!=null&&snap.weapon()!=null&&snap.weapon().slide();
    referenceFrame=snap!=null&&snap.matches(specName,nativeShaName,animation);
    final boolean lockedFrame=snap!=null&&!referenceFrame&&haveLock&&snap.weapon()!=null&&snap.weapon().lockAfter();
    if(joint>=0){if(!body.jointWorld(joint,model,world))return false;}
    else {
      if(model.modelParts_00.length<=nativePart)return false;
      DartFieldMod.invalidateNativeCoordinates(model);GsGetLw(model.modelParts_00[nativePart].coord2_04,world);
      pivot.set(world.transfer);
      if(twoPart!=null&&!twoPartFrame(model))return false;
      if(handPart>=0&&model.modelParts_00.length>handPart&&body.jointWorld(handJoint,model,jointMv)){
        GsGetLw(model.modelParts_00[handPart].coord2_04,handWorld);
        var nativeHand=handWorld.transform(new org.joml.Vector3f(handLocal)).add(handWorld.transfer);
        var hdHand=jointMv.transform(new org.joml.Vector3f(hasPose&&!upright?handPointLowered:handPoint)).add(jointMv.transfer); // lowered carry uses the open-hand centroid target, upright uses the palm-side grip target
        var origin0=new org.joml.Vector3f(world.transfer);var palm=new org.joml.Vector3f(hdHand);
        pivot.set(hdHand);world.transfer.add(hdHand.sub(nativeHand));
        if(slide){ // live correction: put the shaft point at gripFraction from the butt exactly on the gripping palm, keeping the native rotation
          float xg=extMin+snap.weapon().gripFraction()*(extMax-extMin);var along=world.transform(new org.joml.Vector3f(xg,0,0));
          world.transfer.set(origin0).add(new org.joml.Vector3f(palm).sub(new org.joml.Vector3f(origin0).add(along)));}
        if(handJoint2>=0&&!(specName.equals("meru190")&&animation==0)&&body.jointWorld(handJoint2,model,jointMv2)){ // two-hand grip: aim the shaft from lower hand (LeftHand) through upper hand (RightHand) when both hands hold it (slot 0 is one-handed shoulder rest)
          var hdHand2=jointMv2.transform(new org.joml.Vector3f(handPoint2)).add(jointMv2.transfer);
          var targetDir=new Vector3f(palm).sub(hdHand2);var curDir=world.transform(new Vector3f(1,0,0));
          if(targetDir.lengthSquared()>1e-4f&&curDir.lengthSquared()>1e-4f){
            var rot=new org.joml.Matrix3f().set(new org.joml.Quaternionf().rotationTo(curDir.normalize(),targetDir.normalize()));
            var d=new Vector3f(world.transfer).sub(pivot);rot.transform(d);
            world.set(new org.joml.Matrix3f(rot).mul(new org.joml.Matrix3f(world)));world.transfer.set(pivot).add(d);
          }
        }
      }
      float fo=slide?0f:hasPose&&!upright?frontOffsetLowered:frontOffset; // the spear lowered across his hips needs more clearance than the upright carry
      if(fo!=0){GsGetLw(model.coord2_14,rootMv);world.transfer.add(rootMv.transform(new org.joml.Vector3f(0,0,-fo)));}
      if(!slide&&hasPose&&!upright&&loweredYaw!=0){GsGetLw(model.coord2_14,rootMv);var up=rootMv.transform(new org.joml.Vector3f(0,-1,0)).normalize();var r=new org.joml.Matrix3f().rotation((float)Math.toRadians(loweredYaw),up.x,up.y,up.z);
        var d=new org.joml.Vector3f(world.transfer).sub(pivot);r.transform(d);world.set(new org.joml.Matrix3f(r).mul(new org.joml.Matrix3f(world)));world.transfer.set(pivot).add(d);}
    }
    if(snap!=null&&snap.weapon()!=null&&(snap.weapon().pitch()!=0||snap.weapon().yaw()!=0||snap.weapon().roll()!=0)){ // pitch/yaw/roll about the palm, in the character frame
      GsGetLw(model.coord2_14,rootMv);var up=new org.joml.Vector3f(rootMv.transform(new org.joml.Vector3f(0,-1,0))).normalize();var lat=new org.joml.Vector3f(rootMv.transform(new org.joml.Vector3f(1,0,0))).normalize();var shaft=new org.joml.Vector3f(world.transform(new org.joml.Vector3f(1,0,0))).normalize();
      var r=new org.joml.Matrix3f().rotation((float)Math.toRadians(snap.weapon().roll()),shaft.x,shaft.y,shaft.z).mul(new org.joml.Matrix3f().rotation((float)Math.toRadians(snap.weapon().yaw()),up.x,up.y,up.z)).mul(new org.joml.Matrix3f().rotation((float)Math.toRadians(snap.weapon().pitch()),lat.x,lat.y,lat.z));
      var d=new org.joml.Vector3f(world.transfer).sub(pivot);r.transform(d);world.set(new org.joml.Matrix3f(r).mul(new org.joml.Matrix3f(world)));world.transfer.set(pivot).add(d);}
    if(snap!=null&&handPart>=0&&joint<0&&snap.weapon()!=null&&snap.weapon().lockAfter()&&body.jointWorld(handJoint,model,jointMv)){
      var handLin=new org.joml.Matrix3f(jointMv);var handInv=new org.joml.Matrix3f(handLin).invert();var handPos=new Vector3f(jointMv.transfer);
      if(referenceFrame){ guardedAnimation=-1; // record the spear relative to the right hand while the reference animation shows the corrected pose
        lockRot.set(handInv).mul(new org.joml.Matrix3f(world));lockPos.set(new Vector3f(world.transfer).sub(handPos));handInv.transform(lockPos);haveLock=true;
      }else if(lockedFrame){ // later animations: rigidly follow the hand, but never point opposite to the native spear (that reads as holding it backwards)
        var nativeAxis=new Vector3f(world.transform(new Vector3f(1,0,0))).normalize();
        var candidate=new org.joml.Matrix3f(handLin).mul(lockRot);var candAxis=new Vector3f(candidate.transform(new Vector3f(1,0,0))).normalize();
        if(animation!=guardedAnimation&&candAxis.dot(nativeAxis)>=0){
          world.set(candidate);var d2=new Vector3f(lockPos);handLin.transform(d2);world.transfer.set(handPos).add(d2);
        }else if(animation==guardedAnimation||guard(animation)){
          if(Boolean.getBoolean("fieldparty.propDiag")&&lastGuardLog!=animation){lastGuardLog=animation;org.apache.logging.log4j.LogManager.getLogger(FieldPartyProp.class).info("LockGuard anim={} the locked spear would point opposite to the native spear (dot {}); native placement used for this whole animation",animation,String.format("%.2f",candAxis.dot(nativeAxis)));}
        }
      }
    }
    if(rigidAlpha>0&&handPart>=0&&joint<0&&body.jointWorld(handJoint,model,jointMv)){ // rigid attach to the HD hand, grip offset low-pass filtered
      var hl=new org.joml.Matrix3f(jointMv);float hs=new Vector3f(hl.m00(),hl.m01(),hl.m02()).length();if(hs<1e-6f)hs=1f;
      var hr=new org.joml.Matrix3f(hl).scale(1f/hs);var hrInv=new org.joml.Matrix3f(hr).invert();var hp=new Vector3f(jointMv.transfer);
      var relRot=new org.joml.Matrix3f(hrInv).mul(new org.joml.Matrix3f(world));var qNow=new org.joml.Quaternionf().setFromNormalized(relRot).normalize();
      var relPos=new Vector3f(world.transfer).sub(hp);hrInv.transform(relPos);
      if(!rigidInit||Math.abs(rigidQ.dot(qNow))<0.5f||relPos.distance(rigidPos)>30f){rigidQ.set(qNow);rigidPos.set(relPos);rigidInit=true;} // first frame or a real change of hold (weapon redrawn): snap
      else{if(rigidQ.dot(qNow)<0)qNow.mul(-1f);rigidQ.slerp(qNow,rigidAlpha).normalize();rigidPos.lerp(relPos,rigidAlpha);}
      world.set(new org.joml.Matrix3f(hr).mul(new org.joml.Matrix3f().set(rigidQ)));var off=new Vector3f(rigidPos);hr.transform(off);world.transfer.set(hp).add(off);
    }
    if(Boolean.getBoolean("fieldparty.propDiag")&&handPart>=0&&joint<0&&body.jointWorld(handJoint,model,jointMv)){ // jitter metric: the prop tip expressed in the HD hand frame (constant for a rigidly held weapon)
      var hl2=new org.joml.Matrix3f(jointMv);var inv2=new org.joml.Matrix3f(hl2).invert();var tip=new Vector3f(world.transform(new Vector3f(extMin,0,0))).add(world.transfer).sub(jointMv.transfer);inv2.transform(tip);tip.mul(hl2.getColumn(0,new Vector3f()).length());
      jitterWindow.add(tip);
      if(jitterWindow.size()>=120){var mean=new Vector3f();for(var v:jitterWindow)mean.add(v);mean.div(jitterWindow.size());double var2=0;for(int i=1;i<jitterWindow.size();i++)var2+=jitterWindow.get(i).distanceSquared(jitterWindow.get(i-1));
        org.apache.logging.log4j.LogManager.getLogger(FieldPartyProp.class).info("JitterDiag spec={} rigidAlpha={} frame-to-frame RMS change of the tip in the hand frame={} units over {} frames",specName,rigidAlpha,String.format("%.3f",Math.sqrt(var2/(jitterWindow.size()-1))),jitterWindow.size());jitterWindow.clear();}
    }
    if(LOCAL_ROLL!=0||LOCAL_FLIP){ // review aid: rotate the prop in its own (native part) frame about the blade axis (local Z) and/or flip it end for end (180 degrees about local X)
      var local=new org.joml.Matrix3f().rotationZ((float)Math.toRadians(LOCAL_ROLL));if(LOCAL_FLIP)local.mul(new org.joml.Matrix3f().rotationX((float)Math.PI));
      world.set(new org.joml.Matrix3f(world).mul(local));}
    if(correctable){ // pose-correction diagnostic: tip and HD fist point in the model's own (root) frame, units of the native model, so the Pose Lab and the field can be compared numerically
      GsGetLw(model.coord2_14,diagRoot);var inv=new org.joml.Matrix3f(diagRoot).invert();
      var butt=new Vector3f(world.transform(new Vector3f(extMin,0,0))).add(world.transfer).sub(diagRoot.transfer);inv.transform(butt);
      var tip=new Vector3f(world.transform(new Vector3f(extMax,0,0))).add(world.transfer).sub(diagRoot.transfer);inv.transform(tip);
      var fist=new Vector3f();if(handPart>=0&&handJoint>=0&&body.jointWorld(handJoint,model,jointMv))fist.set(jointMv.transform(new Vector3f(handPoint)).add(jointMv.transfer)).sub(diagRoot.transfer);inv.transform(fist);
      diag=new float[]{tip.x,tip.y,tip.z,butt.x,butt.y,butt.z,fist.x,fist.y,fist.z};
      if(Boolean.getBoolean("fieldparty.correctDiag")&&(queuedFrames%40==0))org.apache.logging.log4j.LogManager.getLogger(FieldPartyProp.class).info("PoseCorrectDiag spec={} anim={} corrected={} tip=({},{},{}) butt=({},{},{}) fist=({},{},{})",specName,animation,snap!=null,String.format("%.2f",tip.x),String.format("%.2f",tip.y),String.format("%.2f",tip.z),String.format("%.2f",butt.x),String.format("%.2f",butt.y),String.format("%.2f",butt.z),String.format("%.2f",fist.x),String.format("%.2f",fist.y),String.format("%.2f",fist.z));
    }
    final var animCorr=body.activeAnimCorrection();
    if(animCorr!=null&&animCorr.latestWeaponEval().active&&body.rig()!=null
      &&(animCorr.weaponSha.isEmpty()||animCorr.weaponSha.equalsIgnoreCase(this.manifestSha))){
      final var we=animCorr.latestWeaponEval();
      if(!we.visible)return false;
      final var p0=new Vector3f();final var r0=new org.joml.Matrix3f();
      final var p1=new Vector3f();final var r1=new org.joml.Matrix3f();
      resolveAnimCorrWeapon(we.k0,animCorr.handJointIndex,body,model,p0,r0);
      if(we.t<=1e-4f){p1.set(p0);r1.set(r0);}
      else if(we.t>=1f-1e-4f){resolveAnimCorrWeapon(we.k1,animCorr.handJointIndex,body,model,p0,r0);p1.set(p0);r1.set(r0);}
      else{resolveAnimCorrWeapon(we.k1,animCorr.handJointIndex,body,model,p1,r1);p0.lerp(p1,we.t);
        final var q0=new org.joml.Quaternionf().setFromNormalized(r0);final var q1=new org.joml.Quaternionf().setFromNormalized(r1);
        r0.set(q0.slerp(q1,we.t));}
      if(we.affectPos){if(we.weight>=1f-1e-4f)world.transfer.set(p0);else world.transfer.lerp(p0,we.weight);}
      if(we.affectRot){if(we.weight>=1f-1e-4f)world.set(r0);
        else{final var qCur=new org.joml.Quaternionf().setFromNormalized(new org.joml.Matrix3f(world));final var qAuth=new org.joml.Quaternionf().setFromNormalized(r0);world.set(new org.joml.Matrix3f().set(qCur.slerp(qAuth,we.weight)));}}
    }else if(body.studioPose()!=null&&body.studioPose().weapon()!=null&&body.studioPoseBlend()>0f&&body.rig()!=null){
      final var sp=body.studioPose();final var wp=sp.weapon();final float t=body.studioPoseBlend();
      if(!wp.visible()&&t>=0.5f)return false;
      final float scale=body.rig().scale();
      final org.joml.Matrix3f authoredRot;
      final Vector3f authoredPos;
      if(sp.weaponHandJoint()>=0&&body.jointWorld(sp.weaponHandJoint(),model,jointMv)){
        final var handRot=new org.joml.Matrix3f(jointMv).scale(1f/scale);
        authoredRot=handRot.mul(sp.weaponHandRelRot());
        authoredPos=jointMv.transform(body.rig().pivotOf(sp.weaponHandJoint()).add(sp.weaponHandRelPosM())).add(jointMv.transfer);
      }else{
        GsGetLw(model.coord2_14,diagRoot);
        final var rSrc=new org.joml.Matrix3f().rotationX((float)Math.toRadians(wp.euler()[0])).mul(new org.joml.Matrix3f().rotationY((float)Math.toRadians(wp.euler()[1]))).mul(new org.joml.Matrix3f().rotationZ((float)Math.toRadians(wp.euler()[2])));
        final var flip=new org.joml.Matrix3f().scaling(1f,-1f,-1f);
        authoredRot=new org.joml.Matrix3f(diagRoot).mul(new org.joml.Matrix3f(flip).mul(rSrc).mul(flip));
        authoredPos=new Vector3f(wp.posM()[0]*scale,-wp.posM()[1]*scale,-wp.posM()[2]*scale);
        body.offsetStudioWeapon(authoredPos);
        diagRoot.transform(authoredPos).add(diagRoot.transfer);
      }
      if(t>=1f-1e-6f){world.set(authoredRot);world.transfer.set(authoredPos);}
      else{final var qCur=new org.joml.Quaternionf().setFromNormalized(new org.joml.Matrix3f(world));final var qAuth=new org.joml.Quaternionf().setFromNormalized(authoredRot);world.set(new org.joml.Matrix3f().set(qCur.slerp(qAuth,t)));world.transfer.lerp(authoredPos,t);}
    }
    if(this.lavitzSpearPose != null) {
      this.lavitzSpearPose.placeWeapon(model, body, jointMv, jointMv2, world);
    }
    if(FieldPartyModel.standardRender) {
      GsGetLw(model.coord2_14,rootMv);
      standardWorld.set(world).setTranslation(world.transfer);
      final var queued = twoPart == null
        ? legend.game.combat.trellis.HdLighting.queueStandardRigidProp(RENDERER,object,standardWorld,rootMv,propRotation)
        : legend.game.combat.trellis.HdLighting.queueStandard(RENDERER,object,standardWorld,rootMv);
      queued.texture(texture,0).depthOffset(HdRenderContext.depthOffset(model));
      queuedFrames++;
      return true;
    }
    HdRenderContext.applyLegacyTmd(RENDERER.queueModel(object,world,QueuedModelTmd.class).texture(texture,0),model);
    queuedFrames++;return true;
  }
  /** Bow frame from the two native limb parts: origin = midpoint of the part origins, axis = lower tip -> upper tip, belly = mean limb belly direction made orthogonal to the axis, third axis = belly x axis. */
  private boolean twoPartFrame(Model124 model){
    int a=twoPart[0],b=twoPart[1];if(model.modelParts_00.length<=Math.max(a,b))return false;
    GsGetLw(model.modelParts_00[a].coord2_04,partA);GsGetLw(model.modelParts_00[b].coord2_04,partB);
    var tipA=new Vector3f(partA.transform(new Vector3f(tipLocal))).add(partA.transfer);var tipB=new Vector3f(partB.transform(new Vector3f(tipLocal))).add(partB.transfer);
    var axis=new Vector3f(tipA).sub(tipB);if(axis.lengthSquared()<1e-6f)return false;axis.normalize();
    var belly=new Vector3f(partA.transform(new Vector3f(bellyA))).add(new Vector3f(partB.transform(new Vector3f(bellyB))));
    belly.fma(-belly.dot(axis),axis);if(belly.lengthSquared()<1e-6f)return false;belly.normalize();
    var third=new Vector3f(belly).cross(axis);
    world.set(new org.joml.Matrix3f(belly.x,belly.y,belly.z,axis.x,axis.y,axis.z,third.x,third.y,third.z));
    world.transfer.set(new Vector3f(partA.transfer).add(partB.transfer).mul(0.5f));return true;
  }
  /** The live correction that applies to this frame: same binding identity (spec + native sha), the object's current native animation is listed, and the spear is in the lowered carry (never relies on spear orientation alone). */
  private PoseCorrections.Snapshot activeCorrection(){
    var s=correctable?PoseCorrections.find(specName,nativeShaName,animation):PoseCorrections.current();
    if(correctable&&s==null)s=PoseCorrections.current();
    if(s==null||(!correctable&&(!hasPose||upright))){armed=false;haveLock=false;return null;}
    if(s.matches(specName,nativeShaName,animation)){armed=true;return s;}
    // lock-after: once the reference animation has been shown, the corrections stay on for later lowered-carry animations
    return armed&&s.weapon()!=null&&s.weapon().lockAfter()&&s.identity(specName,nativeShaName)?s:null;
  }
  private Vector3f jointOrigin(FieldPartyRigSkin rig,String name,MV mv){int j=rig.jointIndex(name);if(j<0)return null;rig.jointWorld(j,rootMv,mv);return new Vector3f(mv.transfer);}
  /** Called by the rig after its first pass: anatomical arm corrections. World frame vectors; each rotation is converted to the native model frame (conjugated by the model root) before the rig applies it about that joint's own pivot. Signs: abduction + swings the upper arm toward the outside of the body, flexion + toward the front, elbow flexion + closes the elbow, rotations are right-handed about the limb. */
  private org.joml.Matrix3f[] armCorrections(FieldPartyRigSkin rig,Model124 model){
    var snap=activeCorrection();
    if(snap==null||(snap.left().isZero()&&snap.right().isZero()))return null;
    GsGetLw(model.coord2_14,rootMv);var root3=new org.joml.Matrix3f(rootMv);var inv=new org.joml.Matrix3f(root3).invert();
    var front=new Vector3f(rootMv.transform(new Vector3f(0,0,-1))).normalize();var up=new Vector3f(rootMv.transform(new Vector3f(0,-1,0))).normalize();
    var out=new org.joml.Matrix3f[rig.joints()];var mv=new MV();
    var ls=jointOrigin(rig,"LeftArm",mv);var rs=jointOrigin(rig,"RightArm",mv);if(ls==null||rs==null)return null;
    for(int side=0;side<2;side++){
      var a=side==0?snap.left():snap.right();if(a.isZero())continue;
      String p=side==0?"Left":"Right";var s=side==0?ls:rs;var other=side==0?rs:ls;
      var e=jointOrigin(rig,p+"ForeArm",mv);var w=jointOrigin(rig,p+"Hand",mv);if(e==null||w==null)continue;
      var outward=new Vector3f(s).sub(other).normalize();
      var r=ArmPose.solve(s,e,w,outward,front,up,a);
      out[rig.jointIndex(p+"Arm")]=new org.joml.Matrix3f(inv).mul(r[0]).mul(root3);
      out[rig.jointIndex(p+"ForeArm")]=new org.joml.Matrix3f(inv).mul(r[1]).mul(root3);
      out[rig.jointIndex(p+"Hand")]=new org.joml.Matrix3f(inv).mul(r[2]).mul(root3);
    }
    return out;
  }
  public void delete(){object.delete();texture.delete();}
}
