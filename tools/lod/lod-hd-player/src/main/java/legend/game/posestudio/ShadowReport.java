package legend.game.posestudio;

import java.io.IOException;
import java.util.*;
import org.joml.Vector3f;
import static java.lang.StrictMath.*;

/** Advisory evidence only. No repair eligibility is granted even on a complete run. */
final class ShadowReport {
  final SortedMap<String,Double> metrics=new TreeMap<>();
  final SortedMap<String,String> sources=new TreeMap<>();
  final SortedSet<String> coverage=new TreeSet<>();
  final SortedMap<String,Double> events=new TreeMap<>();
  final SortedSet<String> droppedChannels=new TreeSet<>();
  int dropped, contactDropped;
  private transient int contacts;
  private final transient Set<String> conflicts=new HashSet<>();

  boolean cacheable() {
    return dropped==0 && contactDropped==0 && Collections.disjoint(coverage,
        List.of("INVALID_SAMPLE","SHADOW_FAILED","COLLISION_CAPPED","SOURCE_INVALID"));
  }

  void channels(StudioAnimDiagnostics.PoseSource src) {
    if(src instanceof ReplaySampler sampler) {
      droppedChannels.addAll(sampler.dropped);
      coverage.add(sampler.eligibility==null && sampler.support.joints()?"REPLAY_EVALUATED":"PROJECT_ONLY");
      if(!sampler.gripObservable()) coverage.add("GRIP_UNOBSERVABLE");
    }
  }

  static ShadowReport failed(StudioAnimDiagnostics.PoseSource src,Exception failure) {
    var out=new ShadowReport();
    out.channels(src);
    out.coverage.add("SHADOW_FAILED");
    out.coverage.add("ERROR_"+failure.getClass().getSimpleName());
    return out;
  }

  void attribute(StudioAnimDiagnostics.Finding finding,String cause) {
    if(!conflicts(finding.jointName(),finding.startKey(),finding.endKey())) sources.put(finding.id(),cause);
  }

  // sources preserves angular provenance even when physical evidence vetoes collapse.
  void recordAngularMatch(StudioAnimDiagnostics.Finding finding,String cause) {
    attribute(finding,cause);
    sources.putIfAbsent(finding.id(),"ANGLE_MATCH_REVIEW_REQUIRED");
  }

  String collapsedCause(StudioAnimDiagnostics.Finding finding) {
    String cause=sources.get(finding.id());
    if(!"NATIVE_SUPPORTED".equals(cause) && !"NATIVE_DISCONTINUITY".equals(cause)) return null;
    // Older reports have no interval conflict index. Never hide a flagged witness.
    if(conflicts(finding.jointName(),finding.startKey(),finding.endKey())) return null;
    for(int k=finding.startKey();k<=finding.endKey();k++) {
      String suffix="/"+finding.jointName()+"/"+k;
      if(events.containsKey("MOTION_DIVERGENCE"+suffix) || events.containsKey("PATH_REVIEW"+suffix)) return null;
    }
    return cause;
  }

  boolean conflicts(String joint,int start,int end) {
    for(int k=start;k<=end;k++) if(conflicts.contains(joint+"/"+k)) return true;
    return false;
  }

  void skinConstraints(com.google.gson.JsonObject bind) {
    // Activation depends on runtime state. Configured constraints are sufficient
    // to withhold root/contact eligibility when the runtime state is unknown.
    if(bind.has("foot_plant")) coverage.add("FOOT_PLANT_UNMODELED");
    if(bind.has("joint_limits") && bind.getAsJsonArray("joint_limits").size()>0) coverage.add("JOINT_CAPS_UNMODELED");
    if(coverage.contains("FOOT_PLANT_UNMODELED") || coverage.contains("JOINT_CAPS_UNMODELED"))
      coverage.add("ROOT_CONTACT_INELIGIBLE");
  }
  private transient Map<String,Integer> spans=new HashMap<>();

  void event(String code,String joint,int k,double value) {
    if(!Double.isFinite(value)) { coverage.add("INVALID_SAMPLE"); return; }
    if(code.equals("MOTION_DIVERGENCE") || code.equals("PATH_REVIEW")) conflicts.add(joint+"/"+k);
    String id=code+"/"+joint+"/"+k;
    if(!events.containsKey(id)) {
      if(code.equals("BODY_INTERSECTION")) {
        if(contacts>=512) { contactDropped++; return; }
        contacts++;
      } else if(events.size()-contacts>=1024) { dropped++; return; }
    }
    events.put(id,value);
  }

  void sustain(String code,String joint,int k,double v,double threshold,int duration) {
    String id=code+"/"+joint;
    int n=v>threshold?spans.getOrDefault(id,0)+1:0;
    spans.put(id,n);
    if(code.equals("PATH_REVIEW") && n>=duration)
      for(int i=k-duration+1;i<=k;i++) conflicts.add(joint+"/"+i);
    if(n==duration) event(code,joint,k,v);
  }

