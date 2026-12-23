package legend.game.combat.hd;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import legend.core.gte.MV;
import legend.game.Graphics;
import legend.game.combat.effects.AdditionSparksEffect08;
import legend.game.combat.effects.EffectManagerData6c;
import legend.game.combat.effects.ElectricityEffect38;
import legend.game.combat.effects.GradientRaysEffect24;
import legend.game.submap.fieldparty.FieldPartyRigSkin;
import legend.game.types.Model124;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Draw-time anatomy corrections for an HD battle body (Claude, 2026-11-23, Haschel pilot, docs/pilot-haschel-anatomy-brief-2026-11-23.md). OFF unless the character's payload folder
 * {@code corrections-v1} is named by {@code -D<name>.battle.hdCorrections=<dir>} (manifest + hash tracked, bound to the body's bind.json). With no folder nothing changes.
 * <p>Corrections only edit the HD body's joint rotations at draw time (native clips, timing, hit events, root motion, effects and the protected installation are untouched):
 * <ol>
 *   <li><b>hinges</b> (elbows, knees): flexion clamped to a human range about a hinge axis fixed in the parent bone's frame, lateral swing clamped, the subtree swung about the joint;</li>
 *   <li><b>wrists</b>: the hand direction clamped against the forearm (flexion/extension and radial/ulnar deviation about the rest axes), the hand subtree swung about the wrist;</li>
 *   <li><b>twists</b>: forearm/shin twist distribution: the roll of the shoulder-to-hand (hip-to-foot) chain is shared between the two joints instead of landing on one skin region;</li>
 *   <li><b>push-out</b>: limb capsules kept outside the torso volume (ellipsoid segments fitted to the rest mesh).</li>
 * </ol>
 * The native rotation copy stays the starting point; every correction is the smallest rotation that restores the limit.</p>
 */
public final class HdBattleCorrections implements FieldPartyRigSkin.Corrector {
  private static final class Hinge {
    int joint, parent, end;
    Vector3f restParent = new Vector3f(), restChild = new Vector3f(), axisLocal = new Vector3f();
    float min, max, lateral;
  }

  private static final class Wrist {
    int joint, forearm, finger;
    Vector3f axial = new Vector3f(), knuckle = new Vector3f(), normal = new Vector3f(), rest = new Vector3f();
    float flexMax, devMax, cone;
  }

  private static final class Twist {
    int upper, mid, lower;
    Vector3f axisMid = new Vector3f();
    float share;
  }

  private static final class Blend {
    int joint, from, to;
    float t;
  }

  private static final class Ik {
    int arm, fore, hand, part;
    Vector3f centroid = new Vector3f(), fistLocal = new Vector3f();
    float k;
  }

  private static final class Blob {
    int joint;
    Vector3f centre = new Vector3f(), radii = new Vector3f();
  }

  private static final class Capsule {
    int from, to;
    float radius;
  }

  private final List<Hinge> hinges = new ArrayList<>();
  private final List<Wrist> wrists = new ArrayList<>();
  private final List<Twist> twists = new ArrayList<>();
  private final List<Blend> blends = new ArrayList<>();
  private final List<Ik> iks = new ArrayList<>();
  private float ikWeight;
  private final List<Blob> torso = new ArrayList<>();
  private final List<Capsule> limbs = new ArrayList<>();
  private float pushTolerance;
  private int pushIterations = 12;
  private boolean armChainPush;
  private boolean elbowClearance;
  private final Vector3f chestLeft = new Vector3f(1, 0, 0);
  private final Vector3f chestUp = new Vector3f(0, 1, 0);
  private boolean punchTorso;
  private boolean legPole, torsoLean, chamber;
  private float legStrength, legMax, legAbduction = -1f, legExtra, leanMax, leanStrength, chamberStrength;
  private final Vector3f chamberTarget = new Vector3f();
  /** Clips (hash of the first keyframe, the same hash HdBattleCapture writes) on which the knee aim and thigh abduction limit are not applied. */
  private final Set<Integer> legExcludedClips = new java.util.HashSet<>();
  private final java.util.Map<Integer, int[]> legExcludedKeys = new java.util.HashMap<>();
  /** Clips whose body follows the v3 behaviour while the arms named in {@link #spliceArms} keep the full corrections. */
  private final Set<Integer> spliceClips = new java.util.HashSet<>();
  private final List<String> spliceArms = new ArrayList<>();
  private boolean spliceBodyV3 = true;
  /** Engine key counter (currentKeyframe_94) range over which the non-full arm blends from the full-correction shape to the v3 shape; null = always v3. */
  private int[] spliceRamp;
  private final java.util.Map<Integer, java.util.Map<String, java.util.Map<Integer, Float>>> armWeights = new java.util.HashMap<>();
  private static final class Together {
    float gap, drop, reach, twist, forward;
    final java.util.Map<Integer, Float> weights = new java.util.HashMap<>();
  }
  private final java.util.Map<Integer, Together> handsTogether = new java.util.HashMap<>();
  private static final class ArmOut {
    String side;
    final java.util.Map<Integer, float[]> spots = new java.util.HashMap<>();
    Vector3f pole;
    boolean limitWrist;
    float rollDeg;
  }
  private final java.util.Map<Integer, List<ArmOut>> armOut = new java.util.HashMap<>();
  private static final class FollowArm {
    String side;
    int from, to;
  }
  private static final class FootAim {
    String side;
    int from, to;
    float strength = 1f;
    final Vector3f dir = new Vector3f();
  }
  private final java.util.Map<Integer, List<FollowArm>> followChest = new java.util.HashMap<>();
  private final java.util.Map<Integer, java.util.Map<Integer, Float>> chestTurn = new java.util.HashMap<>();
  private final java.util.Map<Integer, java.util.Map<Integer, Float>> headTurn = new java.util.HashMap<>();
  private static final class CrossKey {
    float rOut, rDown, rFwd, lOut, lDown, lFwd, weight = 1f;
    final Vector3f rPole = new Vector3f(), lPole = new Vector3f();
  }
  private static final class CrossStrike {
    float rOut = -0.30f, rDown = -0.18f, rFwd = 0.52f;
    float lOut = -0.18f, lDown = -0.06f, lFwd = 0.58f;
    final java.util.Map<Integer, Float> weights = new java.util.HashMap<>();
    final java.util.Map<Integer, CrossKey> keyPoses = new java.util.HashMap<>();
  }
  private final java.util.Map<Integer, CrossStrike> crossStrike = new java.util.HashMap<>();
  private static volatile Model124 activeTrailModel;
  private static final Vector3f activeTrailDelta = new Vector3f();
  private static final class ArmToOther {
    String side = "Left";
    float out, down, fwd, reach = 0.95f;
    final java.util.Map<Integer, Float> weights = new java.util.HashMap<>();
  }
  private final java.util.Map<Integer, ArmToOther> armToOther = new java.util.HashMap<>();
  private static final class Gather {
    float forward, down, gap, elbowOut, elbowForward;
    final java.util.Map<Integer, Float> weights = new java.util.HashMap<>();
  }
  private final java.util.Map<Integer, Gather> gather = new java.util.HashMap<>();
  private static final class EffectOffset {
    int from, to;
    float radius = 1500f;
  }
  private final java.util.Map<Integer, EffectOffset> effectOffset = new java.util.HashMap<>();
  private static final class EffectTarget {
    final Vector3f actorPos, deltaWorld;
    final float radius;
    EffectTarget(final Vector3f actorPos, final Vector3f deltaWorld, final float radius) {
      this.actorPos = actorPos;
      this.deltaWorld = deltaWorld;
      this.radius = radius;
    }
  }
  private static volatile EffectTarget activeEffectTarget;
  private static final java.util.Map<EffectManagerData6c<?>, Vector3f> LATCHED_EFFECT_OFFSETS = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
  private final java.util.Map<Integer, List<FootAim>> footAim = new java.util.HashMap<>();
  /** Per arm ("Left"/"Right"): key counters on which that arm takes the v3 shape (overrides the arm's normal source). */
  private final java.util.Map<String, java.util.Set<Integer>> spliceArmV3Keys = new java.util.HashMap<>();
  /** Test replays name the key counter of the captured pose here (null in the game). */
  public static Integer keyOverride;
  /** Test replays have no keyframes on their stand-in model: they name the clip hash here (null in the game). */
  public static Integer clipHashOverride;
  private Object clipHashSource;
  private int clipHashCached;
  private boolean punchLine;
  private float lineStrength, rollRight, rollLeft, elbowOut, elbowMax;
  private final boolean hingesOn, wristsOn, twistsOn, pushOn, blendsOn, ikOn;
  /** Test telemetry: frames in which a correction fired, per kind (hinge, wrist, twist, push). */
  public static final long[] FIRED = new long[7];
  /** Wanted upper-bone roll of the hinge re-twist in 30-degree bins (telemetry). */
  public static final long[] RETWIST_HISTOGRAM = new long[6];
  private static final float RETWIST_MAX = (float)Math.toRadians(Double.parseDouble(System.getProperty("hdbattle.retwistMax", "100")));

  public HdBattleCorrections(final Path dir, final FieldPartyRigSkin rig, final Path bind) throws IOException {
    final var manifest = JsonParser.parseString(Files.readString(dir.resolve("manifest.json"))).getAsJsonObject();
    HdBattleFiles.verify(dir, manifest, Set.of("corrections.json"));
    if(!HdBattleFiles.hash(bind).equals(manifest.get("body_bind_sha256").getAsString())) {
      throw new IOException("Corrections are not for this body");
    }
    final JsonObject c = JsonParser.parseString(Files.readString(dir.resolve("corrections.json"))).getAsJsonObject();
    rig.setDualQuaternion(c.has("dual_quaternion") && c.get("dual_quaternion").getAsBoolean());
    this.elbowClearance = c.has("elbow_clearance") && c.get("elbow_clearance").getAsBoolean();
    final int leftArmIdx = rig.jointIndex("LeftArm"), rightArmIdx = rig.jointIndex("RightArm");
    if(leftArmIdx >= 0 && rightArmIdx >= 0) {
      final Vector3f lr = rig.pivotOf(leftArmIdx).sub(rig.pivotOf(rightArmIdx));
      lr.fma(-lr.dot(this.chestUp), this.chestUp);
      if(lr.lengthSquared() > 1e-8f) {
        this.chestLeft.set(lr.normalize());
      }
    }
    this.punchTorso = c.has("punch_torso") && c.get("punch_torso").getAsBoolean();
    if(c.has("leg_pole")) {
      final JsonObject p = c.getAsJsonObject("leg_pole");
      this.legPole = true;
      this.legStrength = p.get("strength").getAsFloat();
      this.legMax = (float)Math.toRadians(p.get("max_deg").getAsDouble());
      this.legAbduction = p.has("max_abduction_deg") ? (float)Math.toRadians(p.get("max_abduction_deg").getAsDouble()) : -1f;
      this.legExtra = p.has("extra_max_deg") ? (float)Math.toRadians(p.get("extra_max_deg").getAsDouble()) : 0f;
      if(p.has("exclude_clips")) {
        for(final var e : p.getAsJsonArray("exclude_clips")) {
          this.legExcludedClips.add(Integer.parseUnsignedInt(e.getAsString(), 16));
        }
      }
      if(p.has("exclude_keys")) {
        for(final var e : p.getAsJsonObject("exclude_keys").entrySet()) {
          final JsonArray arr = e.getValue().getAsJsonArray();
          this.legExcludedKeys.put(Integer.parseUnsignedInt(e.getKey(), 16), new int[] {arr.get(0).getAsInt(), arr.get(1).getAsInt()});
        }
      }
    }
    if(c.has("torso_lean")) {
      final JsonObject p = c.getAsJsonObject("torso_lean");
      this.torsoLean = true;
      this.leanMax = (float)Math.toRadians(p.get("max_deg").getAsDouble());
      this.leanStrength = p.get("strength").getAsFloat();
    }
    if(c.has("chest_turn")) {   // {"<clip hash>": {"8": -20.0, "9": -20.0}}: degrees about the hips' up axis, by engine key counter
      for(final var ce : c.getAsJsonObject("chest_turn").entrySet()) {
        final java.util.Map<Integer, Float> keys = new java.util.HashMap<>();
        for(final var ke : ce.getValue().getAsJsonObject().entrySet()) keys.put(Integer.parseInt(ke.getKey()), ke.getValue().getAsFloat());
        this.chestTurn.put(Integer.parseUnsignedInt(ce.getKey(), 16), keys);
      }
    }
    if(c.has("head_turn")) {   // {"<clip hash>": {"24": 14.0, ...}}: degrees about the hips' up axis (+ = counterclockwise)
      for(final var ce : c.getAsJsonObject("head_turn").entrySet()) {
        final java.util.Map<Integer, Float> keys = new java.util.HashMap<>();
        for(final var ke : ce.getValue().getAsJsonObject().entrySet()) keys.put(Integer.parseInt(ke.getKey()), ke.getValue().getAsFloat());
        this.headTurn.put(Integer.parseUnsignedInt(ce.getKey(), 16), keys);
      }
    }
    if(c.has("arm_to_other")) {   // {"<clip hash>": {"side": "Left", "out": 0.15, "down": 0.12, "fwd": 0.12, "reach": 0.95, "keys": {"40": 1.0}}}
      for(final var ce : c.getAsJsonObject("arm_to_other").entrySet()) {
        final JsonObject o = ce.getValue().getAsJsonObject();
        final ArmToOther a = new ArmToOther();
        if(o.has("side")) a.side = o.get("side").getAsString();
        a.out = o.has("out") ? o.get("out").getAsFloat() : 0.15f;
        a.down = o.has("down") ? o.get("down").getAsFloat() : 0.12f;
        a.fwd = o.has("fwd") ? o.get("fwd").getAsFloat() : 0.12f;
        a.reach = o.has("reach") ? o.get("reach").getAsFloat() : 0.95f;
        for(final var ke : o.getAsJsonObject("keys").entrySet()) a.weights.put(Integer.parseInt(ke.getKey()), ke.getValue().getAsFloat());
        this.armToOther.put(Integer.parseUnsignedInt(ce.getKey(), 16), a);
      }
    }
    if(c.has("cross_strike")) {
      for(final var ce : c.getAsJsonObject("cross_strike").entrySet()) {
        final JsonObject o = ce.getValue().getAsJsonObject();
        final CrossStrike cs = new CrossStrike();
        if(o.has("r_out")) cs.rOut = o.get("r_out").getAsFloat();
        if(o.has("r_down")) cs.rDown = o.get("r_down").getAsFloat();
        if(o.has("r_fwd")) cs.rFwd = o.get("r_fwd").getAsFloat();
        if(o.has("l_out")) cs.lOut = o.get("l_out").getAsFloat();
        if(o.has("l_down")) cs.lDown = o.get("l_down").getAsFloat();
        if(o.has("l_fwd")) cs.lFwd = o.get("l_fwd").getAsFloat();
        if(o.has("keys")) {
          for(final var ke : o.getAsJsonObject("keys").entrySet()) cs.weights.put(Integer.parseInt(ke.getKey()), ke.getValue().getAsFloat());
        }
        if(o.has("poses")) {
          for(final var pe : o.getAsJsonObject("poses").entrySet()) {
            final JsonObject po = pe.getValue().getAsJsonObject();
            final CrossKey ck = new CrossKey();
            ck.rOut = po.get("r_out").getAsFloat();
            ck.rDown = po.get("r_down").getAsFloat();
            ck.rFwd = po.get("r_fwd").getAsFloat();
            ck.lOut = po.get("l_out").getAsFloat();
            ck.lDown = po.get("l_down").getAsFloat();
            ck.lFwd = po.get("l_fwd").getAsFloat();
            ck.weight = po.has("w") ? po.get("w").getAsFloat() : 1f;
            vec(po.getAsJsonArray("r_pole"), ck.rPole);
            vec(po.getAsJsonArray("l_pole"), ck.lPole);
            cs.keyPoses.put(Integer.parseInt(pe.getKey()), ck);
          }
        }
        this.crossStrike.put(Integer.parseUnsignedInt(ce.getKey(), 16), cs);
      }
    }
    if(c.has("gather")) {   // {"<clip hash>": {"forward": 0.55, "down": 0.5, "gap": 0.3, "elbow_out": 0.3, "elbow_forward": 0.1, "keys": {"24": 0.25, ...}}}
      for(final var ce : c.getAsJsonObject("gather").entrySet()) {
        final JsonObject o = ce.getValue().getAsJsonObject();
        final Gather g = new Gather();
        g.forward = o.get("forward").getAsFloat();
        g.down = o.get("down").getAsFloat();
        g.gap = o.get("gap").getAsFloat();
        g.elbowOut = o.has("elbow_out") ? o.get("elbow_out").getAsFloat() : 0.3f;
        g.elbowForward = o.has("elbow_forward") ? o.get("elbow_forward").getAsFloat() : 0.1f;
        for(final var ke : o.getAsJsonObject("keys").entrySet()) g.weights.put(Integer.parseInt(ke.getKey()), ke.getValue().getAsFloat());
        this.gather.put(Integer.parseUnsignedInt(ce.getKey(), 16), g);
      }
    }
    if(c.has("effect_offset")) {   // {"<clip hash>": {"from": 24, "to": 34, "radius": 1500.0}}
      for(final var ce : c.getAsJsonObject("effect_offset").entrySet()) {
        final JsonObject o = ce.getValue().getAsJsonObject();
        final EffectOffset eo = new EffectOffset();
        eo.from = o.get("from").getAsInt();
        eo.to = o.get("to").getAsInt();
        eo.radius = o.has("radius") ? o.get("radius").getAsFloat() : 1500f;
        this.effectOffset.put(Integer.parseUnsignedInt(ce.getKey(), 16), eo);
      }
    }
    if(c.has("follow_chest")) {   // {"<clip hash>": [{"side": "Left", "from": 10, "to": 23}]}: that arm keeps its native shape relative to the final chest
      for(final var ce : c.getAsJsonObject("follow_chest").entrySet()) {
        final List<FollowArm> list = new ArrayList<>();
        for(final var e : ce.getValue().getAsJsonArray()) {
          final JsonObject o = e.getAsJsonObject();
          final FollowArm f = new FollowArm();
          f.side = o.get("side").getAsString();
          f.from = o.get("from").getAsInt();
          f.to = o.get("to").getAsInt();
          list.add(f);
        }
        this.followChest.put(Integer.parseUnsignedInt(ce.getKey(), 16), list);
      }
    }
    if(c.has("foot_aim")) {   // {"<clip hash>": [{"side": "Right", "from": 9, "to": 9, "dir": [0, -0.55, 0.83], "strength": 1.0}]}: dir = wanted toe direction in the hips frame
      for(final var ce : c.getAsJsonObject("foot_aim").entrySet()) {
        final List<FootAim> list = new ArrayList<>();
        for(final var e : ce.getValue().getAsJsonArray()) {
          final JsonObject o = e.getAsJsonObject();
          final FootAim f = new FootAim();
          f.side = o.get("side").getAsString();
          f.from = o.get("from").getAsInt();
          f.to = o.get("to").getAsInt();
          f.strength = o.has("strength") ? o.get("strength").getAsFloat() : 1f;
          vec(o.getAsJsonArray("dir"), f.dir);
          list.add(f);
        }
        this.footAim.put(Integer.parseUnsignedInt(ce.getKey(), 16), list);
      }
    }
    if(c.has("arm_out")) {   // {"<clip hash>": [{"side": "Left", "push": 0.35, "lift": 0.0, "keys": {"40": 1.0}}]}
      for(final var ce : c.getAsJsonObject("arm_out").entrySet()) {
        final List<ArmOut> list = new ArrayList<>();
        for(final var e : ce.getValue().getAsJsonArray()) {
          final JsonObject o = e.getAsJsonObject();
          final ArmOut a = new ArmOut();
          a.side = o.get("side").getAsString();
          a.limitWrist = o.has("limit_wrist") && o.get("limit_wrist").getAsBoolean();
          a.rollDeg = o.has("hand_roll_deg") ? o.get("hand_roll_deg").getAsFloat() : 0f;
          if(o.has("pole")) {
            a.pole = new Vector3f();
            vec(o.getAsJsonArray("pole"), a.pole);
          }
          for(final var ke : o.getAsJsonObject("keys").entrySet()) {
            final JsonArray v = ke.getValue().getAsJsonArray();
            a.spots.put(Integer.parseInt(ke.getKey()), new float[] {v.get(0).getAsFloat(), v.get(1).getAsFloat(), v.get(2).getAsFloat()});
          }
          list.add(a);
        }
        this.armOut.put(Integer.parseUnsignedInt(ce.getKey(), 16), list);
      }
    }
    if(c.has("hands_together")) {   // {"<clip hash>": {"gap": 0.12, "drop": 0.0, "keys": {"34": 0.33, "36": 1.0}}}
      for(final var ce : c.getAsJsonObject("hands_together").entrySet()) {
        final JsonObject o = ce.getValue().getAsJsonObject();
        final Together t = new Together();
        t.gap = o.get("gap").getAsFloat();
        t.drop = o.has("drop") ? o.get("drop").getAsFloat() : 0f;
        t.reach = o.has("reach") ? o.get("reach").getAsFloat() : 0f;
        t.twist = o.has("twist_deg") ? o.get("twist_deg").getAsFloat() : 0f;
        t.forward = o.has("forward") ? o.get("forward").getAsFloat() : 0f;
        for(final var ke : o.getAsJsonObject("keys").entrySet()) t.weights.put(Integer.parseInt(ke.getKey()), ke.getValue().getAsFloat());
        this.handsTogether.put(Integer.parseUnsignedInt(ce.getKey(), 16), t);
      }
    }
    if(c.has("arm_weights")) {   // {"<clip hash>": {"Left": {"34": 0.33, "36": 1.0}}}: that arm blends to the v3 shape by the engine key counter
      for(final var ce : c.getAsJsonObject("arm_weights").entrySet()) {
        final java.util.Map<String, java.util.Map<Integer, Float>> sides = new java.util.HashMap<>();
        for(final var se : ce.getValue().getAsJsonObject().entrySet()) {
          final java.util.Map<Integer, Float> keys = new java.util.HashMap<>();
          for(final var ke : se.getValue().getAsJsonObject().entrySet()) keys.put(Integer.parseInt(ke.getKey()), ke.getValue().getAsFloat());
          sides.put(se.getKey(), keys);
        }
        this.armWeights.put(Integer.parseUnsignedInt(ce.getKey(), 16), sides);
      }
    }
    if(c.has("splice")) {
      final JsonObject p = c.getAsJsonObject("splice");
      for(final var e : p.getAsJsonArray("clips")) this.spliceClips.add(Integer.parseUnsignedInt(e.getAsString(), 16));
      for(final var e : p.getAsJsonArray("full_arms")) this.spliceArms.add(e.getAsString());
      this.spliceBodyV3 = !p.has("body") || "v3".equals(p.get("body").getAsString());
      if(p.has("arm_v3_keys")) {
        for(final var e : p.getAsJsonObject("arm_v3_keys").entrySet()) {
          final java.util.Set<Integer> ks = new java.util.HashSet<>();
          for(final var k : e.getValue().getAsJsonArray()) ks.add(k.getAsInt());
          this.spliceArmV3Keys.put(e.getKey(), ks);
        }
      }
      if(p.has("v3_arm_ramp")) this.spliceRamp = new int[] {p.getAsJsonArray("v3_arm_ramp").get(0).getAsInt(), p.getAsJsonArray("v3_arm_ramp").get(1).getAsInt()};
    }
    if(c.has("chamber")) {
      final JsonObject p = c.getAsJsonObject("chamber");
      this.chamber = true;
      this.chamberTarget.set(p.get("out").getAsFloat(), p.get("down").getAsFloat(), p.get("forward").getAsFloat());
      this.chamberStrength = p.get("strength").getAsFloat();
    }
    if(c.has("punch_line")) {
      final JsonObject p = c.getAsJsonObject("punch_line");
      this.punchLine = true;
      this.lineStrength = p.get("line_strength").getAsFloat();
      this.rollRight = (float)Math.toRadians(p.get("roll_right_deg").getAsDouble());
      this.rollLeft = (float)Math.toRadians(p.get("roll_left_deg").getAsDouble());
      this.elbowOut = p.get("elbow_out").getAsFloat();
      this.elbowMax = (float)Math.toRadians(p.get("elbow_max_deg").getAsDouble());
    }
    final var features = System.getProperty("hdbattle.correctionFeatures", "hinges,wrists,twists,push,blends");
    this.hingesOn = features.contains("hinges");
    this.wristsOn = features.contains("wrists");
    this.twistsOn = features.contains("twists");
    this.pushOn = features.contains("push");
    this.blendsOn = features.contains("blends");
    this.ikOn = features.contains("ik");
    for(final var e : c.getAsJsonArray("hinges")) {
      final JsonObject o = e.getAsJsonObject();
      final Hinge h = new Hinge();
      h.joint = joint(rig, o.get("joint").getAsString());
      h.parent = rig.parentOf(h.joint);
      h.end = joint(rig, o.get("end").getAsString());
      h.restParent.set(rig.pivotOf(h.joint)).sub(rig.pivotOf(h.parent)).normalize();
      h.restChild.set(rig.pivotOf(h.end)).sub(rig.pivotOf(h.joint)).normalize();
      vec(o.getAsJsonArray("axis_local"), h.axisLocal);
      h.axisLocal.normalize();
      h.min = (float)Math.toRadians(o.get("min").getAsDouble());
      h.max = (float)Math.toRadians(o.get("max").getAsDouble());
      h.lateral = (float)Math.toRadians(o.get("lateral").getAsDouble());
      this.hinges.add(h);
    }
    for(final var e : c.getAsJsonArray("wrists")) {
      final JsonObject o = e.getAsJsonObject();
      final Wrist w = new Wrist();
      final String side = o.get("side").getAsString();
      w.joint = joint(rig, side + "Hand");
      w.forearm = joint(rig, side + "ForeArm");
      w.finger = joint(rig, side + "HandMiddle1");
      final Vector3f index = rig.pivotOf(joint(rig, side + "HandIndex1")), pinky = rig.pivotOf(joint(rig, side + "HandPinky1"));
      w.axial.set(rig.pivotOf(w.joint)).sub(rig.pivotOf(w.forearm)).normalize();
      w.knuckle.set(pinky).sub(index);
      w.knuckle.fma(-w.knuckle.dot(w.axial), w.axial).normalize();
      w.normal.set(w.axial).cross(w.knuckle).normalize();
      w.rest.set(rig.pivotOf(w.finger)).sub(rig.pivotOf(w.joint)).normalize();
      w.flexMax = (float)Math.toRadians(o.get("flex").getAsDouble());
      w.devMax = (float)Math.toRadians(o.get("deviation").getAsDouble());
      w.cone = (float)Math.toRadians(o.has("cone") ? o.get("cone").getAsDouble() : 80.0);
      this.wrists.add(w);
    }
    if(c.has("twists")) {
      for(final var e : c.getAsJsonArray("twists")) {
        final JsonObject o = e.getAsJsonObject();
        final Twist t = new Twist();
        t.upper = joint(rig, o.get("upper").getAsString());
        t.mid = joint(rig, o.get("mid").getAsString());
        t.lower = joint(rig, o.get("lower").getAsString());
        t.axisMid.set(rig.pivotOf(t.lower)).sub(rig.pivotOf(t.mid)).normalize();
        t.share = o.get("share").getAsFloat();
        this.twists.add(t);
      }
    }
    if(c.has("hand_ik")) {
      final JsonObject h = c.getAsJsonObject("hand_ik");
      this.ikWeight = Float.parseFloat(System.getProperty("hdbattle.ikWeight", h.get("weight").getAsString()));
      for(final var e : h.getAsJsonArray("sides")) {
        final JsonObject o = e.getAsJsonObject();
        final Ik ik = new Ik();
        final String side = o.get("side").getAsString();
        ik.arm = joint(rig, side + "Arm");
        ik.fore = joint(rig, side + "ForeArm");
        ik.hand = joint(rig, side + "Hand");
        ik.part = o.get("native_part").getAsInt();
        vec(o.getAsJsonArray("native_centroid"), ik.centroid);
        vec(o.getAsJsonArray("fist_local"), ik.fistLocal);
        ik.k = o.get("k").getAsFloat();
        this.iks.add(ik);
      }
    }
    if(c.has("blends")) {
      for(final var e : c.getAsJsonArray("blends")) {
        final JsonObject o = e.getAsJsonObject();
        final Blend b = new Blend();
        b.joint = joint(rig, o.get("joint").getAsString());
        b.from = joint(rig, o.get("from").getAsString());
        b.to = joint(rig, o.get("to").getAsString());
        b.t = o.get("t").getAsFloat();
        this.blends.add(b);
      }
    }
    if(c.has("push_out")) {
      final JsonObject p = c.getAsJsonObject("push_out");
      this.pushTolerance = p.get("tolerance").getAsFloat();
      this.pushIterations = p.get("iterations").getAsInt();
      this.armChainPush = p.has("mode") && "arm_chains".equals(p.get("mode").getAsString());
      for(final var e : p.getAsJsonArray("torso")) {
        final JsonObject o = e.getAsJsonObject();
        final Blob b = new Blob();
        b.joint = joint(rig, o.get("joint").getAsString());
        vec(o.getAsJsonArray("centre"), b.centre);
        vec(o.getAsJsonArray("radii"), b.radii);
        this.torso.add(b);
      }
      for(final var e : p.getAsJsonArray("limbs")) {
        final JsonObject o = e.getAsJsonObject();
        final Capsule k = new Capsule();
        k.from = joint(rig, o.get("from").getAsString());
        k.to = joint(rig, o.get("to").getAsString());
        k.radius = o.get("radius").getAsFloat();
        this.limbs.add(k);
      }
    }
  }

  private static int joint(final FieldPartyRigSkin rig, final String name) throws IOException {
    final int j = rig.jointIndex(name);
    if(j < 0) {
      throw new IOException("Corrections name an unknown joint " + name);
    }
    return j;
  }

  private static void vec(final JsonArray a, final Vector3f out) {
    out.set(a.get(0).getAsFloat(), a.get(1).getAsFloat(), a.get(2).getAsFloat());
  }

  @Override
  public void correct(final FieldPartyRigSkin rig, final Matrix3f[] m, final Model124 model) {
    final Integer clip = this.spliceClips.isEmpty() && this.armWeights.isEmpty() && this.handsTogether.isEmpty() && this.armOut.isEmpty() && this.followChest.isEmpty() && this.footAim.isEmpty() && this.chestTurn.isEmpty() && this.headTurn.isEmpty() && this.armToOther.isEmpty() && this.crossStrike.isEmpty() && this.effectOffset.isEmpty() ? null : this.clipHash(model);
    if(!this.crossStrike.isEmpty()) {
      final int k = keyOverride != null ? keyOverride : model != null ? model.currentKeyframe_94 : 0;
      final CrossStrike cs = clip != null ? this.crossStrike.get(clip) : null;
      if(cs == null || (!cs.weights.containsKey(k) && !cs.keyPoses.containsKey(k))) activeTrailModel = null;
    }
    if(!this.effectOffset.isEmpty()) {
      final int k = keyOverride != null ? keyOverride : model != null ? model.currentKeyframe_94 : 0;
      final EffectOffset eo = clip != null ? this.effectOffset.get(clip) : null;
      if(eo == null || k < eo.from || k > eo.to) activeEffectTarget = null;
    }
    if(clip != null && (this.followChest.containsKey(clip) || this.footAim.containsKey(clip)) && !this.handsTogether.containsKey(clip)) {   // clips with a hands_together entry take that branch (it also applies chest_turn, follow_chest and arm_out)
      // Per-clip native-arm / foot fixes (user review of Hex Hammer): the full pipeline runs first; then a named arm takes its NATIVE shape carried rigidly with the final chest (so the chest-turn solve
      // cannot flip its elbow), and a named foot is turned about the ankle so the toes point forward and down in the hips frame.
      final Matrix3f[] raw = new Matrix3f[m.length];
      for(int j = 0; j < m.length; j++) raw[j] = new Matrix3f(m[j]);
      this.pipeline(rig, m, model, true);
      final int key = keyOverride != null ? keyOverride : model != null ? model.currentKeyframe_94 : 0;
      final int chest = rig.jointIndex("Spine2");
      for(final FollowArm f : this.followChest.getOrDefault(clip, List.of())) {
        if(key < f.from || key > f.to) continue;
        final Matrix3f delta = new Matrix3f(m[chest]).mul(new Matrix3f(raw[chest]).transpose());
        final int arm = rig.jointIndex(f.side + "Arm");
        for(int j = 0; j < m.length; j++) if(rig.isInSubtree(j, arm)) m[j].set(new Matrix3f(delta).mul(raw[j]));
        this.limitWristOf(rig, m, f.side);   // the native hand orientation can sit outside a human wrist range once the arm is carried with the chest
      }
      if(this.armOut.containsKey(clip)) this.applyArmOut(rig, m, model, clip);
      for(final FootAim f : this.footAim.getOrDefault(clip, List.of())) {
        if(key < f.from || key > f.to) continue;
        final Matrix3f hips = m[rig.jointIndex("Hips")];
        final Vector3f[] p = rig.chainPositions(m);
        final int foot = rig.jointIndex(f.side + "Foot"), toe = rig.jointIndex(f.side + "ToeBase");
        final Vector3f current = new Vector3f(p[toe]).sub(p[foot]);
        final Vector3f wanted = hips.transform(new Vector3f(f.dir)).normalize();
        if(current.lengthSquared() < 1e-8f) continue;
        final Quaternionf q = new Quaternionf().rotationTo(current.normalize(), wanted);
        rig.rotateSubtree(m, foot, new Matrix3f().set(new Quaternionf().slerp(q, f.strength)));
      }
      this.restoreBlends(rig, m);
      return;
    }
    if(clip != null && this.armOut.containsKey(clip) && !this.handsTogether.containsKey(clip)) {
      this.pipeline(rig, m, model, true);
      this.applyChestTurn(rig, m, clip, keyOverride != null ? keyOverride : model != null ? model.currentKeyframe_94 : 0);
      this.applyArmOut(rig, m, model, clip);
      this.restoreBlends(rig, m);
      return;
    }
    if(clip != null && this.handsTogether.containsKey(clip)) {
      // Charge-up pose (user review of Ferry of Styx animation 18, "Kamehameha" hands together at the hip): the left hand is brought next to the right hand in front of the body,
      // the elbow out and down, the hand keeps its orientation, the right arm is untouched; applied by key counter weight.
      final Matrix3f[] raw0 = new Matrix3f[m.length];
      for(int j = 0; j < m.length; j++) raw0[j] = new Matrix3f(m[j]);
      this.pipeline(rig, m, model, true);
      final int key = keyOverride != null ? keyOverride : model != null ? model.currentKeyframe_94 : 0;
      this.applyChestTurn(rig, m, clip, key);
      this.applyGather(rig, m, clip, key);
      final Together t = this.handsTogether.get(clip);
      final Float w = t.weights.get(key);
      if(w != null && w > 0f && t.twist != 0f) {
        // Turn the chest above the hips (signed, degrees in the payload) so the left shoulder comes forward and the left hand can reach the right hand; head and both wrists stay where they were.
        final Matrix3f hipsT = m[rig.jointIndex("Hips")];
        final Vector3f up = hipsT.transform(new Vector3f(0, 1, 0)).normalize();
        final Vector3f[] before = rig.chainPositions(m);
        final int head = rig.jointIndex("Head"), lh0 = rig.jointIndex("LeftHand"), rh0 = rig.jointIndex("RightHand");
        final Matrix3f[] saved = new Matrix3f[m.length];
        for(int j = 0; j < m.length; j++) if(rig.isInSubtree(j, head) || rig.isInSubtree(j, lh0) || rig.isInSubtree(j, rh0)) saved[j] = new Matrix3f(m[j]);
        rig.rotateSubtree(m, rig.jointIndex("Spine"), new Matrix3f().rotation((float)Math.toRadians(t.twist) * w, up.x, up.y, up.z));
        for(int j = 0; j < m.length; j++) if(saved[j] != null) m[j].set(saved[j]);
        for(final String side : new String[] {"Left", "Right"}) {
          final Vector3f[] now = rig.chainPositions(m);
          final Vector3f pole = new Vector3f(now[rig.jointIndex(side + "ForeArm")]).sub(now[rig.jointIndex(side + "Arm")]);
          if(side.equals("Right")) this.placeWrist(rig, m, side, before[rig.jointIndex("RightHand")], pole);
        }
      }
      if(w != null && w > 0f) {
        final Matrix3f hips = m[rig.jointIndex("Hips")];
        final Vector3f[] p = rig.chainPositions(m);
        final int la = rig.jointIndex("LeftArm"), lf = rig.jointIndex("LeftForeArm"), lh = rig.jointIndex("LeftHand"), rh = rig.jointIndex("RightHand");
        final float total = p[la].distance(p[lf]) + p[lf].distance(p[lh]);
        final Vector3f out = hips.transform(new Vector3f(1, 0, 0)).normalize(), down = hips.transform(new Vector3f(0, -1, 0)).normalize(), fwd = hips.transform(new Vector3f(0, 0, 1)).normalize();
        final Vector3f goal = new Vector3f(p[rh]).fma(t.gap * total, out).fma(t.drop * total, down);
        if(t.forward != 0f) {
          // Both fists come forward of the belly first (humerus swung anteriorly, elbows tucked in), then the left fist is set beside the right one with the gap.
          final int ra = rig.jointIndex("RightArm"), rf = rig.jointIndex("RightForeArm");
          final Vector3f rTarget = new Vector3f(p[rh]).fma(t.forward * total * w, fwd);
          final Vector3f rAim = new Vector3f(rTarget).sub(p[ra]).normalize();
          final Vector3f rCur = new Vector3f(p[rf]).sub(p[ra]);
          rCur.fma(-rCur.dot(rAim), rAim);
          final Vector3f rPole = new Vector3f(out).mul(-0.3f).fma(0.9f, down).fma(-0.3f, fwd);
          rPole.fma(-rPole.dot(rAim), rAim);
          if(rCur.lengthSquared() > 1e-8f && rPole.lengthSquared() > 1e-8f) this.placeWrist(rig, m, "Right", rTarget, new Vector3f(rCur).normalize().lerp(rPole.normalize(), w));
          final Vector3f[] p2 = rig.chainPositions(m);
          goal.set(p2[rh]).fma(t.gap * total, out).fma(t.drop * total, down);
          p[rh].set(p2[rh]);
        }
        final Vector3f reachVec = new Vector3f(goal).sub(p[la]);
        if(t.reach > 0f && reachVec.length() > t.reach * total) goal.set(p[la]).fma(t.reach * total, reachVec.normalize());   // a nearly straight arm cannot swing its elbow out: keep it bent
        final Vector3f target = new Vector3f(p[lh]).lerp(goal, w);
        final Vector3f pole = t.forward != 0f ? new Vector3f(out).mul(0.2f).fma(0.9f, down).fma(-0.3f, fwd) : new Vector3f(out).mul(0.8f).fma(0.6f, down).fma(-0.2f, fwd);   // elbow tucked down and in, not out
        final Vector3f aim = new Vector3f(target).sub(p[la]).normalize();
        final Vector3f current = new Vector3f(p[lf]).sub(p[la]);
        current.fma(-current.dot(aim), aim).normalize();
        pole.fma(-pole.dot(aim), aim).normalize();
        this.placeWrist(rig, m, "Left", target, new Vector3f(current).lerp(pole, w));
      }
      this.applyFollow(rig, m, raw0, clip, key);
      if(this.armOut.containsKey(clip)) this.applyArmOut(rig, m, model, clip);
      this.applyArmToOther(rig, m, clip, key);
      this.applyCrossStrike(rig, raw0, m, model, clip, key);
      this.applyHeadTurn(rig, m, clip, key);
      this.updateEffectOffset(rig, raw0, m, model, clip, key);
      this.restoreBlends(rig, m);
      return;
    }
    if(clip != null && this.armWeights.containsKey(clip)) {
      // Per-clip arm substitution (user review of Ferry of Styx animation 18): body, legs and the other arm keep the full corrections; the named arm takes the v3 shape with a per-key weight.
      final Matrix3f[] full = new Matrix3f[m.length], v3 = new Matrix3f[m.length];
      for(int j = 0; j < m.length; j++) {
        full[j] = new Matrix3f(m[j]);
        v3[j] = new Matrix3f(m[j]);
      }
      this.pipeline(rig, full, model, true);
      this.pipeline(rig, v3, model, false);
      for(int j = 0; j < m.length; j++) m[j].set(full[j]);
      final int key = keyOverride != null ? keyOverride : model != null ? model.currentKeyframe_94 : 0;
      final int chest = rig.jointIndex("Spine2");
      for(final var e : this.armWeights.get(clip).entrySet()) {
        final Float w = e.getValue().get(key);
        if(w == null || w <= 0f) continue;
        final Matrix3f d3 = new Matrix3f(full[chest]).mul(new Matrix3f(v3[chest]).transpose());
        final int arm = rig.jointIndex(e.getKey() + "Arm");
        for(int j = 0; j < m.length; j++) {
          if(!rig.isInSubtree(j, arm)) continue;
          final Matrix3f b = new Matrix3f(d3).mul(v3[j]);
          m[j].set(w >= 1f ? b : new Matrix3f().set(new Quaternionf().setFromNormalized(full[j]).slerp(new Quaternionf().setFromNormalized(b), w)));
        }
      }
      if(this.blendsOn) {   // the v3 pass above overwrote the skin-only neck blend: restore it from the final pose
        for(final Blend b : this.blends) {
          rig.setSkinMapping(b.joint, new Matrix3f().set(new Quaternionf().setFromNormalized(m[b.from]).slerp(new Quaternionf().setFromNormalized(m[b.to]), b.t)));
        }
      }
      return;
    }
    if(clip == null || !this.spliceClips.contains(clip)) {
      this.pipeline(rig, m, model, true);
      return;
    }
    // Spliced clip (user review of Omni-Sweep animation 19): the body, legs and the other arm come from the v3 behaviour (no knee aim, lean limit or arm chamber),
    // while the named arm(s) keep the full-correction shape, carried rigidly with the chest so they attach to the v3 torso.
    final Matrix3f[] full = new Matrix3f[m.length], v3 = new Matrix3f[m.length];
    for(int j = 0; j < m.length; j++) {
      full[j] = new Matrix3f(m[j]);
      v3[j] = new Matrix3f(m[j]);
    }
    this.pipeline(rig, full, model, true);
    this.pipeline(rig, v3, model, false);
    final Matrix3f[] body = this.spliceBodyV3 ? v3 : full;   // body, legs and head
    final int chest = rig.jointIndex("Spine2");
    for(int j = 0; j < m.length; j++) m[j].set(body[j]);
    final int key = keyOverride != null ? keyOverride : model != null ? model.currentKeyframe_94 : 0;
    final float v3Weight = this.spliceRamp == null ? 1f : smooth((key - this.spliceRamp[0]) / (float)Math.max(1, this.spliceRamp[1] - this.spliceRamp[0]));   // how much of the v3 arm shape the non-full arm takes
    for(final String side : new String[] {"Left", "Right"}) {
      final boolean fullArm = this.spliceArms.contains(side);
      final java.util.Set<Integer> keys = this.spliceArmV3Keys.get(side);
      final float w = keys != null && keys.contains(key) ? 1f : fullArm ? 0f : v3Weight;   // per-key override: those keys take the v3 shape for that arm
      final Matrix3f d3 = new Matrix3f(body[chest]).mul(new Matrix3f(v3[chest]).transpose()), dFull = new Matrix3f(body[chest]).mul(new Matrix3f(full[chest]).transpose());
      final int arm = rig.jointIndex(side + "Arm");
      for(int j = 0; j < m.length; j++) {
        if(!rig.isInSubtree(j, arm)) continue;
        final Matrix3f a = new Matrix3f(dFull).mul(full[j]), b = new Matrix3f(d3).mul(v3[j]);
        if(w <= 0f) m[j].set(a);
        else if(w >= 1f) m[j].set(b);
        else m[j].set(new Matrix3f().set(new Quaternionf().setFromNormalized(a).slerp(new Quaternionf().setFromNormalized(b), w)));
      }
    }
    if(this.blendsOn) {   // the skin-only neck blend must follow the final pose
      for(final Blend b : this.blends) {
        rig.setSkinMapping(b.joint, new Matrix3f().set(new Quaternionf().setFromNormalized(m[b.from]).slerp(new Quaternionf().setFromNormalized(m[b.to]), b.t)));
      }
    }
  }

  /** Turn the whole upper body (chest, head, both arms, rigidly) about the hips' up axis by the payload degrees for this clip and key (user review of Ferry of Styx animation 18: the HD body faced
   * more sideways/forward than the native model). Negative degrees turn toward the character's right (the left shoulder comes forward). */
  private void applyChestTurn(final FieldPartyRigSkin rig, final Matrix3f[] m, final int clip, final int key) {
    final java.util.Map<Integer, Float> keys = this.chestTurn.get(clip);
    if(keys == null) return;
    final Float deg = keys.get(key);
    if(deg == null || deg == 0f) return;
    final Vector3f up = m[rig.jointIndex("Hips")].transform(new Vector3f(0, 1, 0)).normalize();
    rig.rotateSubtree(m, rig.jointIndex("Spine"), new Matrix3f().rotation((float)Math.toRadians(deg), up.x, up.y, up.z));
  }

  private void applyHeadTurn(final FieldPartyRigSkin rig, final Matrix3f[] m, final int clip, final int key) {
    final java.util.Map<Integer, Float> keys = this.headTurn.get(clip);
    if(keys == null) return;
    final Float deg = keys.get(key);
    if(deg == null || deg == 0f) return;
    final Vector3f up = m[rig.jointIndex("Hips")].transform(new Vector3f(0, 1, 0)).normalize();
    rig.rotateSubtree(m, rig.jointIndex("Head"), new Matrix3f().rotation((float)Math.toRadians(deg), up.x, up.y, up.z));
  }

  private void applyCrossStrike(final FieldPartyRigSkin rig, final Matrix3f[] raw, final Matrix3f[] m, final Model124 model, final int clip, final int key) {
    final CrossStrike cs = this.crossStrike.get(clip);
    if(cs == null) return;
    final CrossKey kp = cs.keyPoses.get(key);
    final Float wObj = kp != null ? Float.valueOf(kp.weight) : cs.weights.get(key);
    if(wObj == null || wObj <= 0f) {
      activeTrailModel = null;
      return;
    }
    final float w = wObj;
    final float rOut = kp != null ? kp.rOut : cs.rOut, rDown = kp != null ? kp.rDown : cs.rDown, rFwd = kp != null ? kp.rFwd : cs.rFwd;
    final float lOut = kp != null ? kp.lOut : cs.lOut, lDown = kp != null ? kp.lDown : cs.lDown, lFwd = kp != null ? kp.lFwd : cs.lFwd;
    final Matrix3f chest = m[rig.jointIndex("Spine2")];
    final Vector3f out = chest.transform(new Vector3f(1, 0, 0)).normalize(), down = chest.transform(new Vector3f(0, -1, 0)).normalize(), fwd = chest.transform(new Vector3f(0, 0, 1)).normalize();
    final Vector3f[] p = rig.chainPositions(m);
    final int la = rig.jointIndex("LeftArm"), lf = rig.jointIndex("LeftForeArm"), lh = rig.jointIndex("LeftHand"), ra = rig.jointIndex("RightArm"), rf = rig.jointIndex("RightForeArm"), rh = rig.jointIndex("RightHand");
    final float total = (p[la].distance(p[lf]) + p[lf].distance(p[lh]) + p[ra].distance(p[rf]) + p[rf].distance(p[rh])) / 2f;
    final Vector3f midShoulder = new Vector3f(p[la]).add(p[ra]).mul(0.5f);

    final Vector3f rGoal = new Vector3f(midShoulder).fma(rOut * total, out).fma(rDown * total, down).fma(rFwd * total, fwd);
    final Vector3f rTarget = new Vector3f(p[rh]).lerp(rGoal, w);
    final Vector3f rAim = new Vector3f(rTarget).sub(p[ra]).normalize();
    final Vector3f rCur = new Vector3f(p[rf]).sub(p[ra]);
    rCur.fma(-rCur.dot(rAim), rAim);
    final Vector3f rPole = kp != null
      ? new Vector3f(out).mul(kp.rPole.x).fma(kp.rPole.y, down).fma(kp.rPole.z, fwd)
      : new Vector3f(fwd).mul(0.65f).fma(0.65f, down).fma(-0.30f, out);
    rPole.fma(-rPole.dot(rAim), rAim);
    if(rCur.lengthSquared() >= 1e-8f && rPole.lengthSquared() >= 1e-8f) {
      this.placeWrist(rig, m, "Right", rTarget, new Vector3f(rCur).normalize().lerp(rPole.normalize(), w));
      this.limitWristOf(rig, m, "Right");
    }

    final Vector3f[] p2 = rig.chainPositions(m);
    final Vector3f mid2 = new Vector3f(p2[la]).add(p2[ra]).mul(0.5f);
    final Vector3f lGoal = new Vector3f(mid2).fma(lOut * total, out).fma(lDown * total, down).fma(lFwd * total, fwd);
    final Vector3f lTarget = new Vector3f(p2[lh]).lerp(lGoal, w);
    final Vector3f lAim = new Vector3f(lTarget).sub(p2[la]).normalize();
    final Vector3f lCur = new Vector3f(p2[lf]).sub(p2[la]);
    lCur.fma(-lCur.dot(lAim), lAim);
    final Vector3f lPole = kp != null
      ? new Vector3f(out).mul(kp.lPole.x).fma(kp.lPole.y, down).fma(kp.lPole.z, fwd)
      : new Vector3f(fwd).mul(0.90f).fma(0.15f, down).fma(0.30f, out);
    lPole.fma(-lPole.dot(lAim), lAim);
    if(lCur.lengthSquared() >= 1e-8f && lPole.lengthSquared() >= 1e-8f) {
      this.placeWrist(rig, m, "Left", lTarget, new Vector3f(lCur).normalize().lerp(lPole.normalize(), w));
      this.limitWristOf(rig, m, "Left");
    }

    if(model != null) {
      final Vector3f[] pRaw = rig.chainPositions(raw);
      final Vector3f[] pFinal = rig.chainPositions(m);
      final Vector3f deltaModel = new Vector3f(pFinal[rh]).sub(pRaw[rh]);
      final MV root = new MV();
      Graphics.GsGetLw(model.coord2_14, root);
      root.transform(deltaModel, activeTrailDelta);
      activeTrailModel = model;
    }
  }

  public static Vector3f trailOriginOffset(final Model124 model) {
    return model != null && model == activeTrailModel ? activeTrailDelta : null;
  }

  private void applyArmToOther(final FieldPartyRigSkin rig, final Matrix3f[] m, final int clip, final int key) {
    final ArmToOther a = this.armToOther.get(clip);
    if(a == null) return;
    final Float w = a.weights.get(key);
    if(w == null || w <= 0f) return;
    final String other = a.side.equals("Left") ? "Right" : "Left";
    final int arm = rig.jointIndex(a.side + "Arm"), fore = rig.jointIndex(a.side + "ForeArm"), hand = rig.jointIndex(a.side + "Hand"), otherHand = rig.jointIndex(other + "Hand");
    final Matrix3f chest = m[rig.jointIndex("Spine2")];
    final Vector3f out = chest.transform(new Vector3f(1, 0, 0)).normalize(), down = chest.transform(new Vector3f(0, -1, 0)).normalize(), fwd = chest.transform(new Vector3f(0, 0, 1)).normalize();
    final Vector3f[] p = rig.chainPositions(m);
    final float total = p[arm].distance(p[fore]) + p[fore].distance(p[hand]);
    final Vector3f goal = new Vector3f(p[otherHand]).fma(a.out * total, out).fma(a.down * total, down).fma(a.fwd * total, fwd);
    final Vector3f reachVec = new Vector3f(goal).sub(p[arm]);
    if(a.reach > 0f && reachVec.length() > a.reach * total) goal.set(p[arm]).fma(a.reach * total, reachVec.normalize());
    final Vector3f target = new Vector3f(p[hand]).lerp(goal, w);
    final Vector3f aim = new Vector3f(target).sub(p[arm]).normalize();
    final Vector3f current = new Vector3f(p[fore]).sub(p[arm]);
    current.fma(-current.dot(aim), aim);
    final Vector3f pole = new Vector3f(fwd).mul(0.8f).fma(0.4f, down).fma(a.side.equals("Left") ? 0.2f : -0.2f, out);
    pole.fma(-pole.dot(aim), aim);
    if(current.lengthSquared() < 1e-8f || pole.lengthSquared() < 1e-8f) return;
    this.placeWrist(rig, m, a.side, target, new Vector3f(current).normalize().lerp(pole.normalize(), w));
    this.limitWristOf(rig, m, a.side);
  }

  /** Two-handed energy gather (user review of Ferry of Styx animation 18, draw frames 96/100): both forearms come forward in front of the lower sternum and the hands converge on a shared point with a small
   * gap between them; the elbows stay bent and the humeri are adducted a little. Positions are in the final chest frame, in arm lengths: centre = mid-shoulder + forward x fwd + down x down; each wrist sits
   * gap/2 either side of the centre along the shoulder axis. Blended by the key weight from the pose the earlier stages produced. */
  private void applyGather(final FieldPartyRigSkin rig, final Matrix3f[] m, final int clip, final int key) {
    final Gather g = this.gather.get(clip);
    if(g == null) return;
    final Float w = g.weights.get(key);
    if(w == null || w <= 0f) return;
    final Matrix3f chest = m[rig.jointIndex("Spine2")];
    final Vector3f fwd = chest.transform(new Vector3f(0, 0, 1)).normalize(), down = chest.transform(new Vector3f(0, -1, 0)).normalize(), out = chest.transform(new Vector3f(1, 0, 0)).normalize();
    final Vector3f[] p = rig.chainPositions(m);
    final int la = rig.jointIndex("LeftArm"), lf = rig.jointIndex("LeftForeArm"), lh = rig.jointIndex("LeftHand"), ra = rig.jointIndex("RightArm"), rf = rig.jointIndex("RightForeArm"), rh = rig.jointIndex("RightHand");
    final float total = (p[la].distance(p[lf]) + p[lf].distance(p[lh]) + p[ra].distance(p[rf]) + p[rf].distance(p[rh])) / 2f;
    final Vector3f centre = new Vector3f(p[la]).add(p[ra]).mul(0.5f).fma(g.forward * total, fwd).fma(g.down * total, down);
    for(final String side : new String[] {"Left", "Right"}) {
      final float sign = side.equals("Left") ? 1f : -1f;
      final int arm = side.equals("Left") ? la : ra, fore = side.equals("Left") ? lf : rf, hand = side.equals("Left") ? lh : rh;
      final Vector3f[] now = rig.chainPositions(m);
      final Vector3f goal = new Vector3f(centre).fma(sign * g.gap * 0.5f * total, out);
      final Vector3f target = new Vector3f(now[hand]).lerp(goal, w);
      final Vector3f aim = new Vector3f(target).sub(now[arm]).normalize();
      final Vector3f current = new Vector3f(now[fore]).sub(now[arm]);
      current.fma(-current.dot(aim), aim);
      final Vector3f pole = new Vector3f(down).mul(0.8f).fma(sign * g.elbowOut, out).fma(g.elbowForward, fwd);
      pole.fma(-pole.dot(aim), aim);
      if(current.lengthSquared() < 1e-8f || pole.lengthSquared() < 1e-8f) continue;
      this.placeWrist(rig, m, side, target, new Vector3f(current).normalize().lerp(pole.normalize(), w));
    }
  }

  /** A named arm keeps its NATIVE shape (rotations before any correction) carried rigidly with the final chest, then gets the wrist limit. */
  private void applyFollow(final FieldPartyRigSkin rig, final Matrix3f[] m, final Matrix3f[] raw, final int clip, final int key) {
    final int chest = rig.jointIndex("Spine2");
    for(final FollowArm f : this.followChest.getOrDefault(clip, List.of())) {
      if(key < f.from || key > f.to) continue;
      final Matrix3f delta = new Matrix3f(m[chest]).mul(new Matrix3f(raw[chest]).transpose());
      final int arm = rig.jointIndex(f.side + "Arm");
      for(int j = 0; j < m.length; j++) if(rig.isInSubtree(j, arm)) m[j].set(new Matrix3f(delta).mul(raw[j]));
      this.limitWristOf(rig, m, f.side);
    }
  }

  private void limitWristOf(final FieldPartyRigSkin rig, final Matrix3f[] m, final String side) {
    final int hand = rig.jointIndex(side + "Hand");
    for(final Wrist w : this.wrists) {
      if(w.joint == hand) this.limitWrist(rig, m, w);
    }
  }

  private void restoreBlends(final FieldPartyRigSkin rig, final Matrix3f[] m) {
    if(!this.blendsOn) return;
    for(final Blend b : this.blends) {
      rig.setSkinMapping(b.joint, new Matrix3f().set(new Quaternionf().setFromNormalized(m[b.from]).slerp(new Quaternionf().setFromNormalized(m[b.to]), b.t)));
    }
  }

  /** Move a raised wrist outward (hips frame, away from the midline) by weight x push x arm length so the forearm clears the head (user review of Ferry of Styx animation 18, draw frame 108). */
  private void applyArmOut(final FieldPartyRigSkin rig, final Matrix3f[] m, final Model124 model, final int clip) {
    final int key = keyOverride != null ? keyOverride : model != null ? model.currentKeyframe_94 : 0;
    for(final ArmOut a : this.armOut.get(clip)) {
      final float[] spot = a.spots.get(key);   // wrist position relative to its shoulder in the hips frame (x = character left, y up, z forward), in arm lengths
      if(spot == null) continue;
      final Matrix3f hips = m[rig.jointIndex("Hips")];
      final Vector3f[] p = rig.chainPositions(m);
      final int arm = rig.jointIndex(a.side + "Arm"), fore = rig.jointIndex(a.side + "ForeArm"), hand = rig.jointIndex(a.side + "Hand");
      final float total = p[arm].distance(p[fore]) + p[fore].distance(p[hand]);
      final Vector3f target = hips.transform(new Vector3f(spot[0], spot[1], spot[2]).mul(total)).add(p[arm]);
      final Vector3f aim = new Vector3f(target).sub(p[arm]).normalize();
      final Vector3f current = new Vector3f(p[fore]).sub(p[arm]);
      current.fma(-current.dot(aim), aim);
      final Vector3f out = hips.transform(new Vector3f(a.side.equals("Left") ? 1f : -1f, 0, 0)).normalize();
      final Vector3f pole = a.pole != null ? hips.transform(new Vector3f(a.pole)).normalize() : hips.transform(new Vector3f(0, -1, 0)).normalize().mul(0.9f).fma(0.2f, out);   // default: elbow below the raised fist (uppercut); payload may name the elbow direction
      pole.fma(-pole.dot(aim), aim);
      if(current.lengthSquared() < 1e-8f || pole.lengthSquared() < 1e-8f) continue;
      this.placeWrist(rig, m, a.side, target, pole.normalize());
      if(a.limitWrist) this.limitWristOf(rig, m, a.side);
      if(a.rollDeg != 0f) {   // turn the hand about the forearm axis (user: right hand upside down at Hex Hammer draw frame 95)
        final Vector3f[] q = rig.chainPositions(m);
        final Vector3f axis = new Vector3f(q[hand]).sub(q[fore]).normalize();
        rig.rotateSubtree(m, hand, new Matrix3f().rotation((float)Math.toRadians(a.rollDeg), axis.x, axis.y, axis.z));
      }
    }
  }

  /** Hash of the playing clip's first keyframe (the one HdBattleCapture writes), or the test override. */
  private Integer clipHash(final Model124 model) {
    if(clipHashOverride != null) return clipHashOverride;
    if(model == null || model.keyframes_90 == null || model.keyframes_90.length == 0) return null;
    if(this.clipHashSource != model.keyframes_90) {
      int hash = 17;
      for(final var k : model.keyframes_90[0]) {
        hash = hash * 31 + Float.floatToIntBits(k.rotate_00.x) * 7 + Float.floatToIntBits(k.rotate_00.y) * 13 + Float.floatToIntBits(k.rotate_00.z) * 29 + Float.floatToIntBits(k.translate_06.x);
      }
      this.clipHashCached = hash;
      this.clipHashSource = model.keyframes_90;
    }
    return this.clipHashCached;
  }

  /** @param full false = skip the stages added after v3 (knee aim, torso lean limit, arm chamber) */
  private void pipeline(final FieldPartyRigSkin rig, final Matrix3f[] m, final Model124 model, final boolean full) {
    if(this.twistsOn) {
      for(final Twist t : this.twists) {
        if(this.distributeTwist(rig, m, t)) {
          FIRED[2]++;
        }
      }
    }
    if(this.ikOn) {
      for(final Ik ik : this.iks) {
        if(this.placeHand(rig, m, model, ik)) {
          FIRED[6]++;
        }
      }
    }
    if(full && this.legPole && !this.legExcluded(model)) this.aimKnees(rig, m);
    if(this.hingesOn) {
      for(final Hinge h : this.hinges) {
        if(this.limitHinge(rig, m, h)) {
          FIRED[0]++;
        }
      }
    }
    if(full && this.torsoLean) this.limitTorsoLean(rig, m);
    if(this.punchTorso) this.alignPunchTorso(rig, m);
    if(this.punchLine) this.straightenPunches(rig, m);
    if(full && this.chamber) this.chamberArms(rig, m);
    if(this.elbowClearance) this.clearElbows(rig, m);
    if(this.punchLine) this.liftGuardElbows(rig, m);
    if(this.wristsOn) {
      for(final Wrist w : this.wrists) {
        if(this.limitWrist(rig, m, w)) {
          FIRED[1]++;
        }
      }
    }
    if(this.pushOn && !this.torso.isEmpty() && this.pushOut(rig, m)) {
      FIRED[3]++;
    }
    if(this.blendsOn) {
      // Use the final pose, including the optional chest turn, for skin-only twist sharing.
      for(final Blend b : this.blends) {
        final Quaternionf q = new Quaternionf().setFromNormalized(m[b.from]).slerp(new Quaternionf().setFromNormalized(m[b.to]), b.t);
        rig.setSkinMapping(b.joint, new Matrix3f().set(q));
        FIRED[4]++;
      }
    }
  }

  /**
   * Two-bone arm solve (phase 2): the HD fist is brought toward the SCALED native fist (HD shoulder + k x (native hand part centroid - HD shoulder)), blended with the rotation copy by the weight;
   * the elbow keeps the direction the rotation copy gave it (pole), the hand keeps its native orientation.
   */
  private boolean placeHand(final FieldPartyRigSkin rig, final Matrix3f[] m, final Model124 model, final Ik ik) {
    final Vector3f root = rig.rootPosition(model);
    Vector3f[] pos = rig.chainPositions(m);
    final Vector3f shoulder = new Vector3f(pos[ik.arm]).add(root), elbow = new Vector3f(pos[ik.fore]).add(root), wrist = new Vector3f(pos[ik.hand]).add(root);
    final Vector3f fistOffset = m[ik.hand].transform(new Vector3f(ik.fistLocal).mul(rig.scale()));
    final var coord = model.modelParts_00[ik.part].coord2_04.coord;
    final Vector3f nativeHand = new Matrix3f(coord).transform(new Vector3f(ik.centroid)).add(coord.transfer);
    final Vector3f target = new Vector3f(nativeHand).sub(shoulder).mul(ik.k).add(shoulder);
    final Vector3f wristTarget = new Vector3f(target).sub(fistOffset);
    wristTarget.sub(wrist).mul(this.ikWeight).add(wrist);
    final float l1 = elbow.distance(shoulder), l2 = wrist.distance(elbow);
    final float d = Math.max(Math.abs(l1 - l2) + 0.02f * l1, Math.min(l1 + l2 - 0.02f * l1, wristTarget.distance(shoulder)));
    final Vector3f dir = new Vector3f(wristTarget).sub(shoulder);
    if(dir.lengthSquared() < 1e-6f || !Float.isFinite(d)) {
      return false;
    }
    dir.normalize();
    final Vector3f pole = new Vector3f(elbow).sub(shoulder);
    pole.fma(-pole.dot(dir), dir);
    if(pole.lengthSquared() < 1e-6f) {
      return false;
    }
    pole.normalize();
    final float cosA = Math.max(-1f, Math.min(1f, (l1 * l1 + d * d - l2 * l2) / (2f * l1 * d))), sinA = (float)Math.sqrt(1f - cosA * cosA);
    final Vector3f elbowTarget = new Vector3f(dir).mul(cosA * l1).fma(sinA * l1, pole).add(shoulder);
    final Matrix3f[] handOriginal = new Matrix3f[m.length];
    for(int k = 0; k < m.length; k++) {
      if(rig.isInSubtree(k, ik.hand)) {
        handOriginal[k] = new Matrix3f(m[k]);
      }
    }
    rig.rotateSubtree(m, ik.arm, arc(new Vector3f(elbow).sub(shoulder).normalize(), new Vector3f(elbowTarget).sub(shoulder).normalize()));
    pos = rig.chainPositions(m);
    final Vector3f wristNow = new Vector3f(pos[ik.hand]).add(root);
    final Vector3f a = new Vector3f(wristNow).sub(elbowTarget), b = new Vector3f(wristTarget).sub(elbowTarget);
    if(a.lengthSquared() > 1e-6f && b.lengthSquared() > 1e-6f) {
      rig.rotateSubtree(m, ik.fore, arc(a.normalize(), b.normalize()));
    }
    for(int k = 0; k < m.length; k++) {
      if(handOriginal[k] != null) {
        m[k].set(handOriginal[k]);   // the fist keeps its native orientation
      }
    }
    return true;
  }

  /** Shortest-arc world rotation turning a into b (unit vectors). */
  private static Matrix3f arc(final Vector3f a, final Vector3f b) {
    return new Matrix3f().set(new Quaternionf().rotationTo(a, b));
  }

  private boolean limitHinge(final FieldPartyRigSkin rig, final Matrix3f[] m, final Hinge h) {
    Vector3f u = m[h.parent].transform(new Vector3f(h.restParent)).normalize();
    final Vector3f w = m[h.joint].transform(new Vector3f(h.restChild)).normalize();
    Vector3f axis = m[h.parent].transform(new Vector3f(h.axisLocal)).normalize();
    boolean retwisted = false;
    {
      // A bend that is hyperextended or leaves the hinge plane is usually the native roll of the upper bone (about its own axis) differing from the HD roll by up to 180 degrees: the same bend,
      // seen about a hinge axis turned round. Turn the upper bone about its axis so the hinge axis meets the bend normal (the forearm/shin keeps its native orientation).
      final Vector3f normal = new Vector3f(u).cross(w);
      final float bend = normal.length();
      final float flexNow = (float)Math.atan2(w.dot(new Vector3f(axis).cross(u).normalize()), w.dot(u));
      final float lateralNow = (float)Math.asin(Math.max(-1f, Math.min(1f, w.dot(axis))));
      if(bend > 0.2f && (flexNow < h.min - 0.05f || Math.abs(lateralNow) > h.lateral)) {
        normal.div(bend);
        final Vector3f hp = new Vector3f(axis).fma(-axis.dot(u), u);
        if(hp.lengthSquared() > 1e-6f) {
          hp.normalize();
          final float wanted = (float)Math.atan2(u.dot(new Vector3f(hp).cross(normal)), hp.dot(normal));
          // The roll is limited to what an arm can do (humerus + forearm roll, about 100 degrees); the hinge clamp below handles the rest.
          final float phi = Math.max(-RETWIST_MAX, Math.min(RETWIST_MAX, wanted));
          RETWIST_HISTOGRAM[Math.min(5, (int)(Math.abs(wanted) / (float)Math.toRadians(30)))]++;
          m[h.parent].set(new Matrix3f().rotation(phi, u.x, u.y, u.z).mul(m[h.parent]));
          axis = m[h.parent].transform(new Vector3f(h.axisLocal)).normalize();
          u = m[h.parent].transform(new Vector3f(h.restParent)).normalize();
          retwisted = true;
          FIRED[5]++;
        }
      }
    }
    // In-plane basis: u, and v = axis x u (the direction the forearm moves to when flexing positively about the axis).
    final Vector3f v = new Vector3f(axis).cross(u).normalize();
    final float lateral = (float)Math.asin(Math.max(-1f, Math.min(1f, w.dot(axis))));
    final float flex = (float)Math.atan2(w.dot(v), w.dot(u));
    final float flexClamped = Math.max(h.min, Math.min(h.max, flex));
    final float lateralClamped = Math.max(-h.lateral, Math.min(h.lateral, lateral));
    if(Math.abs(flexClamped - flex) < 1e-4f && Math.abs(lateralClamped - lateral) < 1e-4f) {
      return retwisted;
    }
    final Vector3f target = new Vector3f(u).mul((float)Math.cos(flexClamped)).fma((float)Math.sin(flexClamped), v).mul((float)Math.cos(lateralClamped)).fma((float)Math.sin(lateralClamped), axis).normalize();
    rig.rotateSubtree(m, h.joint, arc(w, target));
    return true;
  }

  private boolean limitWrist(final FieldPartyRigSkin rig, final Matrix3f[] m, final Wrist wr) {
    final Matrix3f fore = m[wr.forearm];
    final Vector3f dir = new Matrix3f(fore).transpose().transform(m[wr.joint].transform(new Vector3f(wr.rest)).normalize()); // hand direction in the forearm's rest frame
    final float flex = (float)Math.atan2(dir.dot(wr.normal), dir.dot(wr.axial)) - (float)Math.atan2(wr.rest.dot(wr.normal), wr.rest.dot(wr.axial));
    final float dev = (float)Math.atan2(dir.dot(wr.knuckle), dir.dot(wr.axial)) - (float)Math.atan2(wr.rest.dot(wr.knuckle), wr.rest.dot(wr.axial));
    float fc = Math.max(-wr.flexMax, Math.min(wr.flexMax, flex)), dc = Math.max(-wr.devMax, Math.min(wr.devMax, dev));
    final float total = (float)Math.sqrt(fc * fc + dc * dc);   // combined bend of the hand against the neutral
    if(total > wr.cone) {
      fc *= wr.cone / total;
      dc *= wr.cone / total;
    }
    if(Math.abs(fc - flex) < 1e-4f && Math.abs(dc - dev) < 1e-4f) {
      return false;
    }
    final float f0 = (float)Math.atan2(wr.rest.dot(wr.normal), wr.rest.dot(wr.axial)), d0 = (float)Math.atan2(wr.rest.dot(wr.knuckle), wr.rest.dot(wr.axial));
    final Vector3f target = new Vector3f(wr.axial).fma((float)Math.tan(d0 + dc), wr.knuckle).fma((float)Math.tan(f0 + fc), wr.normal).normalize();
    final Vector3f from = new Vector3f(dir).normalize();
    final Matrix3f local = arc(from, target);
    final Matrix3f world = new Matrix3f(fore).mul(local).mul(new Matrix3f(fore).transpose());
    rig.rotateSubtree(m, wr.joint, world);
    return true;
  }

  /** Twist of rotation d about unit axis (radians, signed). */
  private static float twistOf(final Matrix3f d, final Vector3f axis) {
    final Quaternionf q = new Quaternionf().setFromNormalized(d);
    return 2f * (float)Math.atan2(q.x * axis.x + q.y * axis.y + q.z * axis.z, q.w);
  }

  private boolean distributeTwist(final FieldPartyRigSkin rig, final Matrix3f[] m, final Twist t) {
    // Roll about the mid bone axis: upper->mid and mid->lower. Share the total so the skin of neither region takes all of it.
    final Matrix3f up = new Matrix3f(m[t.upper]).transpose().mul(m[t.mid]);   // mid relative to upper
    final Matrix3f lo = new Matrix3f(m[t.mid]).transpose().mul(m[t.lower]);   // lower relative to mid
    final float a = norm(twistOf(up, t.axisMid)), b = norm(twistOf(lo, t.axisMid));
    final float total = a + b;
    final float delta = (total * 0.5f - a) * t.share;   // rotating the mid joint by delta about its axis turns a into a + delta and b into b - delta
    if(Math.abs(delta) < 1e-3f) {
      return false;
    }
    // Rotate the mid joint alone about its own bone axis (the lower pivot sits on that axis, so no position changes).
    final Vector3f world = m[t.mid].transform(new Vector3f(t.axisMid)).normalize();
    final Matrix3f r = new Matrix3f().rotation(delta, world.x, world.y, world.z);
    m[t.mid].set(new Matrix3f(r).mul(m[t.mid]));
    return true;
  }

  private static float norm(float a) {
    while(a > Math.PI) {
      a -= 2 * Math.PI;
    }
    while(a < -Math.PI) {
      a += 2 * Math.PI;
    }
    return a;
  }

  /** Limb capsules (joint to joint, radius) are kept outside the torso ellipsoids; a violating limb root is turned away about its parent joint. */
  private boolean pushOut(final FieldPartyRigSkin rig, final Matrix3f[] m) {
    if(this.armChainPush) return this.pushArmChains(rig, m);
    boolean fired = false;
    for(int iteration = 0; iteration < this.pushIterations; iteration++) {
      final Vector3f[] pos = rig.chainPositions(m);
      boolean any = false;
      for(final Capsule k : this.limbs) {
        final Vector3f a = pos[k.from], b = pos[k.to];
        for(final Blob blob : this.torso) {
          // Ellipsoid in the blob joint's frame (the rest-space centre is turned by the joint mapping about the joint's pivot).
          final Vector3f c = m[blob.joint].transform(new Vector3f(blob.centre).mul(rig.scale())).add(pos[blob.joint]);
          final Matrix3f inv = new Matrix3f(m[blob.joint]).transpose();
          float best = Float.MAX_VALUE;
          final Vector3f bestPoint = new Vector3f();
          for(int s = 0; s <= 4; s++) {
            final Vector3f p = new Vector3f(a).lerp(b, s / 4f);
            final Vector3f local = inv.transform(new Vector3f(p).sub(c));
            // Both payload radii are in source units; positions are in native model units.
            final float radius = k.radius * rig.scale();
            final float q = (float)Math.sqrt(sq(local.x / (blob.radii.x * rig.scale() + radius)) + sq(local.y / (blob.radii.y * rig.scale() + radius)) + sq(local.z / (blob.radii.z * rig.scale() + radius)));
            if(q < best) {
              best = q;
              bestPoint.set(p);
            }
          }
          if(best < 1f - this.pushTolerance) {
            // Turn the limb's root joint (parent of k.from? the joint at k.from is the pivot of the upper arm/thigh) away from the blob centre.
            final Vector3f away = new Vector3f(bestPoint).sub(c).normalize();
            final Vector3f limb = new Vector3f(b).sub(a).normalize();
            final Vector3f desired = new Vector3f(limb).fma(0.18f, away).normalize();
            rig.rotateSubtree(m, k.from, arc(limb, desired));
            any = true;
            fired = true;
          }
        }
      }
      if(!any) {
        break;
      }
    }
    return fired;
  }

  private static float sq(final float v) {
    return v * v;
  }

  /** Let the shoulder girdle follow an extended punch instead of punching behind the chest.
   * Rotate above the hips; preserve head orientation and solve each arm back toward its old wrist.
   * The last 12% of extension blends the correction in; no frame-number special cases.
   */
  private void alignPunchTorso(final FieldPartyRigSkin rig, final Matrix3f[] m) {
    final Vector3f[] original=rig.chainPositions(m);
    final Vector3f up=m[rig.jointIndex("Hips")].transform(new Vector3f(0,1,0)).normalize();
    final Vector3f forward=m[rig.jointIndex("Spine2")].transform(new Vector3f(0,0,1));
    forward.fma(-forward.dot(up),up);
    if(forward.lengthSquared()<1e-6f) return;
    forward.normalize();
    float bestWeight=0, turn=0;
    for(final String side:new String[]{"Left","Right"}) {
      final int arm=rig.jointIndex(side+"Arm"), fore=rig.jointIndex(side+"ForeArm"), hand=rig.jointIndex(side+"Hand");
      final Vector3f direction=new Vector3f(original[hand]).sub(original[arm]);
      final float total=original[fore].distance(original[arm])+original[hand].distance(original[fore]);
      float weight=Math.max(0,Math.min(1,(direction.length()/total-0.88f)/0.12f));
      weight=weight*weight*(3-2*weight);
      direction.fma(-direction.dot(up),up);
      if(weight<=bestWeight || direction.lengthSquared()<total*total*.25f) continue;
      direction.normalize();
      final float angle=(float)Math.atan2(up.dot(new Vector3f(forward).cross(direction)),forward.dot(direction));
      final float excess=Math.max(0,Math.abs(angle)-(float)Math.toRadians(60));
      if(excess>0) {turn=Math.copySign(Math.min(excess,(float)Math.toRadians(90)),angle)*weight; bestWeight=weight;}
    }
    if(Math.abs(turn)<1e-5f) return;
    final Matrix3f[] saved=new Matrix3f[m.length];
    final int head=rig.jointIndex("Head"), left=rig.jointIndex("LeftHand"), right=rig.jointIndex("RightHand");
    for(int j=0;j<m.length;j++) if(rig.isInSubtree(j,head)||rig.isInSubtree(j,left)||rig.isInSubtree(j,right)) saved[j]=new Matrix3f(m[j]);
    rig.rotateSubtree(m,rig.jointIndex("Spine"),new Matrix3f().rotation(turn,up.x,up.y,up.z));
    for(final String side:new String[]{"Left","Right"}) {
      final int arm=rig.jointIndex(side+"Arm"), fore=rig.jointIndex(side+"ForeArm"), hand=rig.jointIndex(side+"Hand");
      Vector3f[] p=rig.chainPositions(m);
      final Vector3f s=p[arm], e=p[fore], wrist=p[hand];
      final float l1=s.distance(e), l2=e.distance(wrist);
      final Vector3f direction=new Vector3f(original[hand]).sub(s);
      if(direction.lengthSquared()<1e-6f) continue;
      final float distance=Math.max(Math.abs(l1-l2)+.001f,Math.min(l1+l2-.001f,direction.length()));
      direction.normalize();
      final Vector3f pole=new Vector3f(e).sub(s); pole.fma(-pole.dot(direction),direction);
      if(pole.lengthSquared()<1e-6f) continue;
      pole.normalize();
      final float along=(l1*l1+distance*distance-l2*l2)/(2*distance);
      final float height=(float)Math.sqrt(Math.max(0,l1*l1-along*along));
      final Vector3f elbow=new Vector3f(s).fma(along,direction).fma(height,pole);
      final Vector3f target=new Vector3f(s).fma(distance,direction);
      rig.rotateSubtree(m,arm,arc(new Vector3f(e).sub(s).normalize(),new Vector3f(elbow).sub(s).normalize()));
      p=rig.chainPositions(m);
      rig.rotateSubtree(m,fore,arc(new Vector3f(p[hand]).sub(p[fore]).normalize(),new Vector3f(target).sub(p[fore]).normalize()));
    }
    for(int j=0;j<m.length;j++) if(saved[j]!=null) m[j].set(saved[j]);
  }

  private boolean legExcluded(final Model124 model) {
    if(this.legExcludedClips.isEmpty() && this.legExcludedKeys.isEmpty()) return false;
    final Integer clip = this.clipHash(model);
    if(clip == null) return false;
    if(this.legExcludedClips.contains(clip)) return true;
    final int[] range = this.legExcludedKeys.get(clip);
    if(range == null) return false;
    final int key = keyOverride != null ? keyOverride : model != null ? model.currentKeyframe_94 : 0;
    return key >= range[0] && key <= range[1];
  }

  /** Point each knee the way its own foot points (user review of anim 16 key 1, 2026-11-24): the thigh/shin are swivelled about the hip-to-ankle line, so hip and ankle (the planted foot) stay put,
   * the bone lengths and the knee flexion are unchanged, and the foot keeps its orientation. Strength and angle are capped; the hinge limits run afterwards. */
  private void aimKnees(final FieldPartyRigSkin rig, final Matrix3f[] m) {
    for(final String side : new String[] {"Left", "Right"}) {
      final int up = rig.jointIndex(side + "UpLeg"), knee = rig.jointIndex(side + "Leg"), foot = rig.jointIndex(side + "Foot"), toe = rig.jointIndex(side + "ToeBase");
      final Vector3f[] p = rig.chainPositions(m);
      final Vector3f axis = new Vector3f(p[foot]).sub(p[up]);
      if(axis.lengthSquared() < 1e-6f) continue;
      axis.normalize();
      final Vector3f pole = new Vector3f(p[knee]).sub(p[up]);
      pole.fma(-pole.dot(axis), axis);
      final Vector3f toes = new Vector3f(p[toe]).sub(p[foot]);
      toes.fma(-toes.dot(axis), axis);
      if(pole.lengthSquared() < 1e-6f || toes.lengthSquared() < 1e-6f) continue;
      pole.normalize();
      toes.normalize();
      float angle = (float)Math.atan2(axis.dot(new Vector3f(pole).cross(toes)), pole.dot(toes)) * this.legStrength;
      angle = Math.max(-this.legMax, Math.min(this.legMax, angle));
      if(Math.abs(angle) < 1e-4f) continue;
      final Matrix3f[] saved = new Matrix3f[m.length];
      for(int j = 0; j < m.length; j++) if(rig.isInSubtree(j, foot)) saved[j] = new Matrix3f(m[j]);
      rig.rotateSubtree(m, up, new Matrix3f().rotation(angle, axis.x, axis.y, axis.z));
      if(this.legAbduction > 0 && this.legExtra > 0) {
        // The thigh may still be swung out too far (a lunge): keep swivelling, in whichever direction brings it nearer the sagittal plane, until it is inside the limit or the extra budget is spent.
        final Matrix3f hips = m[rig.jointIndex("Hips")];
        final Vector3f outward = hips.transform(new Vector3f(side.equals("Left") ? 1f : -1f, 0, 0)).normalize();
        float spent = 0f;
        final float step = (float)Math.toRadians(3);
        while(spent < this.legExtra) {
          final Vector3f[] q = rig.chainPositions(m);
          final Vector3f thigh = new Vector3f(q[knee]).sub(q[up]).normalize();
          if((float)Math.asin(Math.max(-1f, Math.min(1f, thigh.dot(outward)))) <= this.legAbduction) break;
          final Matrix3f plus = new Matrix3f().rotation(step, axis.x, axis.y, axis.z);
          final Vector3f t1 = plus.transform(new Vector3f(thigh).fma(-thigh.dot(axis), axis)).add(new Vector3f(axis).mul(thigh.dot(axis)));
          final float sign = t1.dot(outward) < thigh.dot(outward) ? 1f : -1f;
          rig.rotateSubtree(m, up, new Matrix3f().rotation(sign * step, axis.x, axis.y, axis.z));
          spent += step;
        }
      }
      for(int j = 0; j < m.length; j++) if(saved[j] != null) m[j].set(saved[j]);
    }
  }

  /** Re-solve one arm so the wrist sits at {@code target} (clamped to reach) with the elbow bending toward {@code poleDir}; the hand keeps its orientation. */
  private void placeWrist(final FieldPartyRigSkin rig, final Matrix3f[] m, final String side, final Vector3f target, final Vector3f poleDir) {
    final int arm = rig.jointIndex(side + "Arm"), fore = rig.jointIndex(side + "ForeArm"), hand = rig.jointIndex(side + "Hand");
    Vector3f[] p = rig.chainPositions(m);
    final Vector3f s = new Vector3f(p[arm]), e = new Vector3f(p[fore]), wrist = new Vector3f(p[hand]);
    final float l1 = s.distance(e), l2 = e.distance(wrist);
    final Vector3f direction = new Vector3f(target).sub(s);
    if(direction.lengthSquared() < 1e-6f) return;
    final float distance = Math.max(Math.abs(l1 - l2) + .001f, Math.min(l1 + l2 - .001f, direction.length()));
    direction.normalize();
    final Vector3f pole = new Vector3f(poleDir);
    pole.fma(-pole.dot(direction), direction);
    if(pole.lengthSquared() < 1e-6f) return;
    pole.normalize();
    final float along = (l1 * l1 + distance * distance - l2 * l2) / (2 * distance);
    final float height = (float)Math.sqrt(Math.max(0, l1 * l1 - along * along));
    final Vector3f elbow = new Vector3f(s).fma(along, direction).fma(height, pole);
    final Vector3f aim = new Vector3f(s).fma(distance, direction);
    final Matrix3f[] saved = new Matrix3f[m.length];
    for(int j = 0; j < m.length; j++) if(rig.isInSubtree(j, hand)) saved[j] = new Matrix3f(m[j]);
    rig.rotateSubtree(m, arm, arc(new Vector3f(e).sub(s).normalize(), new Vector3f(elbow).sub(s).normalize()));
    p = rig.chainPositions(m);
    rig.rotateSubtree(m, fore, arc(new Vector3f(p[hand]).sub(p[fore]).normalize(), new Vector3f(aim).sub(p[fore]).normalize()));
    for(int j = 0; j < m.length; j++) if(saved[j] != null) m[j].set(saved[j]);
  }

  /** Limit the sideways lean of the whole spine against the hips (the native clip tilts the one torso part, so all three spine joints share the bend): the excess is undone in thirds across Spine, Spine1 and
   * Spine2 about the hips' forward axis; the punching turn (yaw) and forward lean are untouched, the head keeps its orientation and each wrist is brought back to where it was. */
  private void limitTorsoLean(final FieldPartyRigSkin rig, final Matrix3f[] m) {
    final Matrix3f hips = m[rig.jointIndex("Hips")];
    final Vector3f chestUp = new Matrix3f(hips).transpose().transform(m[rig.jointIndex("Spine2")].transform(new Vector3f(0, 1, 0)));
    final float lean = (float)Math.atan2(chestUp.x, chestUp.y);
    final float excess = lean - Math.max(-this.leanMax, Math.min(this.leanMax, lean));
    if(Math.abs(excess) < 1e-4f) return;
    final Vector3f fwd = hips.transform(new Vector3f(0, 0, 1)).normalize();
    final float delta = excess * this.leanStrength;   // rotation about +z by theta tilts the up axis toward -x, so a tilt of `lean` is undone by rotating by `lean`
    final Vector3f[] before = rig.chainPositions(m);
    final Matrix3f[] saved = new Matrix3f[m.length];
    final int head = rig.jointIndex("Head");
    for(int j = 0; j < m.length; j++) if(rig.isInSubtree(j, head)) saved[j] = new Matrix3f(m[j]);
    for(final String joint : new String[] {"Spine", "Spine1", "Spine2"}) {
      rig.rotateSubtree(m, rig.jointIndex(joint), new Matrix3f().rotation(delta / 3f, fwd.x, fwd.y, fwd.z));
    }
    for(int j = 0; j < m.length; j++) if(saved[j] != null) m[j].set(saved[j]);
    for(final String side : new String[] {"Left", "Right"}) {
      final Vector3f[] now = rig.chainPositions(m);
      final int arm = rig.jointIndex(side + "Arm"), fore = rig.jointIndex(side + "ForeArm");
      final Vector3f pole = new Vector3f(now[fore]).sub(now[arm]);
      this.placeWrist(rig, m, side, before[rig.jointIndex(side + "Hand")], pole);
    }
  }

  /** A fist hidden behind the torso (wrist behind the shoulder, arm bent) is brought round to a chambered position in front of the lower ribs, elbow back and out. The strength grows with how far behind the
   * wrist is; the fist keeps its orientation and bone lengths are kept. */
  private void chamberArms(final FieldPartyRigSkin rig, final Matrix3f[] m) {
    final Matrix3f chest = m[rig.jointIndex("Hips")];   // hips frame: the chest may be turned well away from where the fist is in front of the body
    for(final String side : new String[] {"Left", "Right"}) {
      final int arm = rig.jointIndex(side + "Arm"), fore = rig.jointIndex(side + "ForeArm"), hand = rig.jointIndex(side + "Hand");
      final float sign = side.equals("Left") ? 1f : -1f;
      final Vector3f[] p = rig.chainPositions(m);
      final float total = p[arm].distance(p[fore]) + p[fore].distance(p[hand]);
      final Vector3f out = chest.transform(new Vector3f(sign, 0, 0)).normalize(), down = chest.transform(new Vector3f(0, -1, 0)).normalize(), fwd = chest.transform(new Vector3f(0, 0, 1)).normalize();
      final Vector3f rel = new Vector3f(p[hand]).sub(p[arm]);
      final float behind = -rel.dot(fwd) / total;
      final float reach = rel.length() / total;
      final float w = smooth((behind + 0.02f) / 0.12f) * (1f - smooth((reach - 0.7f) / 0.15f)) * this.chamberStrength;
      if(w <= 0) continue;
      final Vector3f chambered = new Vector3f(p[arm]).fma(this.chamberTarget.x * total, out).fma(this.chamberTarget.y * total, down).fma(this.chamberTarget.z * total, fwd);
      final Vector3f target = new Vector3f(p[hand]).lerp(chambered, w);
      final Vector3f aim = new Vector3f(target).sub(p[arm]).normalize();
      final Vector3f current = new Vector3f(p[fore]).sub(p[arm]);
      current.fma(-current.dot(aim), aim).normalize();
      final Vector3f wanted = new Vector3f(out).mul(0.7f).fma(-0.7f, fwd);
      wanted.fma(-wanted.dot(aim), aim).normalize();
      final Vector3f pole = new Vector3f(current).lerp(wanted, w);   // the elbow keeps its own direction until the correction is strong
      this.placeWrist(rig, m, side, target, pole);
    }
  }

  private static float smooth(final float x) {
    final float t = Math.max(0, Math.min(1, x));
    return t * t * (3 - 2 * t);
  }

  /** Keep a reaching arm's wrist in line with its own shoulder (no arc across the midline or out to the side) and roll the fist (user review of final-f0026/f0031, 2026-11-24).
   * Stateless: the wrist is moved sideways in the chest frame only, bone lengths, the elbow pole and the hand orientation are kept (the roll is applied last).
   */
  private void straightenPunches(final FieldPartyRigSkin rig, final Matrix3f[] m) {
    final Matrix3f chest = m[rig.jointIndex("Hips")];   // the stance (hips) gives "forward"; the chest is deliberately turned toward the punch
    for(final String side : new String[] {"Left", "Right"}) {
      final int arm = rig.jointIndex(side + "Arm"), fore = rig.jointIndex(side + "ForeArm"), hand = rig.jointIndex(side + "Hand");
      final float sign = side.equals("Left") ? 1f : -1f;
      Vector3f[] p = rig.chainPositions(m);
      final Vector3f s = p[arm], e = p[fore], wrist = p[hand];
      final float l1 = s.distance(e), l2 = e.distance(wrist), total = l1 + l2;
      final Vector3f d = new Vector3f(wrist).sub(s);
      final float reach = d.length() / total;
      final Vector3f out = chest.transform(new Vector3f(sign, 0, 0)).normalize(), fwd = chest.transform(new Vector3f(0, 0, 1)).normalize();
      final float forwardness = d.dot(fwd) / Math.max(1e-6f, d.length());
      final float w = smooth((reach - 0.62f) / 0.2f) * smooth((forwardness - 0.2f) / 0.3f);
      if(w <= 0) continue;
      final float lateral = d.dot(out);
      final Vector3f wanted = new Vector3f(d).fma(-lateral * this.lineStrength * w, out);
      final float distance = Math.max(Math.abs(l1 - l2) + .001f, Math.min(l1 + l2 - .001f, d.length()));
      wanted.normalize();
      final Vector3f pole = new Vector3f(e).sub(s);
      pole.fma(-pole.dot(wanted), wanted);
      if(pole.lengthSquared() < 1e-6f) continue;
      pole.normalize();
      final float along = (l1 * l1 + distance * distance - l2 * l2) / (2 * distance);
      final float height = (float)Math.sqrt(Math.max(0, l1 * l1 - along * along));
      final Vector3f elbow = new Vector3f(s).fma(along, wanted).fma(height, pole);
      final Vector3f target = new Vector3f(s).fma(distance, wanted);
      final Matrix3f[] saved = new Matrix3f[m.length];
      for(int j = 0; j < m.length; j++) if(rig.isInSubtree(j, hand)) saved[j] = new Matrix3f(m[j]);
      rig.rotateSubtree(m, arm, arc(new Vector3f(e).sub(s).normalize(), new Vector3f(elbow).sub(s).normalize()));
      p = rig.chainPositions(m);
      rig.rotateSubtree(m, fore, arc(new Vector3f(p[hand]).sub(p[fore]).normalize(), new Vector3f(target).sub(p[fore]).normalize()));
      for(int j = 0; j < m.length; j++) if(saved[j] != null) m[j].set(saved[j]);
      final float roll = (side.equals("Right") ? this.rollRight : this.rollLeft) * smooth((reach - 0.8f) / 0.12f) * w;
      if(Math.abs(roll) > 1e-5f) {
        p = rig.chainPositions(m);
        final Vector3f axis = new Vector3f(p[hand]).sub(p[fore]).normalize();
        rig.rotateSubtree(m, hand, new Matrix3f().rotation(roll, axis.x, axis.y, axis.z));
      }
    }
  }

  /** A raised guard arm whose elbow sits inside the torso is swung out about the shoulder until the elbow is clear of the chest sagittal plane (capped). */
  private void liftGuardElbows(final FieldPartyRigSkin rig, final Matrix3f[] m) {
    final Matrix3f chest = m[rig.jointIndex("Spine2")];
    for(final String side : new String[] {"Left", "Right"}) {
      final int arm = rig.jointIndex(side + "Arm"), fore = rig.jointIndex(side + "ForeArm"), hand = rig.jointIndex(side + "Hand");
      final float sign = side.equals("Left") ? 1f : -1f;
      final Vector3f[] p = rig.chainPositions(m);
      final Vector3f upper = new Vector3f(p[fore]).sub(p[arm]);
      final float length = upper.length(), reach = p[hand].distance(p[arm]) / (length + p[hand].distance(p[fore]));
      final Vector3f up = chest.transform(new Vector3f(0, 1, 0)).normalize();
      final Vector3f fore2 = new Vector3f(p[hand]).sub(p[fore]);
      final float raised = smooth((fore2.dot(up) / Math.max(1e-6f, fore2.length()) - 0.1f) / 0.4f);   // guard = forearm raised above the elbow; a hanging arm is left alone
      final float guard = (1f - smooth((reach - 0.7f) / 0.15f)) * raised;
      final Vector3f out = chest.transform(new Vector3f(sign, 0, 0)).normalize();
      final float have = upper.dot(out) / length;
      final float lack = this.elbowOut - have;
      if(guard <= 0 || lack <= 0) continue;
      final Vector3f u = new Vector3f(upper).normalize();
      final Vector3f desired = new Vector3f(u).fma(lack * guard, out).normalize();
      final float angle = u.angle(desired);
      final Vector3f axis = new Vector3f(u).cross(desired);
      if(angle < 1e-5f || axis.lengthSquared() < 1e-10f) continue;
      axis.normalize();
      final Vector3f wristBefore = new Vector3f(p[hand]);
      final Matrix3f[] saved = new Matrix3f[m.length];
      for(int j = 0; j < m.length; j++) if(rig.isInSubtree(j, hand)) saved[j] = new Matrix3f(m[j]);
      rig.rotateSubtree(m, arm, new Matrix3f().rotation(Math.min(angle, this.elbowMax), axis.x, axis.y, axis.z));
      // The forearm turns back toward where the hand was (the elbow moves out, the guard stays up); the hand keeps its orientation.
      final Vector3f[] q = rig.chainPositions(m);
      final Vector3f now = new Vector3f(q[hand]).sub(q[fore]), want = new Vector3f(q[hand]).lerp(wristBefore, 0.5f).sub(q[fore]);
      if(now.lengthSquared() > 1e-6f && want.lengthSquared() > 1e-6f) rig.rotateSubtree(m, fore, arc(now.normalize(), want.normalize()));
      for(int j = 0; j < m.length; j++) if(saved[j] != null) m[j].set(saved[j]);
    }
  }

  Vector3f chestLeftAxis() {
    return new Vector3f(this.chestLeft);
  }

  /** Swivel a cross-body elbow around shoulder-to-wrist, keeping the wrist and both lengths fixed.
   * The guide is outward/down in the source chest frame. Activation is smooth and stateless.
   */
  private void clearElbows(final FieldPartyRigSkin rig, final Matrix3f[] m) {
    final Matrix3f chest = m[rig.jointIndex("Spine2")];
    for(final String side : new String[] {"Left", "Right"}) {
      final int arm=rig.jointIndex(side+"Arm"), fore=rig.jointIndex(side+"ForeArm"), hand=rig.jointIndex(side+"Hand");
      final Vector3f[] p=rig.chainPositions(m);
      final Vector3f upper=new Vector3f(p[fore]).sub(p[arm]);
      final float length=upper.length(), sign=side.equals("Left")?1f:-1f;
      final Vector3f local=new Matrix3f(chest).transpose().transform(new Vector3f(upper));
      float weight=Math.max(0,Math.min(1,(-sign*local.dot(this.chestLeft)/length-0.08f)/0.35f));
      weight=weight*weight*(3-2*weight);
      if(weight<=0) continue;
      final Vector3f axis=new Vector3f(p[hand]).sub(p[arm]);
      if(axis.lengthSquared()<1e-6f) continue;
      axis.normalize();
      final Vector3f pole=new Vector3f(upper).fma(-upper.dot(axis),axis);
      final Vector3f desired=chest.transform(new Vector3f(this.chestLeft).mul(sign*0.8f).fma(-0.6f,this.chestUp));
      desired.fma(-desired.dot(axis),axis);
      if(pole.lengthSquared()<1e-6f || desired.lengthSquared()<1e-6f) continue;
      pole.normalize(); desired.normalize();
      final float angle=(float)Math.atan2(axis.dot(new Vector3f(pole).cross(desired)),pole.dot(desired))*weight;
      final Matrix3f[] saved=new Matrix3f[m.length];
      for(int j=0;j<m.length;j++) if(rig.isInSubtree(j,hand)) saved[j]=new Matrix3f(m[j]);
      rig.rotateSubtree(m,arm,new Matrix3f().rotation(angle,axis.x,axis.y,axis.z));
      for(int j=0;j<m.length;j++) if(saved[j]!=null) m[j].set(saved[j]);
    }
  }

  /** Move the whole arm around its shoulder, preserving the solved elbow and wrist angles.
   * Root-adjacent overlap is expected at the shoulder; sample the distal 70% of each segment.
   * The gradient supplies a torque around the shoulder, never a joint translation or bone stretch.
   */
  private boolean pushArmChains(final FieldPartyRigSkin rig, final Matrix3f[] m) {
    boolean fired = false;
    for(int iteration = 0; iteration < this.pushIterations; iteration++) {
      boolean changed = false;
      for(final String side : new String[] {"Left", "Right"}) {
        final int shoulder = rig.jointIndex(side + "Arm");
        final Vector3f[] pos = rig.chainPositions(m);
        float worst = 0f;
        final Vector3f contact = new Vector3f(), normal = new Vector3f();
        for(final Capsule limb : this.limbs) {
          if(!rig.isInSubtree(limb.from, shoulder)) continue;
          for(final Blob blob : this.torso) {
            final Vector3f centre = m[blob.joint].transform(new Vector3f(blob.centre).mul(rig.scale())).add(pos[blob.joint]);
            final Matrix3f inverse = new Matrix3f(m[blob.joint]).transpose();
            final Vector3f radii = new Vector3f(blob.radii).mul(rig.scale());
            for(int sample = 0; sample <= 6; sample++) {
              final Vector3f point = new Vector3f(pos[limb.from]).lerp(pos[limb.to], 0.3f + 0.7f*sample/6f);
              final Vector3f local = inverse.transform(new Vector3f(point).sub(centre));
              // Signed distance to a box, expanded by the capsule radius. Unlike an
              // ellipsoid it does not taper to zero clearance at shoulder height.
              final Vector3f delta = new Vector3f(Math.abs(local.x)-radii.x,Math.abs(local.y)-radii.y,Math.abs(local.z)-radii.z);
              final Vector3f outside = new Vector3f(Math.max(0,delta.x),Math.max(0,delta.y),Math.max(0,delta.z));
              final float distance = outside.length()+Math.min(0,Math.max(delta.x,Math.max(delta.y,delta.z)))-limb.radius*rig.scale();
              final float depth = -distance / (limb.radius*rig.scale()) - this.pushTolerance;
              if(depth > worst) {
                worst = depth;
                contact.set(point);
                if(outside.lengthSquared()>1e-8f) normal.set(Math.copySign(outside.x,local.x),Math.copySign(outside.y,local.y),Math.copySign(outside.z,local.z));
                else if(delta.x>=delta.y && delta.x>=delta.z) normal.set(Math.signum(local.x),0,0);
                else if(delta.y>=delta.z) normal.set(0,Math.signum(local.y),0);
                else normal.set(0,0,Math.signum(local.z));
                m[blob.joint].transform(normal);
              }
            }
          }
        }
        if(worst <= 0 || normal.lengthSquared() < 1e-12f) continue;
        normal.normalize();
        final Vector3f torque = new Vector3f(contact).sub(pos[shoulder]).cross(normal);
        if(torque.lengthSquared() < 1e-8f) continue;
        torque.normalize();
        final float angle = Math.min(0.06f, worst * 0.3f);
        rig.rotateSubtree(m, shoulder, new Matrix3f().rotation(angle, torque.x, torque.y, torque.z));
        changed = fired = true;
      }
      if(!changed) break;
    }
    return fired;
  }

  private void updateEffectOffset(final FieldPartyRigSkin rig, final Matrix3f[] raw, final Matrix3f[] corrected, final Model124 model, final int clip, final int key) {
    final EffectOffset eo = this.effectOffset.get(clip);
    if(eo == null || model == null || key < eo.from || key > eo.to) {
      if(!this.effectOffset.isEmpty()) activeEffectTarget = null;
      return;
    }
    final int lh = rig.jointIndex("LeftHand"), rh = rig.jointIndex("RightHand");
    if(lh < 0 || rh < 0) return;
    final Vector3f[] pRaw = rig.chainPositions(raw);
    final Vector3f[] pHd = rig.chainPositions(corrected);
    final Vector3f deltaModel = new Vector3f(pHd[lh]).add(pHd[rh]).mul(0.5f).sub(new Vector3f(pRaw[lh]).add(pRaw[rh]).mul(0.5f));
    final MV root = new MV();
    Graphics.GsGetLw(model.coord2_14, root);
    final Vector3f deltaWorld = root.transform(deltaModel, new Vector3f());
    activeEffectTarget = new EffectTarget(new Vector3f(root.transfer), deltaWorld, eo.radius);
  }

  /** Opt-in HD hand-midpoint origin offset for native battle effects; latches per EffectManagerData6c so the offset holds for the effect's full lifetime without snapping. */
  public static Vector3f effectOriginOffset(final EffectManagerData6c<?> manager, final Vector3f worldPos) {
    final EffectTarget target = activeEffectTarget;
    if(target == null && LATCHED_EFFECT_OFFSETS.isEmpty()) return null;
    if(manager == null || !(manager.effect_44 instanceof ElectricityEffect38 || manager.effect_44 instanceof AdditionSparksEffect08 || manager.effect_44 instanceof GradientRaysEffect24)) {
      return null;
    }
    synchronized(LATCHED_EFFECT_OFFSETS) {
      Vector3f latched = LATCHED_EFFECT_OFFSETS.get(manager);
      if(latched != null) {
        if(target != null && worldPos.distance(target.actorPos) <= target.radius) {
          latched.set(target.deltaWorld);
        }
        return latched;
      }
      if(target != null && worldPos.distance(target.actorPos) <= target.radius) {
        latched = new Vector3f(target.deltaWorld);
        LATCHED_EFFECT_OFFSETS.put(manager, latched);
        return latched;
      }
      return null;
    }
  }
}
