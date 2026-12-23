package legend.game.posestudio;

/** Worker-local preview of supported channels. Never asserts that a package is active in game. */
final class ReplaySampler implements StudioAnimDiagnostics.PoseSource {
  final StudioClip clip;
  final ReplaySupport support;
  final String eligibility;
  final StudioWeapon weapon;
  private final StudioRig rig;
  private final StudioCorrectionLayer layer;
  private final StudioPose baseline;
  final java.util.SortedSet<String> dropped = new java.util.TreeSet<>();
  final String authoredIdentity;
  final boolean corrected;
  final boolean fieldRoot;

  // Uncorrected replay clips preserve the grip check (no capability removal).
  // Corrected clips omit grip when the correction calibration is unsupported (eligibility != null),
  // an unsupported weapon is pinned (!support.weapon()), or a field root shift (fieldRoot) is applied.
  boolean gripObservable() {
    return !corrected || (eligibility==null && support.weapon() && !fieldRoot);
  }

  ReplaySampler(StudioRig rig, StudioClip original, StudioCorrectionLayer corrections, StudioWeapon weapon) {
    this(rig, original, corrections, weapon, ReplaySupport.of(rig, original, weapon),
        ReplaySupport.correctionProblem(rig, original, weapon));
  }

  ReplaySampler(StudioRig rig, StudioClip original, StudioCorrectionLayer corrections, StudioWeapon weapon,
                ReplaySupport channels, String problem) {
    this.rig = rig;
    this.weapon = weapon;
    this.eligibility = problem;
    clip = StudioAnimDiagnostics.snapshot(original);
    // Snapshot includes production offsets and holder metadata.
    baseline = new StudioPose(clip.keyframes.getFirst().pose.euler.length);
    String family = rig == null ? clip.character : rig.imported ? rig.importedNativeCharacter : rig.character;
    boolean bow = clip.isBattle() && ("shana".equalsIgnoreCase(family) || "miranda".equalsIgnoreCase(family));
    support = new ReplaySupport(channels.joints(), channels.weapon() && !bow && weapon != null && !weapon.imported,
        channels.root() && !bow, channels.grounding() && !clip.isBattle(), channels.note());
    layer = corrections==null ? new StudioCorrectionLayer() : corrections.copy();
    corrected = !layer.keyframes.isEmpty();
    authoredIdentity = AnalysisFingerprint.layer(layer);
    boolean displacement=false;
    for(var key : layer.keyframes) {
      if(!support.joints()) for(int j=0;j<key.activeJoints.length;j++) {
        if(key.activeJoints[j]) dropped.add("joint "+(rig==null?Integer.toString(j):rig.names[j]));
      }
      if(key.hasRootOffset && !support.root()) dropped.add("root");
      if(key.hasRootOffset && key.pose.ground && (!support.grounding() || !support.root())) dropped.add("ground");
      if(!support.root()) key.hasRootOffset=false;
      if(!support.grounding()) key.pose.ground=false;
      if(!support.weapon()) {
        // Every new key starts as Hand-relative. With no prop loaded there is nothing for that to move, so it omits no channel.
        boolean relative=weapon!=null && key.weaponAttachMode==StudioCorrectionLayer.WeaponAttachMode.HAND_RELATIVE;
        if(key.hasWeaponPos || relative) dropped.add("weapon position");
        if(key.hasWeaponRot || relative) dropped.add("weapon rotation");
        key.hasWeaponPos=key.hasWeaponRot=false;
        key.weaponAttachMode=StudioCorrectionLayer.WeaponAttachMode.NATIVE;
      }
      displacement |= key.hasRootOffset;
    }
    if(!support.joints()) layer.keyframes.clear();
    fieldRoot=!clip.isBattle() && displacement;
  }

  public String mode() { return clip.isBattle()?"battle-replay":"field-replay"; }
  public String layerIdentity() { return authoredIdentity; }
  public int keyCount() { return clip.keyframeCount(); }
  public float fps() { return clip.fps; }

  /** Direct cos/sin Rx*Ry*Rz for diagnostic replay (avoids JOML cosFromSin snapping cos to 0 within 0.014° of ±90°). */
  static org.joml.Matrix3f eulerMatrix(float xDeg, float yDeg, float zDeg) {
    double rx = StrictMath.toRadians(xDeg), ry = StrictMath.toRadians(yDeg), rz = StrictMath.toRadians(zDeg);
    float cx = (float)StrictMath.cos(rx), sx = (float)StrictMath.sin(rx);
    float cy = (float)StrictMath.cos(ry), sy = (float)StrictMath.sin(ry);
    float cz = (float)StrictMath.cos(rz), sz = (float)StrictMath.sin(rz);
    var mx = new org.joml.Matrix3f(1, 0, 0, 0, cx, sx, 0, -sx, cx);
    var my = new org.joml.Matrix3f(cy, 0, -sy, 0, 1, 0, sy, 0, cy);
    var mz = new org.joml.Matrix3f(cz, sz, 0, -sz, cz, 0, 0, 0, 1);
    return mx.mul(my).mul(mz);
  }

  static org.joml.Matrix3f[] rotations(StudioRig rig, float[][] euler) {
    var m = new org.joml.Matrix3f[rig.jointCount];
    for(int j = 0; j < rig.jointCount; j++) {
      resolveRotation(rig, euler, m, j);
    }
    return m;
  }

  private static org.joml.Matrix3f resolveRotation(StudioRig rig, float[][] euler, org.joml.Matrix3f[] m, int j) {
    if(m[j] != null) return m[j];
    var b = rig.frame(j);
    var local = new org.joml.Matrix3f(b).mul(eulerMatrix(euler[j][0], euler[j][1], euler[j][2])).mul(new org.joml.Matrix3f(b).transpose());
    int p = rig.parents[j];
    m[j] = p < 0 ? local : new org.joml.Matrix3f(resolveRotation(rig, euler, m, p)).mul(local);
    return m[j];
  }

  // Near a Y pole, rounding the sine to float before asin can erase both
  // small rotations. Preserve the interpolated quaternion in double precision through extraction.
  static void toEuler(org.joml.Quaterniond value, float[] out) {
    var matrix = new org.joml.Matrix3d().set(new org.joml.Quaterniond(value).normalize());
    double cos = StrictMath.hypot(matrix.m00(), matrix.m10());
    double x = cos > 1e-10 ? StrictMath.atan2(-matrix.m21(), matrix.m22()) : StrictMath.atan2(matrix.m12(), matrix.m11());
    double z = cos > 1e-10 ? StrictMath.atan2(-matrix.m10(), matrix.m00()) : 0;
    out[0] = (float)StrictMath.toDegrees(x);
    out[1] = (float)StrictMath.toDegrees(StrictMath.atan2(matrix.m20(), cos));
    out[2] = (float)StrictMath.toDegrees(z);
  }

  public void sample(float key, StudioPose out) {
    key=Math.clamp(key,0f,keyCount()-1f);
    clip.sample(key, baseline);
    baseline.ground = false;
    float weight = layer.blendWeightAt(key);
    if(clip.isBattle()) layer.evaluateBattle(key, clip, baseline, out, weight, rig, support.weapon() ? weapon : null,true);
    else layer.evaluateField(key, baseline, out, weight, rig, weapon == null ? "RightHand" : weapon.handJoint,true);
    if(!support.weapon()) {
      System.arraycopy(baseline.weaponPos, 0, out.weaponPos, 0, 3);
      System.arraycopy(baseline.weaponEuler, 0, out.weaponEuler, 0, 3);
      out.weaponVisible = baseline.weaponVisible;
    }
  }
}
