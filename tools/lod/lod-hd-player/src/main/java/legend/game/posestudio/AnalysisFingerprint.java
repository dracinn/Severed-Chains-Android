package legend.game.posestudio;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.HexFormat;

/** Length-prefixed UTF8 and big-endian IEEE 754, canonical NaNs and zero. */
final class AnalysisFingerprint {
  private final MessageDigest hash;
  AnalysisFingerprint() {
    try { hash = MessageDigest.getInstance("SHA-256"); }
    catch(NoSuchAlgorithmException e) { throw new AssertionError(e); }
  }
  void put(int n) {
    hash.update((byte)(n >>> 24)); hash.update((byte)(n >>> 16));
    hash.update((byte)(n >>> 8)); hash.update((byte)n);
  }
  void put(String s) {
    if(s == null) { put(-1); return; }
    byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
    put(bytes.length); hash.update(bytes);
  }
  void floats(float[] values) {
    put(values.length);
    for(float v : values) put(Float.floatToIntBits(v == 0 ? 0 : v));
  }
  void ints(int[] values) { put(values.length); for(int v : values) put(v); }
  String finish() { return HexFormat.of().formatHex(hash.digest()); }

  private void pose(StudioPose p) {
    put(p.euler.length);
    for(var e:p.euler) floats(e);
    floats(p.rootOffset); floats(p.weaponPos); floats(p.weaponEuler);
    put(p.ground?1:0); put(p.weaponVisible?1:0);
  }

  // Binary canonical form of the authored layer before support masking.
  // Keep even inactive values and sub-frame keys. Stable ordering retains ties.
  static String layer(StudioCorrectionLayer layer) {
    var h=new AnalysisFingerprint();
    h.floats(new float[]{layer.strength,layer.blendInStart,layer.blendInEnd,layer.blendOutStart,layer.blendOutEnd});
    h.put(layer.holdPose?1:0); h.put(layer.blendRangeEnabled?1:0); h.put(layer.easing.name());
    h.put(layer.keyframes.size());
    var keys=new java.util.ArrayList<>(layer.keyframes);
    keys.sort(java.util.Comparator.comparingDouble(k->k.keyPos));
    for(var k:keys) {
      h.floats(new float[]{k.keyPos});
      h.put(k.activeJoints.length);
      for(boolean active:k.activeJoints) h.put(active?1:0);
      h.put(k.hasRootOffset?1:0); h.put(k.hasWeaponPos?1:0); h.put(k.hasWeaponRot?1:0);
      h.put(k.weaponAttachMode.name()); h.floats(k.handRelPos); h.floats(k.handRelEuler);
      h.pose(k.pose);
    }
    return h.finish();
  }

  static String of(StudioRig rig, StudioClip clip, StudioAnimDiagnostics.Config config, String profile,
                   StudioAnimDiagnostics.Context ctx, StudioAnimDiagnostics.PoseSource src) throws java.io.IOException {
    var h = new AnalysisFingerprint();
    h.put("analysis-v3.1/flat-hypothesis/no-world/no-engine");
    h.put(StudioAnimDiagnostics.VERSION);
    h.put(src.mode()); h.put(src.layerIdentity());
    h.put(StudioCharacterGlb.sha256(java.nio.file.Files.readAllBytes(rig.rigDir.resolve("bind.json"))));
    var nativeFile=NativeMotion.sourceFile(rig,clip);
    h.put(nativeFile==null?null:StudioCharacterGlb.sha256(java.nio.file.Files.readAllBytes(nativeFile)));
    h.put(rig.rigFingerprint); h.put(rig.character); h.put(rig.importedNativeCharacter);
    h.put(rig.names.length); for(String name:rig.names) h.put(name);
    h.ints(rig.order());
    h.floats(new float[]{rig.forward.x,rig.forward.y,rig.forward.z});
    h.put(clip.totalFrames); h.put(clip.baseline); h.put(clip.battleClipType); h.put(clip.additionId);
    h.put(clip.keyframeCount());
    for(var key:clip.keyframes) {
      h.put(key.index); h.floats(new float[]{key.timeSec}); h.put(key.modified?1:0); h.pose(key.pose);
    }
    h.put(clip.usesDualQuaternionSkinning()?"DQS":"LBS");
    h.put(clip.fieldActorSlot()); h.put(clip.slot); h.put(clip.cut); h.put(clip.scene);
    h.put(config.toJson().toString());
    clip.hashOffsets(h);
    h.put(profile==null?"":profile); h.put(rig.calibrationFingerprint);
    h.put(clip.domain); h.put(clip.character); h.put(clip.nativeModelSha); h.put(clip.sourceSha);
    h.put(clip.clipSha); h.put(clip.keyframeFingerprint); h.put(Float.floatToIntBits(src.fps()));
    h.ints(rig.parents); h.ints(rig.indices); h.floats(rig.restPositions);
    h.ints(rig.skinJoints()); h.floats(rig.skinWeights());
    for(var p : rig.pivots) h.floats(new float[]{p.x,p.y,p.z});
    h.put(ctx.unmappedJoint() == null ? -1 : ctx.unmappedJoint().length);
    if(ctx.unmappedJoint() != null) for(boolean b : ctx.unmappedJoint()) h.put(b ? 1 : 0);
    if(ctx.grip() != null) { h.put(ctx.grip().handJoint()); h.floats(ctx.grip().handPoint()); }
    else h.put(null);
    if(src instanceof ReplaySampler s) {
      h.put(s.support.joints()?1:0); h.put(s.support.root()?1:0); h.put(s.support.weapon()?1:0);
      h.put(s.support.grounding()?1:0); h.put(s.eligibility == null ? 1 : 0);
      h.put(s.weapon==null?0:1);
      if(s.weapon != null) {
        var w=s.weapon;
        h.put(w.handJoint2); h.put(w.nativePart); h.put(w.imported?1:0); h.put(w.hasShaftFrame?1:0);
        h.floats(new float[]{w.shaftAxisSource.x,w.shaftAxisSource.y,w.shaftAxisSource.z});
        h.put(s.weapon.importId); h.put(s.weapon.attachMode); h.put(s.weapon.handJoint); h.put(s.weapon.manifestSha256);
        h.floats(s.weapon.sourcePositions); h.ints(s.weapon.indices); h.floats(s.weapon.handPoint); h.floats(s.weapon.handPoint2); }
    }
    var p = new StudioPose(rig.jointCount);
    for(int i=0; i<src.keyCount()*2-1; i++) {
      src.sample(i*.5f,p);
      for(var e : p.euler) h.floats(e);
      h.floats(p.rootOffset); h.floats(p.weaponPos); h.floats(p.weaponEuler);
      h.put(p.ground?1:0); h.put(p.weaponVisible?1:0);
    }
    return "v3:"+h.finish();
  }
}
