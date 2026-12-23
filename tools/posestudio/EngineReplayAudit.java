package legend.game.posestudio;

import java.nio.file.*;
import legend.core.gte.GsCOORDINATE2;
import legend.core.gte.ModelPart10;
import legend.game.types.Model124;
import legend.game.submap.fieldparty.FieldPartyRigSkin;
import legend.game.submap.fieldparty.BattleAnimationCorrection;
import legend.game.submap.fieldparty.FieldAnimationCorrection;
import org.joml.Matrix3f;

/** Optional offline cross-check. Compile separately against Engine classes first.
 * No renderer, deployment, file exports or correction writes. */
public final class EngineReplayAudit {
  private static final String[] BODY_JOINTS = {
      "Hips", "Spine", "Spine1",
      "LeftArm", "RightArm", "LeftForeArm", "RightForeArm", "LeftHand", "RightHand",
      "LeftUpLeg", "RightUpLeg", "LeftLeg", "RightLeg", "LeftFoot", "RightFoot"
  };

  private static int samples,nativeSamples,poleChecks,bodyJointChecks,failures;
  private static double maxMatrix,maxRoot,maxNativeKey,maxNativeRoot,maxNativeSubframe;

  // The engine exposes the resulting local shift only to skinning. Read the
  // evaluated value here without running the renderer or adding production APIs.
  private static Object read(FieldPartyRigSkin rig,String field) throws Exception {
    var f=FieldPartyRigSkin.class.getDeclaredField(field);
    f.setAccessible(true);
    return f.get(rig);
  }

  private static Matrix3f[] mappings(StudioRig rig,StudioPose pose) {
    var rot=ReplaySampler.rotations(rig,pose.euler);
    for(int j=0;j<rot.length;j++) rot[j]=new Matrix3f().scaling(1,-1,-1).mul(rot[j]);
    return rot;
  }

  public static void main(String[] args) throws Exception {
    String engine=System.getProperty("audit.engineHead","");
    if(!engine.matches("[0-9a-f]{40}")) throw new IllegalArgumentException("Missing Engine checkout hash");
    System.out.println("engine_head="+engine+" classes="+FieldPartyRigSkin.class.getProtectionDomain().getCodeSource().getLocation());
    System.out.println("Body joints (Hips/Spine/Spine1/arms/hands/legs/feet), strengths 0/.49/.50/1, full/linear/smoothstep, held/interpolated, clamped ends");
    if(args.length<2) throw new IllegalArgumentException("Specify calibrated field and battle clip paths");
    for(String arg:args) check(Path.of(arg));
    if(System.getenv("STUDIO_PARITY_MODELS")!=null) {
      Path files=StudioNativeReference.locateGameFiles();
      Path ai=Path.of(System.getenv("STUDIO_PARITY_MODELS"));
      var temp=Files.createTempDirectory("stage-one-engine-audit");
      System.setProperty("posestudio.importCharacterRoot",temp.toString());
      for(var family:legend.game.combat.hd.FieldFamilyCatalog.all()) {
        String id=family.character().split("-")[0];
        var glb=StudioCharacterGlb.read(ai.resolve(NineCharacterWorkflowTest.MODELS.get(id)));
        var resolutions=new StudioCharacterMapper.Resolutions();
        for(int root:glb.model.roots) if(glb.model.jointNames[root].contains("neutral_bone"))
          resolutions.confirm(StudioCharacterMapper.strayKey(glb.model.jointNames[root]));
        var mapping=StudioCharacterMapper.map(glb.model,resolutions);
        for(String target:new String[]{family.character(),id}) {
          var profile=StudioNativeProfiles.byId(target);
          var saved=StudioCharacterIntake.create(temp,glb,mapping,resolutions,profile,target);
          var cal=StudioCharacterIntake.calibrate(saved.dir,files,true,StudioCharacterCalibration.RepairMode.OFF,false);
          var dir=StudioCharacterIntake.calibratedRigDir(cal.intake().dir);
          var rig=new StudioRig(dir,cal.intake().id);
          var spec=StudioNativeClips.available(profile,files).getFirst();
          byte[] bytes=StudioNativeClips.generatedBytes(dir,rig,spec,profile,files,rig.character,null);
          check(rig,StudioClip.parse(rig,new String(bytes,java.nio.charset.StandardCharsets.UTF_8)));
        }
      }
    }
    System.out.println("pole_checks="+poleChecks+" body_joint_checks="+bodyJointChecks+" decoded_samples="+nativeSamples+" input_key_matrix_gap="+maxNativeKey+
        " input_subframe_matrix_gap="+maxNativeSubframe+" input_root_gap="+maxNativeRoot);
    System.out.println("samples="+samples+" peak_matrix="+maxMatrix+" peak_root_m="+maxRoot+" failures="+failures);
    if(failures!=0) throw new AssertionError(failures+" parity mismatches");
  }

