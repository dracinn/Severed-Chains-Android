package legend.game.posestudio;

import org.joml.Matrix3f;
import org.joml.Vector3f;
import static java.lang.StrictMath.*;

final class Anatomy {
  private final StudioRig rig;
  private final ShadowReport out;
  private final StudioIK ik;
  private final float fps;
  private final double[] previous;
  private final int duration;

  Anatomy(StudioRig rig,float fps,ShadowReport out) {
    this.rig=rig; this.out=out; this.fps=fps;
    ik=new StudioIK(rig);
    previous=new double[rig.jointCount];
    duration=(int)ceil(.1*fps)+1;
    out.coverage.add("ANATOMY_RIG_PRIORS");
  }

  private final Vector3f[] axes = new Vector3f[StudioIK.Limb.values().length];

  // Only an unedited flexed reference can establish sign. Transport the measured
  // normal back to the upper bone, independently on each side.
  void calibrate(StudioClip clip, StudioAnimDiagnostics.Progress progress) {
    for(var key:clip.keyframes) {
      if(progress.cancelled()) return;
      if(key.modified) continue;
      var rot=rig.rotations(key.pose.euler);
      var fk=clip.skinJointPositions(rig,rot,key.index);
      for(var limb:StudioIK.Limb.values()) {
        var c=ik.chain(limb);
        if(c==null || axes[limb.ordinal()]!=null) continue;
        var u=new Vector3f(fk[c.mid]).sub(fk[c.upper]).normalize();
        var v=new Vector3f(fk[c.end]).sub(fk[c.mid]).normalize();
        if(!(u.dot(v)<.86f && u.dot(v)>-.92f)) continue;
        var normal=rot[c.upper].transformTranspose(u.cross(v).normalize()).normalize();
        var prior=ik.inferPoleDirection(limb,rig.pivots).cross(c.restDir1);
        if(!forwardFlex(prior,normal)) continue;
        axes[limb.ordinal()]=normal;
      }
    }
  }

  static boolean forwardFlex(Vector3f prior,Vector3f normal) {
    return prior.lengthSquared()>=1e-6 && prior.normalize().dot(normal)>=.25;
  }

  static double unwrap(double angle,double last) { return last+IEEEremainder(angle-last,360); }

  static double hinge(Vector3f u,Vector3f v,Vector3f axis) {
    u.fma(-u.dot(axis),axis);
    v.fma(-v.dot(axis),axis);
    if(u.lengthSquared()<1e-10 || v.lengthSquared()<1e-10) return Double.NaN;
    return toDegrees(atan2(axis.dot(new Vector3f(u).cross(v)),u.dot(v)));
  }

  static double twist(float[] e) {
    var q=NativeMotion.local(e);
    if(hypot(q.y,q.w)<1e-7 || abs(q.w)<1e-7) return Double.NaN;
    return toDegrees(2*atan2(q.y,q.w));
  }

  void sample(int k,StudioPose pose,Matrix3f[] rot,Vector3f[] fk) {
    for(var limb:StudioIK.Limb.values()) {
      var c=ik.chain(limb);
      if(c==null) continue;
      var referenceAxis=axes[limb.ordinal()];
      if(referenceAxis==null) { out.coverage.add("HINGE_UNKNOWN_"+limb.name()); continue; }
      var axis=new Vector3f(referenceAxis);
      double bias=hinge(new Vector3f(c.restDir1),new Vector3f(c.restDir2),axis);
      double bend=hinge(new Vector3f(fk[c.mid]).sub(fk[c.upper]),new Vector3f(fk[c.end]).sub(fk[c.mid]),
          rot[c.upper].transform(axis).normalize())-bias;
      if(!Double.isFinite(bend)) { out.coverage.add("HINGE_UNKNOWN_"+limb.name()); continue; }
      bend=previous[c.mid]=unwrap(bend,previous[c.mid]);
      double excess=max(-bend,bend-(limb.isLeg?150:155));
      String joint=rig.names[c.mid];
      if(excess>0) out.metrics.merge(joint+"_degree_seconds",excess/fps,Double::sum);
      out.sustain("HINGE_LIMIT",joint,k,excess,5,duration);
      if(excess>15) out.event("HINGE_LIMIT",joint,k,excess);
    }
    double sum=0;
    boolean coherent=true;
    Vector3f reference=null;
    for(int j:rig.order()) {
      String name=rig.names[j];
      if(!name.startsWith("Spine") && !name.equals("Neck") && !name.equals("Head")) continue;
      double angle=twist(pose.euler[j]);
      if(!Double.isFinite(angle)) { coherent=false; out.coverage.add("TWIST_AMBIGUOUS"); continue; }
      var axis=rot[j].transform(rig.frame(j).getColumn(1,new Vector3f())).normalize();
      if(reference==null) reference=axis;
      if(axis.dot(reference)<.85) coherent=false;
      angle=previous[j]=unwrap(angle,previous[j]);
      sum+=angle;
      out.sustain("TWIST_LIMIT",name,k,abs(angle),name.startsWith("Spine")?55:85,duration);
    }
    if(coherent && abs(sum)>150) out.event("TWIST_LIMIT","torso",k,sum);
  }
}
