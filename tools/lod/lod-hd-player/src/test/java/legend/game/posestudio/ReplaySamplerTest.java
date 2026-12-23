package legend.game.posestudio;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReplaySamplerTest {
  private final StudioPose base = new StudioPose(1);
  private final StudioCorrectionLayer layer = new StudioCorrectionLayer();

  ReplaySamplerTest() {
    base.rootOffset[1] = .2f;
    for(int i : new int[]{0,2}) {
      var k = new StudioCorrectionLayer.CorrectiveKeyframe(i, base, 1);
      k.hasRootOffset = true;
      k.pose.ground = i == 2;
      k.pose.rootOffset[1] = .03f;
      layer.keyframes.add(k);
    }
  }

  private StudioPose sample(String family, String domain, float key, float weight) {
    var keys = List.of(new StudioClip.Keyframe(0,0,base,false), new StudioClip.Keyframe(1,1,base,false),
        new StudioClip.Keyframe(2,2,base,false));
    var clip = new StudioClip(family,"","","","","",0,0,0,6,15,domain,"","","",keys);
    layer.strength = weight;
    var out = new StudioPose(1);
    new ReplaySampler(null,clip,layer,null,new ReplaySupport(true,false,true,true,""),null).sample(key,out);
    assertTrue(base.ground);
    assertEquals(.2f,base.rootOffset[1]);
    return out;
  }

  @Test void backwardFirstKeyCannotSetTheHingeSign() {
    for(int side:new int[]{-1,1}) {
      var prior=new org.joml.Vector3f(side,0,0);
      var backward=new org.joml.Vector3f(-side,0,0);
      assertFalse(Anatomy.forwardFlex(prior,backward));
      assertTrue(Anatomy.forwardFlex(prior,new org.joml.Vector3f(side,0,0)));
      assertFalse(Anatomy.forwardFlex(new org.joml.Vector3f(),prior));
    }
  }

  @Test void preSunkFootAndHighContactLoad() {
    var shadow=new ShadowReport();
    for(int k=0;k<1500;k++) shadow.event("BODY_INTERSECTION","arm",k,.03);
    SoleTrack.segment("foot",new double[2],new double[2],
        new double[][]{{-.04,-.06,-.04},{-.03,-.03,-.03}},15,shadow);
    assertEquals(.06,shadow.events.get("GROUND_PENETRATION/foot/0"),1e-8);
    assertEquals(988,shadow.contactDropped);
    assertEquals(0,shadow.dropped);
    assertFalse(shadow.cacheable());
  }

  @Test void conflictingEvidenceStaysInPrimaryGroup() {
    var finding=new StudioAnimDiagnostics.Finding(StudioAnimDiagnostics.Code.ROTATION_STEP,
        7,8,8,0,"hand","arm",171,170,"degrees","witness");
    for(String code:List.of("MOTION_DIVERGENCE","PATH_REVIEW")) {
      var shadow=new ShadowReport();
      shadow.event(code,"other",8,1);
      shadow.event(code,"hand",9,1);
      shadow.attribute(finding,"NATIVE_SUPPORTED");
      assertEquals(1,shadow.sources.size());
      shadow.sources.clear();
      shadow.event(code,"hand",8,1);
      shadow.attribute(finding,"NATIVE_SUPPORTED");
      assertTrue(shadow.sources.isEmpty());
      shadow.recordAngularMatch(finding,"NATIVE_SUPPORTED");
      assertNull(shadow.collapsedCause(finding));
      assertEquals("ANGLE_MATCH_REVIEW_REQUIRED",shadow.sources.get(finding.id()));
    }
  }

  @Test void failedShadowPreservesLegacyAndCancellationIsDistinct() {
    var result=new StudioAnimDiagnostics.Result();
    result.fingerprint="legacy";
    result.analysisFingerprint="not reusable";
    var finding=new StudioAnimDiagnostics.Finding(StudioAnimDiagnostics.Code.ROTATION_STEP,
        7,8,8,0,"hand","arm",171,170,"degrees","witness");
    result.findings.add(finding);
    StudioAnimDiagnostics.guardedShadow(result,null,()->{throw new com.google.gson.JsonParseException("injected");});
    assertTrue(result.complete);
    assertEquals("legacy",result.fingerprint);
    assertEquals(List.of(finding),result.findings);
    assertTrue(result.shadow.coverage.contains("SHADOW_FAILED"));
    assertTrue(result.analysisFingerprint.isEmpty());
    StudioAnimDiagnostics.guardedShadow(result,null,()->{throw new java.util.concurrent.CancellationException();});
    assertFalse(result.complete);
  }

  @Test void skinConstraintsAreExplicit() {
    var shadow=new ShadowReport();
    shadow.skinConstraints(com.google.gson.JsonParser.parseString("""
        {"foot_plant":{},"joint_limits":[{"joint":2}]}
        """).getAsJsonObject());
    assertTrue(shadow.coverage.containsAll(List.of("FOOT_PLANT_UNMODELED","JOINT_CAPS_UNMODELED","ROOT_CONTACT_INELIGIBLE")));
  }

  @Test void interpolatedHipsRetainRotationNearBothEulerPoles() {
    for(float sign:new float[]{-1,1}) {
      for(var key:layer.keyframes) {
        key.activeJoints[0]=true;
        key.pose.euler[0]=new float[]{90,sign*(89.88f+.05f*key.keyPos),74};
      }
      var out=sample("meru","field",1,1);
      var e=out.euler[0];
      var actual=StudioRig.eulerMatrix(e[0],e[1],e[2]);
      var expected=StudioRig.eulerMatrix(90,sign*89.93f,74);
      assertTrue(expected.equals(actual,2e-5f),java.util.Arrays.toString(e));
    }
  }

  @Test void fieldSwitches() {
    for(String family : List.of("dart","lavitz","shana","rose","haschel","albert","meru","kongol","miranda")) {
      assertEquals(.23f,sample(family,"field",0,1).rootOffset[1],1e-6);
      assertFalse(sample(family,"field",1,.49f).ground);
      assertTrue(sample(family,"field",1,.50f).ground);
      assertFalse(sample(family,"field",.99f,1).ground);
    }
    layer.holdPose = true;
    assertFalse(sample("dart","field",1.5f,1).ground);
    layer.keyframes.forEach(k -> k.hasRootOffset=false);
    assertFalse(sample("dart","field",2,1).ground);
  }

  @Test void gripPreservedOnUncorrectedClipsAndOmittedOnlyOnCorrectedUnsupportedPropOrFieldRoot() {
    var keys = List.of(new StudioClip.Keyframe(0,0,base,false), new StudioClip.Keyframe(1,1,base,false),
        new StudioClip.Keyframe(2,2,base,false));
    var battleClip = new StudioClip("meru","","","","","",0,0,0,6,15,"battle","","","",keys);
    var fieldClip = new StudioClip("meru","","","","","",0,0,0,6,15,"field","","","",keys);
    var ctxWithGrip = new StudioAnimDiagnostics.Context(null, new StudioAnimDiagnostics.GripReference("RightHand", new float[]{0,0,0}));
    var noWeaponSupport = new ReplaySampler(null, battleClip, layer, null, new ReplaySupport(true, false, true, false, ""), null);
    var fieldRootSampler = new ReplaySampler(null, fieldClip, layer, null, new ReplaySupport(true, true, true, true, ""), null);
    // Uncorrected clips always preserve grip check (M2).
    assertFalse(StudioDiagnosticsPanel.shouldOmitGrip(false, ctxWithGrip, noWeaponSupport));
    assertFalse(StudioDiagnosticsPanel.shouldOmitGrip(false, ctxWithGrip, fieldRootSampler));
    // Corrected clips omit grip when weapon replay is unsupported or field root shift is active.
    assertTrue(StudioDiagnosticsPanel.shouldOmitGrip(true, ctxWithGrip, noWeaponSupport));
    assertTrue(StudioDiagnosticsPanel.shouldOmitGrip(true, ctxWithGrip, fieldRootSampler));
    // Without a grip reference, nothing is omitted.
    assertFalse(StudioDiagnosticsPanel.shouldOmitGrip(true, StudioAnimDiagnostics.Context.none(), noWeaponSupport));
  }

  @Test void defaultWeaponModeWithoutAPropOmitsNothingButAnAuthoredWeaponStillDoes() {
    var keys = List.of(new StudioClip.Keyframe(0,0,base,false), new StudioClip.Keyframe(1,1,base,false),
        new StudioClip.Keyframe(2,2,base,false));
    var battle = new StudioClip("meru","","","","","",0,0,0,6,15,"battle","","","",keys);
    var support = new ReplaySupport(true, false, true, false, "");
    layer.keyframes.forEach(k -> { k.pose.ground = false; k.weaponAttachMode = StudioCorrectionLayer.WeaponAttachMode.HAND_RELATIVE; });
    assertEquals(List.of(), List.copyOf(new ReplaySampler(null, battle, layer, null, support, null).dropped));
    layer.keyframes.getFirst().hasWeaponPos = true;
    assertEquals(List.of("weapon position"), List.copyOf(new ReplaySampler(null, battle, layer, null, support, null).dropped));
  }

  @Test void absoluteBattleAndBowWithoutProp() {
    for(String name : List.of("meru","shana","miranda")) {
      var p = sample(name,"battle",2,1);
      assertEquals(name.equals("meru") ? .03f : .2f,p.rootOffset[1],1e-6);
      assertFalse(p.ground);
    }
  }
}