  private static void check(Path path) throws Exception {
    var dir=path.getParent().getParent().resolve("rig");
    var rig=new StudioRig(dir,dir.getParent().getParent().getParent().getFileName().toString());
    var clip=StudioClip.parse(rig,Files.readString(path));
    check(rig,clip);
  }

  // This is an audit input conversion, before Studio interpolates corrections.
  // Normalize in double precision so a near-vertical Y does not get rounded
  // onto the Euler pole. Verify the round trip before comparing either evaluator.
  private static float[] decodedEuler(Matrix3f input) {
    var q=new org.joml.Quaterniond().setFromNormalized(input).normalize();
    var m=new org.joml.Matrix3d().set(q);
    double cosY=Math.hypot(m.m00(),m.m10());
    double y=Math.atan2(m.m20(),cosY);
    double x=cosY>1e-10?Math.atan2(-m.m21(),m.m22()):Math.atan2(m.m12(),m.m11());
    double z=cosY>1e-10?Math.atan2(-m.m10(),m.m00()):0;
    return new float[]{(float)Math.toDegrees(x),(float)Math.toDegrees(y),(float)Math.toDegrees(z)};
  }

  private record Decoded(Matrix3f[] maps,org.joml.Vector3f translation,StudioClip input) {}

  // Decode original channels, including BPE, before touching a Studio sample.
  // The Engine converts native ZYX part rotations and bind bases into mappings.
  private static Decoded[] decode(StudioRig rig,StudioClip clip,FieldPartyRigSkin skin,Model124 model,
                                  int hips,float[] grid) throws Exception {
    var file=NativeMotion.sourceFile(rig,clip);
    if(file==null) throw new AssertionError("Missing native input "+clip.clipSha);
    byte[] raw=Files.readAllBytes(file);
    if(!StudioCharacterGlb.sha256(raw).equals(clip.clipSha)) throw new AssertionError("Native hash");
    var data=new legend.game.unpacker.FileData(raw);
    if(data.readInt(4)==0x1a455042) data=new legend.game.unpacker.FileData(
        legend.game.unpacker.BpeDecoder.decompress(data,16*1024*1024));
    var anim=new legend.game.types.TmdAnimationFile(data);
    if(anim.totalFrames_0e!=clip.totalFrames || anim.partTransforms_10.length!=clip.keyframeCount())
      throw new AssertionError("Native key count");
    model.modelParts_00=new ModelPart10[anim.modelPartCount_0c];
    for(int i=0;i<model.modelParts_00.length;i++) {
      model.modelParts_00[i]=new ModelPart10();
      model.modelParts_00[i].coord2_04=new GsCOORDINATE2();
    }
    var result=new Decoded[grid.length];
    float[] output=new float[16*rig.vertexCount];
    for(int index=0;index<grid.length;index++) {
      float key=Math.clamp(grid[index],0f,clip.keyframeCount()-1f);
      int first=(int)key, next=Math.min(first+1,clip.keyframeCount()-1);
      float t=key-first;
      for(int part=0;part<model.modelParts_00.length;part++) {
        var a=anim.partTransforms_10[first][part];
        var b=anim.partTransforms_10[next][part];
        var coord=model.modelParts_00[part].coord2_04.coord;
        coord.set(new org.joml.Quaternionf(a.quat).slerp(b.quat,t));
        coord.transfer.set(a.translate_06).lerp(b.translate_06,t);
      }
      skin.apply(model,output);
      var maps=new Matrix3f[rig.jointCount];
      for(int j=0;j<maps.length;j++) maps[j]=skin.jointMapping(j);
      var base=new StudioPose(rig.jointCount);
      clip.sample(key,base);
      var exported=mappings(rig,base);
      // Absolute native-part interpolation differs from interpolating exported
      // local Euler keys. Measure that gap separately from correction parity.
      double gap=distance(maps,exported);
      if(t==0) {
        maxNativeKey=Math.max(maxNativeKey,gap);
        if(gap>.003) throw new AssertionError("Native integer mapping gap "+gap);
      } else maxNativeSubframe=Math.max(maxNativeSubframe,gap);
      for(int j=0;j<maps.length;j++) {
        int parent=rig.parents[j];
        var local=(parent<0 ? new Matrix3f().scaling(1,-1,-1) : new Matrix3f(maps[parent]).transpose()).mul(maps[j]);
        var frame=rig.frame(j);
        base.euler[j]=decodedEuler(new Matrix3f(frame).transpose().mul(local).mul(frame));
      }
      double roundTrip=distance(maps,mappings(rig,base));
      if(roundTrip>2e-4) throw new AssertionError("Decoded input conversion "+roundTrip);
      var delta=skin.nativeHipsDelta(model).div(skin.scale());
      float[] root={delta.x,-delta.y,-delta.z};
      for(int i=0;i<3;i++) {
        double rootGap=Math.abs(root[i]-base.rootOffset[i]);
        maxNativeRoot=Math.max(maxNativeRoot,rootGap);
        if(rootGap>.00006) throw new AssertionError("Native root gap "+rootGap);
      }
      base.rootOffset=root;
      // Freeze the decoded input just for this sample. Keep the original key
      // position for the correction evaluator, including between keys.
      var input=StudioAnimDiagnostics.snapshot(clip);
      input.keyframes.get(first).pose.set(base);
      input.keyframes.get(next).pose.set(base);
      result[index]=new Decoded(maps,new org.joml.Vector3f(model.modelParts_00[hips].coord2_04.coord.transfer),input);
    }
    return result;
  }

