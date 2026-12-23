package legend.game.posestudio;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3f;
import legend.game.combat.hd.FieldFamilyCatalog;
import static java.lang.StrictMath.*;

/** Source evidence is independent of the selected correction layer. Never open a project-supplied absolute path. */
final class NativeMotion {
  private final StudioNativeClips.Calibration bind;
  private final StudioNativeReference.NativeClip raw;
  private final FieldFamilyCatalog.Form form;
  private int slot=-1;
  private final StudioRig rig;
  private final double[][] frames;
  private final double[][] errors, steps, net;
  private Quaterniond[] priorSteps;
  private double velocityPeak;
  private Quaterniond[] previous, actual;
  private double peak, rootPeak, pathPeak, sumSquares;
  private int paths;
  private final Map<Integer,Vector3d> origins = new TreeMap<>();
  private final StudioIK ik;

  static Path sourceFile(StudioRig rig, StudioClip c) throws IOException {
    Path files = StudioNativeReference.locateGameFiles();
    if(files == null || c.nativeAnimFile == null || c.fps != 15 || !rig.sourceSha.equals(c.sourceSha)
        || !rig.nativeModelSha.equals(c.nativeModelSha) && !ReplaySupport.familyFormAccepted(rig,c.nativeModelSha)
        || rig.imported && (!rig.rigFingerprint.equals(c.importedRigFingerprint())
          || !rig.calibrationFingerprint.equals(c.calibrationFingerprint()))) return null;
    String path = c.nativeAnimFile.replace('\\','/');
    int start = path.lastIndexOf("/files/");
    String relative = start < 0 ? path : path.substring(start+7);
    if(!relative.startsWith("characters/") && !relative.startsWith("SECT/")) return null;
    Path file = files.resolve(relative).normalize();
    if(!file.startsWith(files) || !Files.isRegularFile(file) || !file.toRealPath().startsWith(files.toRealPath())
        || Files.size(file) > 16777216) return null;
    return file;
  }

  static NativeMotion load(StudioRig rig, StudioClip c) throws IOException {
    Path file=sourceFile(rig,c);
    if(file==null) return null;
    var n = StudioNativeReference.readClip(file,0);
    if(!n.sha256.equals(c.clipSha) || n.totalFrames != c.totalFrames || n.keyCount()!=c.keyframeCount()
        || !StudioNativeClips.fingerprint(n).equals(c.keyframeFingerprint)) return null;
    var family = c.isBattle() ? null : FieldFamilyCatalog.forCharacter(rig.imported ? rig.importedNativeCharacter : rig.character);
    var form = family == null ? null : family.formByModel(c.nativeModelSha);
    if(!c.isBattle() && (form == null || form.parts()!=n.partCount)) return null;
    var b = StudioNativeClips.Calibration.load(rig.rigDir);
    if(!Arrays.equals(b.parents(),rig.parents) || !(b.scale()>0)) return null;
    var motion=new NativeMotion(rig,b,n,form);
    motion.slot=c.slot;
    return motion;
  }

  private NativeMotion(StudioRig rig, StudioNativeClips.Calibration bind, StudioNativeReference.NativeClip raw,
                       FieldFamilyCatalog.Form form) throws IOException {
    this.rig=rig; this.bind=bind; this.raw=raw; this.form=form;
    ik=new StudioIK(rig);
    frames=new double[rig.jointCount][9];
    errors=new double[rig.jointCount][raw.keyCount()];
    net=new double[rig.jointCount][raw.keyCount()];
    priorSteps=new Quaterniond[rig.jointCount];
    steps=new double[rig.jointCount][raw.keyCount()];
    part(bind.hipsPart());
    for(int j=0;j<rig.jointCount;j++) {
      part(bind.drivers()[j]);
      var f=rig.frame(j);
      for(int i=0;i<9;i++) frames[j][i]=f.get(i%3,i/3);
    }
  }

  private int part(int i) throws IOException {
    int p=form==null?i:form.nativePart(i);
    if(p<0 || p>=raw.partCount) throw new IOException("Unmapped part");
    return p;
  }

  static Quaterniond local(float[] e) {
    return new Quaterniond().rotationXYZ(toRadians(e[0]),toRadians(e[1]),toRadians(e[2]));
  }

  static double angle(Quaterniond q) {
    return toDegrees(2*atan2(sqrt(q.x*q.x+q.y*q.y+q.z*q.z),abs(q.w)));
  }

  private static Quaterniond delta(Quaterniond a,Quaterniond b) {
    return new Quaterniond(a).conjugate().mul(b).normalize();
  }

  private static Vector3d log(Quaterniond q) {
    var v=new Vector3d(q.x,q.y,q.z);
    return v.length()<1e-12 ? new Vector3d() : v.normalize().mul(copySign(toRadians(angle(q)),q.w));
  }

  private Vector3d position(int k,int driver) throws IOException {
    short[] v=raw.poses[k][part(driver)];
    return new Vector3d(v[3],-v[4],-v[5]).div(bind.scale());
  }

