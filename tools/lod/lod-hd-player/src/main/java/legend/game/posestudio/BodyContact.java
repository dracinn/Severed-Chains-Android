package legend.game.posestudio;

import java.util.*;
import java.util.concurrent.CancellationException;
import org.joml.Vector3f;
import static java.lang.StrictMath.*;

/** Open-surface witnesses only. Clearance lost is not a signed inside depth. */
final class BodyContact {
  static final int SAMPLE_LIMIT=50_000, CLIP_LIMIT=2_000_000;
  private final StudioRig rig;
  private final StudioAnimDiagnostics.Progress progress;
  private final ShadowReport report;
  private final double height;
  private final List<Region> regions=new ArrayList<>();
  private final Map<Long,Double> clearance=new HashMap<>();
  private final Map<String,Integer> last=new HashMap<>();
  private final Map<Integer,Vector3f[]> priorBounds=new TreeMap<>();
  private final Set<Integer> mixed=new HashSet<>();
  private final int sampleLimit,clipLimit;
  private float[] mesh;
  private int tests,total,work;
  boolean capped;

  static double segment(Vector3f a,Vector3f b,Vector3f c,Vector3f d) {
    var u=new Vector3f(b).sub(a);
    var v=new Vector3f(d).sub(c);
    var w=new Vector3f(a).sub(c);
    double aa=u.dot(u), bb=u.dot(v), cc=v.dot(v), dd=u.dot(w), ee=v.dot(w);
    double det=aa*cc-bb*bb;
    double s=det>1e-18?clamp((bb*ee-cc*dd)/det,0.,1.):0;
    double t=cc>1e-18?clamp((bb*s+ee)/cc,0.,1.):0;
    if(aa>1e-18) s=clamp((bb*t-dd)/aa,0.,1.);
    return w.fma((float)s,u).fma((float)-t,v).length();
  }

  private static boolean inside(Vector3f p,Vector3f[] tri,Vector3f normal) {
    for(int i=0;i<3;i++) {
      var e=new Vector3f(tri[(i+1)%3]).sub(tri[i]);
      if(e.cross(new Vector3f(p).sub(tri[i])).dot(normal)<-1e-9) return false;
    }
    return true;
  }

  // Positive separation, zero touching/coplanar, negative transverse edge crossing.
  static double separation(Vector3f[] a,Vector3f[] b) {
    double best=Double.POSITIVE_INFINITY;
    for(int side=0;side<2;side++) {
      var n=new Vector3f(b[1]).sub(b[0]).cross(new Vector3f(b[2]).sub(b[0]));
      if(n.lengthSquared()<1e-19) return Double.POSITIVE_INFINITY;
      n.normalize();
      for(int i=0;i<3;i++) {
        var p=a[i]; var q=a[(i+1)%3];
        double s=new Vector3f(p).sub(b[0]).dot(n), t=new Vector3f(q).sub(b[0]).dot(n);
        if(s*t<0 && inside(new Vector3f(p).lerp(q,(float)(s/(s-t))),b,n)) return -1;
        if(inside(p,b,n)) best=min(best,abs(s));
        if(side==0) for(int j=0;j<3;j++) best=min(best,segment(p,q,b[j],b[(j+1)%3]));
      }
      var swap=a; a=b; b=swap;
    }
    return best;
  }

  private Vector3f vertex(int triangle,int i,float[] data) {
    int v=3*rig.indices[3*triangle+i];
    return new Vector3f(data[v],data[v+1],data[v+2]);
  }

  private Vector3f[] triangle(int id,float[] data) {
    return new Vector3f[]{vertex(id,0,data),vertex(id,1,data),vertex(id,2,data)};
  }

  private void check() {
    if((work++ & 2047)==0 && (progress.cancelled() || Thread.currentThread().isInterrupted()))
      throw new CancellationException();
  }

  private final class Node {
    final Vector3f lo=new Vector3f(), hi=new Vector3f();
    Node left,right;
    int id=-1;
    Node(Integer[] ids,int first,int end,Vector3f[] centroids) {
      check();
      if(end-first==1) { id=ids[first]; return; }
      lo.set(Float.POSITIVE_INFINITY); hi.set(Float.NEGATIVE_INFINITY);
      for(int i=first;i<end;i++) { lo.min(centroids[ids[i]]); hi.max(centroids[ids[i]]); }
      int axis=new Vector3f(hi).sub(lo).maxComponent();
      Arrays.sort(ids,first,end,Comparator.<Integer>comparingDouble(i->{ check(); return centroids[i].get(axis); }).thenComparingInt(i->i));
      int mid=(first+end)>>>1;
      left=new Node(ids,first,mid,centroids);
      right=new Node(ids,mid,end,centroids);
    }

