package legend.game.posestudio;

import java.util.*;
import static java.lang.StrictMath.*;

/** Three low, high-influence patches along the rest foot. Distances are normalized by body height. */
final class SoleTrack {
  private final String name;
  private final double h;
  private final int[][] patches=new int[3][];
  private final double[][] y;
  private final double[] x,z,raw;
  private final double floor;
  private boolean valid=true;

  SoleTrack(StudioAnimDiagnostics.Prepared prep,int joint,int keys) {
    var rig=prep.rig;
    name=rig.names[joint]; h=prep.restHeight;
    x=new double[keys]; z=new double[keys]; raw=new double[keys]; y=new double[keys][3];
    var vertices=new ArrayList<Integer>();
    double bottom=Double.POSITIVE_INFINITY;
    for(int v=0;v<rig.vertexCount;v++) {
      if(rig.dominantJoint(v)!=joint) continue;
      for(int i=0;i<4;i++) if(rig.influenceOf(v,i)==joint && rig.weightOf(v,i)>.6) {
        vertices.add(3*v);
        bottom=min(bottom,rig.restPositions[3*v+1]);
        break;
      }
    }
    floor=bottom;
    vertices.removeIf(i -> rig.restPositions[i+1]>floor+.018*h);
    vertices.sort(Comparator.comparingDouble(i->rig.restPositions[i]*rig.forward.x+rig.restPositions[i+2]*rig.forward.z));
    valid=vertices.size()>=9;
    for(int i=0;i<3;i++) patches[i]=vertices.subList(i*vertices.size()/3,(i+1)*vertices.size()/3).stream().mapToInt(v->v).toArray();
  }

  void record(int k,float[] skin,StudioPose pose,float low) {
    if(!valid) return;
    double shift=pose.ground?floor-low:pose.rootOffset[1];
    for(int i=0;i<3;i++) {
      double bottom=Double.POSITIVE_INFINITY;
      for(int v:patches[i]) {
        x[k]+=skin[v]/(3.*patches[i].length);
        z[k]+=skin[v+2]/(3.*patches[i].length);
        bottom=min(bottom,skin[v+1]);
      }
      y[k][i]=(bottom+shift-floor)/h;
      raw[k]+= (bottom+pose.rootOffset[1]-floor)/(3*h);
    }
    x[k]=(x[k]+pose.rootOffset[0])/h;
    z[k]=(z[k]+pose.rootOffset[2])/h;
  }

  static void airborne(SoleTrack left,SoleTrack right,StudioClip clip,double height,ShadowReport report) {
    if(!left.valid || !right.valid) return;
    int start=-1;
    for(int k=0;k<left.x.length;k++) {
      if(min(left.raw[k],right.raw[k])>.03) {
        if(start<0) start=k;
      } else if(start>=0) {
        if(start>0) {
          double base=max(clip.keyframes.get(start-1).pose.rootOffset[1],clip.keyframes.get(k).pose.rootOffset[1]);
          for(int i=start;i<k;i++) {
            double rise=(clip.keyframes.get(i).pose.rootOffset[1]-base)/height;
            if(rise<=.03) continue;
            report.event("AIRBORNE","both",i,rise);
            if(max(left.y[i][0],right.y[i][0])<.015 && clip.keyframes.get(i).pose.ground)
              report.event("GROUND_SNAP","both",i,rise);
          }
        }
        start=-1;
      }
    }
  }

  boolean valid() { return valid; }

  void finish(float fps,ShadowReport report) {
    if(!valid) { report.coverage.add("SOLE_UNKNOWN_"+name); return; }
    report.metrics.put(name+"_raw_low_H",Arrays.stream(raw).min().orElseThrow());
    segment(name,x,z,y,fps,report);
  }

  static void segment(String name,double[] x,double[] z,double[][] y,float fps,ShadowReport out) {
    int first=-1, enter=(int)ceil(.12*fps);
    boolean planted=false;
    double anchorX=0,anchorZ=0,drift=0;
    for(int k=0;k<x.length;k++) {
      int a=max(0,k-1), b=min(x.length-1,k+1);
      double rate=fps/max(1,b-a), speed=0;
      for(int i=0;i<3;i++) speed=max(speed,abs(y[b][i]-y[a][i])*rate);
      double high=max(y[k][0],y[k][2]), low=min(y[k][0],y[k][2]);
      double tangent=hypot(x[b]-x[a],z[b]-z[a])*rate;
      low=min(low,y[k][1]);
      out.metrics.merge(name+"_replay_low_H",low,Math::min);
      if(low<-.015) out.event("GROUND_PENETRATION",name,k,-low);
      // A centered velocity sees toe-off one sample early. Include the last
      // position still on the support before closing the interval.
      if(planted && speed>.15 && high<=.015 && low>=-.015) {
        double end=hypot(x[k]-anchorX,z[k]-anchorZ);
        out.metrics.merge(name+"_drift_H",end,Math::max);
        if(end>.06 && drift<=.06) out.event("FOOT_SLIDE",name,k,end);
      }
      if(high>.03 || speed>.15 || high-low>.03) {
        if(low<=.015 && high>.03) out.event("PIVOT",name,k,high-low);
        first=-1; planted=false;
      }
      if(!planted) {
        if(high>.015 || low<-.015 || speed>=.08 || tangent>.12 || high-low>.02) { first=-1; continue; }
        if(first<0) first=k;
        if(k-first<enter) continue;
        planted=true;
        anchorX=Mat3.median(Arrays.copyOfRange(x,first,k+1));
        anchorZ=Mat3.median(Arrays.copyOfRange(z,first,k+1));
        drift=0;
        out.event("PLANT",name,first,high);
      }
      double d=hypot(x[k]-anchorX,z[k]-anchorZ);
      if(d>.06 && drift<=.06) out.event("FOOT_SLIDE",name,k,d);
      drift=max(drift,d);
      out.metrics.merge(name+"_drift_H",d,Math::max);

    }
  }
}