  private static double distance(Matrix3f[] a,Matrix3f[] b) {
    double peak=0;
    for(int j=0;j<a.length;j++) for(int i=0;i<9;i++)
      peak=Math.max(peak,Math.abs(a[j].get(i/3,i%3)-b[j].get(i/3,i%3)));
    if(!Double.isFinite(peak)) throw new AssertionError("Invalid matrix");
    return peak;
  }

  private static void check(StudioRig rig,StudioClip clip) throws Exception {
    var dir=rig.rigDir;
    var bind=StudioNativeClips.Calibration.load(dir);
    float[] vertices=new float[16*rig.vertexCount];
    for(int i=0;i<rig.vertexCount;i++) {
      System.arraycopy(rig.restPositions,3*i,vertices,16*i,3);
      System.arraycopy(rig.restNormals,3*i,vertices,16*i+4,3);
    }
    var skin=new FieldPartyRigSkin(vertices,dir,rig.sourceSha);
    var model=new Model124("offline");
    int arm=rig.indexOf("RightForeArm"), pelvis=rig.indexOf("Hips");
    if(pelvis<0 || rig.parents[pelvis]>=0 || arm<0) throw new AssertionError("Expected Hips root and forearm");
    java.util.List<Integer> bodyIndices = new java.util.ArrayList<>();
    for(String name : BODY_JOINTS) {
      int idx = rig.indexOf(name);
      if(idx >= 0) bodyIndices.add(idx);
    }
    if(bodyIndices.size() < 12) throw new AssertionError("Expected >=12 representative body joints for "+rig.character+", got "+bodyIndices.size());
    bodyJointChecks += bodyIndices.size();
    // Engine RigBowBattleHdModel installs with false, RigBattleHdModel with true.
    var body=clip.isBattle()?legend.game.combat.hd.BattleCharacters.byId(rig.importedNativeCharacter):null;
    if(clip.isBattle() && (body==null || !body.nativeModelSha256().equals(clip.nativeModelSha)))
      throw new AssertionError("Unknown Engine body");
    boolean rootAllowed=!clip.isBattle() || !body.isBow();
    var flags=new ShadowReport();
    flags.skinConstraints(com.google.gson.JsonParser.parseString(Files.readString(dir.resolve("bind.json"))).getAsJsonObject());
    var anatomy=new Anatomy(rig,clip.fps,flags);
    anatomy.calibrate(clip,StudioAnimDiagnostics.Progress.NONE);
    var pose=clip.keyframes.getFirst().pose;
    var rot=rig.rotations(pose.euler);
    anatomy.sample(0,pose,rot,rig.positions(rot));
    // Synthetic bend toward each rig's calibrated pole must have positive
    // sign, and reversing the bend must never qualify as a reference.
    var ik=new StudioIK(rig);
    int checked=0;
    for(var limb:StudioIK.Limb.values()) {
      var chain=ik.chain(limb);
      if(chain==null) continue;
      var pole=ik.inferPoleDirection(limb,rig.pivots);
      var direction=new org.joml.Vector3f(chain.restDir1);
      var axis=new org.joml.Vector3f(pole).cross(direction);
      if(axis.lengthSquared()<1e-6) continue;
      axis.normalize();
      var u=new org.joml.Vector3f(direction).fma(.4f,pole).normalize();
      var v=new org.joml.Vector3f(direction).fma(-.4f,pole).normalize();
      var normal=new org.joml.Vector3f(u).cross(v).normalize();
      if(!Anatomy.forwardFlex(axis,normal) || Anatomy.forwardFlex(axis,normal.negate())
          || !(Anatomy.hinge(u,v,axis)>0)) throw new AssertionError("Pole orientation "+limb);
      checked++;
    }
    if(checked!=4) throw new AssertionError("Missing calibrated poles for "+rig.character);
    poleChecks+=checked;

    int before=samples;
    float last=clip.keyframeCount()-1;
    float[] grid={-1,0,.25f,.5f,.99f,1,1.25f,1.5f,1.75f,2,2.5f,last,last+1};
    var nativeInputs=decode(rig,clip,skin,model,bind.hipsPart(),grid);
    var hips=model.modelParts_00[bind.hipsPart()];
    for(int range=0;range<3;range++)
    for(float weight:new float[]{0,.49f,.5f,1}) for(boolean hold:new boolean[]{false,true})
      for(boolean root:new boolean[]{false,true}) {
        if(root && !rootAllowed) continue;
        var fixture=new StudioCorrectionLayer();
        fixture.holdPose=hold;
        fixture.strength=weight;
        fixture.blendRangeEnabled=range!=0;
        fixture.easing=range==1?StudioCorrectionLayer.Easing.LINEAR:StudioCorrectionLayer.Easing.SMOOTHSTEP;
        fixture.blendInStart=0; fixture.blendInEnd=1;
        fixture.blendOutStart=1; fixture.blendOutEnd=2;
        for(int k:new int[]{0,2}) {
          var key=new StudioCorrectionLayer.CorrectiveKeyframe(k,clip.keyframes.get(k).pose,rig.jointCount);
          for(int bIdx = 0; bIdx < bodyIndices.size(); bIdx++) {
            int j = bodyIndices.get(bIdx);
            key.activeJoints[j] = true;
            if(j == pelvis) {
              key.pose.euler[j][1] = wrap180(key.pose.euler[j][1] + (k == 0 ? -17f : 26f));
            } else if(j == arm) {
              key.pose.euler[j][0] = wrap180(key.pose.euler[j][0] + (k == 0 ? 12f : -23f));
            } else {
              int axis = bIdx % 3;
              float delta = k == 0 ? (9f + (bIdx % 5) * 3f) : -(11f + (bIdx % 4) * 4f);
              key.pose.euler[j][axis] = wrap180(key.pose.euler[j][axis] + delta);
            }
          }
          key.hasRootOffset=root;
          key.pose.rootOffset=new float[]{.01f,k==0?.03f:-.02f,-.02f};
          key.pose.ground=!clip.isBattle() && root && k==2;
          fixture.keyframes.add(key);
        }
        var replay=new ReplaySampler(rig,clip,fixture,null);
        if(replay.eligibility!=null || replay.support.root()!=rootAllowed || !replay.dropped.isEmpty())
          throw new AssertionError("Channel mask "+replay.eligibility+" "+replay.dropped);
        var json=StudioProjectIO.buildCorrectionPackage(rig,clip,fixture,null,StudioCorrectionLayer.Scope.SELECTED_JOINTS);
        var battle=clip.isBattle()?BattleAnimationCorrection.loadText(json.toString(),"offline",skin,
            rig.importedNativeCharacter,rig.sourceSha,clip.nativeModelSha,null,rootAllowed):null;
        var field=clip.isBattle()?null:FieldAnimationCorrection.loadFromString("offline",json.toString(),skin,
            rig.sourceSha,rig.calibrationFingerprint);
        for(int idx=0;idx<grid.length;idx++) for(int track=0;track<2;track++) {
          float request=grid[idx], key=Math.clamp(request,0f,last);
          var decoded=nativeInputs[idx];
          var base=new StudioPose(rig.jointCount);
          var out=new StudioPose(rig.jointCount);
          var m=new Matrix3f[rig.jointCount];
          if(track==0) {
            clip.sample(key,base);
            replay.sample(request,out);
            m=mappings(rig,base);
            var ref=bind.hipsReference();
            hips.coord2_04.coord.transfer.set((float)ref[0],(float)ref[1],(float)ref[2])
                .add(base.rootOffset[0]*skin.scale(),-base.rootOffset[1]*skin.scale(),-base.rootOffset[2]*skin.scale());
          } else {
            decoded.input.sample(key,base);
            new ReplaySampler(rig,decoded.input,fixture,null).sample(request,out);
            for(int j=0;j<m.length;j++) m[j]=new Matrix3f(decoded.maps[j]);
            hips.coord2_04.coord.transfer.set(decoded.translation);
            nativeSamples++;
          }
          float engineWeight=field!=null?field.blendWeightAt(key):battle.blendWeightAt(key);
          if(Math.abs(engineWeight-fixture.blendWeightAt(key))>1e-6) throw new AssertionError("Blend mismatch");
          skin.clearVisualRootShift();
          if(field!=null) field.evaluate(key,skin,m);
          else {
            battle.applyOverride(key,skin,m);
            battle.applyRoot(key,skin,model);
          }
          var expected=mappings(rig,out);
          double matrixError=distance(m,expected);
          maxMatrix=Math.max(maxMatrix,matrixError);
          for(int i=0;i<3;i++) {
            float shift=(float)read(skin,"studioShift"+"XYZ".charAt(i));
            maxRoot=Math.max(maxRoot,Math.abs(base.rootOffset[i]+shift-out.rootOffset[i]));
          }
          if(matrixError>2e-4 || !(maxRoot<=1e-5) || (boolean)read(skin,"studioGround")!=out.ground) {
            failures++;
            if(failures<25) {
              int worst=0;
              double error=0;
              for(int j=0;j<m.length;j++) {
                double value=distance(new Matrix3f[]{m[j]},new Matrix3f[]{expected[j]});
                if(value>error) { worst=j; error=value; }
              }
              System.out.println("Mismatch "+rig.importedNativeCharacter+" key="+request+" weight="+weight+" held="+hold+
                  " root="+root+" track="+track+" range="+range+" matrix="+matrixError+" rootError="+maxRoot+
                  " grounded="+out.ground+" peak="+rig.names[worst]+" pelvis="+java.util.Arrays.toString(out.euler[pelvis])+
                  " arm="+java.util.Arrays.toString(out.euler[arm]));
            }
          }
          samples++;
        }
      }
    System.out.println(rig.importedNativeCharacter+" "+clip.clipSha+" "+(samples-before)+" bodyJoints="+bodyIndices.size()+" rootAllowed="+rootAllowed+" "+flags.coverage);
  }

  private static float wrap180(float deg) {
    float v = ((deg + 180f) % 360f + 360f) % 360f - 180f;
    return v == -180f ? 180f : v;
  }
}