  static ShadowReport scan(StudioAnimDiagnostics.Prepared prep, StudioClip clip, StudioAnimDiagnostics.PoseSource src,
                           StudioAnimDiagnostics.Result result, StudioAnimDiagnostics.Progress progress) throws IOException {
    var out=new ShadowReport();
    out.channels(src);
    out.coverage.add("PROP_GEOMETRY_UNKNOWN");
    out.coverage.add("STUDIO_ONLY");
    if(result.count(StudioAnimDiagnostics.Code.NONFINITE_POSE)>0 || result.count(StudioAnimDiagnostics.Code.NONFINITE_VERTEX)>0
        || src.keyCount()!=clip.keyframeCount() || src.keyCount()==0 || !(src.fps()>0)) {
      out.coverage.add("INVALID_SAMPLE");
      return out;
    }
    var rig=prep.rig;
    out.skinConstraints(com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(rig.rigDir.resolve("bind.json"))).getAsJsonObject());
    var replay=src instanceof ReplaySampler s?s:new ReplaySampler(rig,clip,null,null);
    if(replay.eligibility!=null) out.coverage.add("PROJECT_ONLY");
    if(!result.variant.equals("native") && !(src instanceof ReplaySampler)) out.coverage.add("GENERIC_PREVIEW");
    NativeMotion nativeMotion=null;
    try { nativeMotion=NativeMotion.load(rig,clip); }
    catch(IOException | IllegalArgumentException | IndexOutOfBoundsException e) { out.coverage.add("SOURCE_INVALID"); }
    var anatomy=new Anatomy(rig,src.fps(),out);
    if(nativeMotion!=null) anatomy.calibrate(clip,progress);
    var feet=new SoleTrack[prep.feet.length];
    for(int i=0;i<feet.length;i++) feet[i]=new SoleTrack(prep,prep.feet[i],src.keyCount());
    BodyContact contact=result.config.deepCollision
        ?new BodyContact(prep,progress,out,BodyContact.SAMPLE_LIMIT,BodyContact.CLIP_LIMIT):null;
    out.coverage.add(contact==null?"COLLISION_OFF":"COLLISION_QUARTER_KEYS");
    var p=new StudioPose(rig.jointCount);
    var skin=new float[rig.restPositions.length];
    boolean replayMath=src instanceof ReplaySampler || result.variant.equals("native");
    for(int k=0;k<src.keyCount();k++) {
      if(progress.cancelled() || Thread.currentThread().isInterrupted()) { result.complete=false; return null; }
      progress.update(.72+.25*k/src.keyCount(),"Advisory measurements · "+(k+1)+" / "+src.keyCount());
      if(replayMath) replay.sample(k,p);
      else src.sample(k,p);
      var rot=replayMath?ReplaySampler.rotations(rig,p.euler):rig.rotations(p.euler);
      var fk=clip.skinJointPositions(rig,rot,k);
      if(nativeMotion!=null) {
        try { nativeMotion.sample(k,p,fk,prep.restHeight,out); }
        catch(IOException e) { nativeMotion=null; }
      }
      anatomy.sample(k,p,rot,fk);
      rig.skin(rot,fk,skin,null,clip.usesDualQuaternionSkinning());
      float low=Float.POSITIVE_INFINITY;
      for(int i=1;i<skin.length;i+=3) low=min(low,skin[i]);
      for(var foot:feet) foot.record(k,skin,p,low);
      if(contact!=null && !contact.capped) {
        contact.sample(4*k,skin,fk);
        for(int sub=1;sub<4 && k+1<src.keyCount() && !contact.capped;sub++) {
          if(progress.cancelled() || Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
          float time=k+.25f*sub;
          if(replayMath) replay.sample(time,p);
          else src.sample(time,p);
          rot=replayMath?ReplaySampler.rotations(rig,p.euler):rig.rotations(p.euler);
          fk=clip.skinJointPositions(rig,rot,time);
          rig.skin(rot,fk,skin,null,clip.usesDualQuaternionSkinning());
          contact.sample(4*k+sub,skin,fk);
        }
      }
    }
    if(nativeMotion!=null) nativeMotion.finish(result,out);
    else out.coverage.add("NATIVE_UNAVAILABLE");
    for(var foot:feet) foot.finish(src.fps(),out);
    // Field actor travel and moving supports aren't supplied by a clip.
    // Battle clips without grounding can be measured in the local rest plane.
    if(!clip.isBattle() || feet.length!=2 || !feet[0].valid() || !feet[1].valid()
        || out.coverage.contains("ROOT_CONTACT_INELIGIBLE") || clip.keyframes.stream().anyMatch(k->k.pose.ground))
      out.coverage.add("GROUND_COVERAGE_UNKNOWN");
    else out.coverage.add("LOCAL_REST_PLANE");
    if(feet.length==2 && nativeMotion!=null) SoleTrack.airborne(feet[0],feet[1],clip,prep.restHeight,out);
    return out;
  }
}