  void sample(int k, StudioPose pose, Vector3f[] fk, double height, ShadowReport out) throws IOException {
    int count=rig.jointCount;
    var mapped=new double[count][];
    for(int j=0;j<count;j++) {
      short[] v=raw.poses[k][part(bind.drivers()[j])];
      mapped[j]=Mat3.mul(StudioNativeReference.rotation(v[0],v[1],v[2]),bind.bases()[j]);
    }
    if(form!=null) {
      var family=FieldFamilyCatalog.forCharacter(rig.imported?rig.importedNativeCharacter:rig.character);
      StudioNativeClips.applyMotionFixes(family.id(),form.weapon(),slot,rig,bind.parents(),mapped);
    }
    if(k==0) { previous=new Quaterniond[count]; actual=new Quaterniond[count]; }
    for(int j=0;j<count;j++) {
      int parent=bind.parents()[j];
      double[] base=parent<0?Mat3.diag(1,-1,-1):Mat3.transpose(mapped[parent]);
      double[] m=Mat3.mul(Mat3.mul(Mat3.transpose(frames[j]),Mat3.mul(base,mapped[j])),frames[j]);
      var expected=new Quaterniond().setFromNormalized(new org.joml.Matrix3d(
          m[0],m[3],m[6],m[1],m[4],m[7],m[2],m[5],m[8])).normalize();
      var p=local(pose.euler[j]);
      if(k>0) {
        var a=delta(previous[j],expected);
        var b=delta(actual[j],p);
        steps[j][k]=angle(a);
        errors[j][k]=angle(delta(a,b));
        if(k>1) net[j][k-1]=angle(new Quaterniond(priorSteps[j]).mul(a));
        priorSteps[j]=a;
        if(max(angle(a),angle(b))>=179.9) out.coverage.add("AMBIGUOUS_HALF_TURN");
        else velocityPeak=max(velocityPeak,log(a).distance(log(b))*15);
        peak=max(peak,errors[j][k]);
      }
      previous[j]=expected; actual[j]=p;
    }
    var hip=position(k,bind.hipsPart());
    double[] ref=bind.hipsReference();
    var root=new Vector3d(hip).sub(new Vector3d(ref[0],-ref[1],-ref[2]).div(bind.scale()));
    double error=root.distance(new Vector3d(pose.rootOffset[0],pose.rootOffset[1],pose.rootOffset[2]))/height;
    rootPeak=max(rootPeak,error);
    if(error>.03) out.event("ROOT_RESIDUAL","Hips",k,error);
    int pelvis=rig.indexOf("Hips");
    if(pelvis<0) return;
    for(var limb:StudioIK.Limb.values()) {
      var chain=ik.chain(limb);
      if(chain==null) continue;
      int e=chain.end;
      var v=position(k,bind.drivers()[e]).sub(hip);
      double length=position(k,bind.drivers()[chain.upper]).distance(position(k,bind.drivers()[chain.mid]))
          +position(k,bind.drivers()[chain.mid]).distance(position(k,bind.drivers()[e]));
      if(length<1e-5 || chain.len1+chain.len2<1e-5) continue;
      var residual=v.div(length).sub(new Vector3d(fk[e]).sub(new Vector3d(fk[pelvis])).div(chain.len1+chain.len2));
      if(k==0) origins.put(e,new Vector3d(residual));
      if(!origins.containsKey(e)) continue;
      double dist=residual.distance(origins.get(e));
      pathPeak=max(pathPeak,dist); sumSquares+=dist*dist; paths++;
      out.sustain("PATH_REVIEW",rig.names[e],k,dist,.08,2);
    }
  }

  static boolean unusual(double[] values,int k,double fps) {
    double[] window=new double[8]; int n=0;
    for(int i=max(1,k-4);i<=min(k+4,values.length-1);i++) if(i!=k) window[n++]=values[i];
    if(n==0) return false;
    double median=Mat3.median(Arrays.copyOf(window,n));
    for(int i=0;i<n;i++) window[i]=abs(window[i]-median);
    return values[k]*fps>300 && values[k]>median+4*max(2,1.4826*Mat3.median(Arrays.copyOf(window,n)));
  }

  void finish(StudioAnimDiagnostics.Result result,ShadowReport out) {
    out.metrics.put("increment_peak_deg",peak);
    out.metrics.put("velocity_residual_rad_s",velocityPeak);
    out.metrics.put("root_peak_H",rootPeak);
    if(paths>0) {
      out.metrics.put("path_peak_limbs",pathPeak);
      out.metrics.put("path_rms_limbs",sqrt(sumSquares/paths));
    }
    out.coverage.add("NATIVE_VERIFIED");
    out.coverage.add("LANDMARKS_DRIVER_DEPENDENT");
    out.coverage.add("MAPPING_NOT_CERTIFIED");
    for(int j=0;j<errors.length;j++) for(int k=1;k<raw.keyCount();k++)
      if(unusual(errors[j],k,15)) out.event("MOTION_DIVERGENCE",rig.names[j],k,errors[j][k]);
    for(var f:result.findings) {
      boolean spike=f.code()==StudioAnimDiagnostics.Code.ROTATION_SPIKE;
      if(!spike && f.code()!=StudioAnimDiagnostics.Code.ROTATION_STEP) continue;
      int j=f.joint(), k=(int)f.peakKey();
      boolean agrees=true;
      for(int i=f.startKey()+1;i<=f.endKey();i++)
        agrees &= errors[j][i]<=5 && steps[j][i]<179.9 && steps[j][i]>= (spike?120:result.config.rotationStepDeg);
      if(spike) agrees &= net[j][k]<.35*min(steps[j][k],steps[j][k+1]);
      if(agrees) out.recordAngularMatch(f,spike?"NATIVE_DISCONTINUITY":"NATIVE_SUPPORTED");
    }
  }
}