    void refit() {
      check();
      if(id<0) {
        left.refit(); right.refit();
        lo.set(left.lo).min(right.lo); hi.set(left.hi).max(right.hi);
      } else {
        lo.set(Float.POSITIVE_INFINITY); hi.set(Float.NEGATIVE_INFINITY);
        for(int i=0;i<3;i++) {
          int v=3*rig.indices[3*id+i];
          for(int j=0;j<3;j++) {
            lo.setComponent(j,min(lo.get(j),mesh[v+j]));
            hi.setComponent(j,max(hi.get(j),mesh[v+j]));
          }
        }
      }
    }

    boolean overlaps(Node other) {
      return lo.x<=other.hi.x && lo.y<=other.hi.y && lo.z<=other.hi.z &&
             hi.x>=other.lo.x && hi.y>=other.lo.y && hi.z>=other.lo.z;
    }
  }

  private record Region(int bone,int parent,double radius,Node tree) { }

  BodyContact(StudioAnimDiagnostics.Prepared prep,StudioAnimDiagnostics.Progress progress,ShadowReport report,
              int sampleLimit,int clipLimit) {
    this.progress=progress; this.report=report; rig=prep.rig; height=prep.restHeight;
    this.sampleLimit=sampleLimit; this.clipLimit=clipLimit;
    int n=rig.indices.length/3;
    if(n>180000) { cap(); return; }
    var centers=new Vector3f[n];
    var groups=new TreeMap<Integer,List<Integer>>();
    for(int i=0;i<n;i++) {
      check();
      var weights=new TreeMap<Integer,Double>();
      var center=new Vector3f();
      for(int k=0;k<3;k++) {
        center.add(vertex(i,k,rig.restPositions));
        int v=rig.indices[3*i+k];
        for(int b=0;b<4;b++) if(rig.weightOf(v,b)>0)
          weights.merge(rig.influenceOf(v,b),(double)rig.weightOf(v,b),Double::sum);
      }
      centers[i]=center.div(3);
      int joint=-1; double maxWeight=0;
      for(var e:weights.entrySet()) if(e.getValue()>maxWeight) { joint=e.getKey(); maxWeight=e.getValue(); }
      if(joint<0 || joint>=rig.jointCount) { report.coverage.add("REGION_UNKNOWN"); continue; }
      if(maxWeight<1.95) mixed.add(i);
      groups.computeIfAbsent(joint,key->new ArrayList<>()).add(i);
    }
    for(var entry:groups.entrySet()) {
      int j=entry.getKey(), p=rig.parents[j]<0?j:rig.parents[j];
      var ids=entry.getValue().toArray(Integer[]::new);
      double[] radii=new double[ids.length];
      for(int i=0;i<ids.length;i++) {
        var point=centers[ids[i]];
        radii[i]=segment(point,point,rig.pivots[p],rig.pivots[j]);
      }
      Arrays.sort(radii);
      regions.add(new Region(j,p,radii[(int)(.95*radii.length)],new Node(ids,0,ids.length,centers)));
    }
    report.metrics.put("mixed_triangles",(double)mixed.size());
    report.coverage.add("OPEN_SURFACES");
    report.coverage.add("NEUTRAL_UNVERIFIED");
  }

  private void cap() { capped=true; report.metrics.put("leaf_tests",(double)total); report.coverage.add("COLLISION_CAPPED"); }

  private static final class Patch {
    int count,a,b;
    boolean coherent;
    final List<Vector3f> points=new ArrayList<>();
    double loss;
  }

  // A crossing is local. Rest separation alone can be large for two remote
  // surfaces which barely graze during a turn. Bound it by the smaller span
  // across the opposing plane, without assigning inside/outside to cloth.
  private static double span(Vector3f[] tri,Vector3f[] plane) {
    var n=new Vector3f(plane[1]).sub(plane[0]).cross(new Vector3f(plane[2]).sub(plane[0])).normalize();
    double lo=0,hi=0;
    for(var v:tri) {
      double s=new Vector3f(v).sub(plane[0]).dot(n);
      lo=min(lo,s); hi=max(hi,s);
    }
    return min(-lo,hi);
  }

  private boolean candidate(Region a,Region b) {
    String x=rig.names[a.bone],y=rig.names[b.bone];
    var first=BodyRegion.forJoint(x);
    var second=BodyRegion.forJoint(y);
    if(first==second) return false;
    if(first==BodyRegion.FULL_BODY || second==BodyRegion.FULL_BODY) return true;
    if(first==BodyRegion.HEAD || second==BodyRegion.HEAD) return true;
    if(x.endsWith("Shoulder") || y.endsWith("Shoulder")) return false;
    boolean coreA=first==BodyRegion.HIPS_ROOT || first==BodyRegion.SPINE_TORSO;
    boolean coreB=second==BodyRegion.HIPS_ROOT || second==BodyRegion.SPINE_TORSO;
    if(coreA && coreB) return false;
    if(coreA || coreB) {
      String limb=coreA?y:x;
      return limb.contains("ForeArm") || limb.contains("Hand") || limb.contains("Leg") || limb.contains("Foot");
    }
    return true;
  }

  private void visit(Node a,Node b,Patch patch) {
    if(capped || !a.overlaps(b)) return;
    check();
    if(a.id<0) { visit(a.left,b,patch); visit(a.right,b,patch); return; }
    if(b.id<0) { visit(a,b.left,patch); visit(a,b.right,patch); return; }
    if(tests>=sampleLimit || total>=clipLimit) { cap(); return; }
    tests++; total++;
    for(int i=0;i<3;i++) for(int j=0;j<3;j++)
      if(rig.indices[a.id*3+i]==rig.indices[b.id*3+j]) return;
    var left=triangle(a.id,mesh);
    var right=triangle(b.id,mesh);
    double now=separation(left,right);
    if(now>1e-7*height) return;
    long pair=((long)a.id<<32)|b.id;
    Double rest=clearance.get(pair);
    if(rest==null) {
      rest=separation(triangle(a.id,rig.restPositions),triangle(b.id,rig.restPositions));
      if(clearance.size()<65536) clearance.put(pair,rest);
    }
    if(!Double.isFinite(rest) || rest<=1e-5*height) {
      report.metrics.merge("rest_contacts",1.,Double::sum);
      return;
    }
    if(now>=0 || mixed.contains(a.id) || mixed.contains(b.id)) {
      report.metrics.merge("uncertain_contacts",1.,Double::sum);
      return;
    }
    var center=vertex(a.id,0,mesh).add(vertex(a.id,1,mesh)).add(vertex(a.id,2,mesh)).div(3);
    for(var p:patch.points) if(p.distance(center)<.025*height) { patch.coherent=true; break; }
    if(patch.points.size()<32) patch.points.add(center);
    patch.count++;
    double excess=min(rest,max(span(left,right),span(right,left)))/height;
    if(excess>patch.loss) { patch.loss=excess; patch.a=a.id; patch.b=b.id; }
  }

  private boolean swept(Region a,Region b) {
    var x=priorBounds.get(a.bone);
    var y=priorBounds.get(b.bone);
    if(x==null || y==null) return false;
    for(int i=0;i<3;i++) {
      if(min(x[0].get(i),a.tree.lo.get(i))>max(y[1].get(i),b.tree.hi.get(i))
          || min(y[0].get(i),b.tree.lo.get(i))>max(x[1].get(i),a.tree.hi.get(i))) return false;
    }
    return true;
  }

  void sample(int tick,float[] skin,Vector3f[] fk) {
    if(capped) return;
    tests=0; mesh=skin;
    for(var region:regions) region.tree.refit();
    // Capsule candidates first, then loose surfaces whose actual bounds overlap.
    for(int pass=0;pass<2;pass++) for(var a:regions) for(var b:regions) {
      if(a.bone>=b.bone || !candidate(a,b)) continue;
      if(!a.tree.overlaps(b.tree)) {
        if(pass==0 && swept(a,b)) report.coverage.add("TUNNELING_UNRESOLVED");
        continue;
      }
      boolean capsule=segment(fk[a.parent],fk[a.bone],fk[b.parent],fk[b.bone])<=a.radius+b.radius;
      if(capsule!=(pass==0)) continue;
      var patch=new Patch();
      visit(a.tree,b.tree,patch);
      if(capped) return;
      if(patch.count==0) continue;
      String pair=rig.names[a.bone]+"-"+rig.names[b.bone];
      boolean consecutive=last.getOrDefault(pair,-2)==tick-1;
      if(patch.coherent && patch.loss>.005) last.put(pair,tick);
      String code=patch.coherent && (patch.loss>.02 || consecutive && patch.loss>.005)?"BODY_INTERSECTION":"PROXIMITY";
      if(code.equals("PROXIMITY")) { report.metrics.merge("proximity_patches",1.,Double::sum); continue; }
      report.event(code,pair+"#"+patch.a+"-"+patch.b,tick,patch.loss);
    }
    for(var r:regions) priorBounds.put(r.bone,new Vector3f[]{new Vector3f(r.tree.lo),new Vector3f(r.tree.hi)});
    report.metrics.put("leaf_tests",(double)total);
  }
}
