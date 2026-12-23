package legend.game.posestudio;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Phase 12B.2: deterministic quality diagnostics of an animation on a calibrated character. Pure computation, no external service, no randomness, no clock inside the result: the same rig, clip and
 * {@link Config} always give the same findings and the same {@link Result#fingerprint}.
 *
 * <p>It reuses the Studio's own forward kinematics ({@link StudioRig#rotations}, {@link StudioRig#positions}), its linear blend skinning ({@link StudioRig#skin}), the grounding rule of
 * {@link StudioCorrectionLayer} and the torn-edge criterion of {@link StudioTearMeter} (an edge tears when it is longer than twice its rest length and longer than a minimum). It never changes a pose,
 * a keyframe or a weight: it only measures and reports.
 *
 * <p>Findings are of two kinds. {@link Kind#DEFINITE} are technical defects that are wrong in any animation (invalid numbers, bones changing length, invalid skin weights). {@link Kind#HEURISTIC}
 * are warnings: a measurement crossed a threshold that often, but not always, means a visual problem. A deliberate jump, a rapid strike, a weapon release or an exaggerated pose can cross them and
 * be correct; only a person looking at the frame can tell. No finding or absence of findings says that an animation looks right, and no confidence value is given.
 */
public final class StudioAnimDiagnostics {
  public static final String VERSION = "13.3F-1";
  public static final String FORMAT = "hd-pose-studio-animation-diagnostics";
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

  private StudioAnimDiagnostics() { }

  public enum Kind {
    DEFINITE("Technical defect"),
    HEURISTIC("Warning (heuristic)");

    public final String label;

    Kind(final String label) {
      this.label = label;
    }
  }

  /** What is measured. The order is the order of {@link Finding} sorting and of the report. */
  public enum Code {
    NONFINITE_POSE(Kind.DEFINITE, "Invalid pose value"),
    NONFINITE_VERTEX(Kind.DEFINITE, "Invalid skin points"),
    BONE_LENGTH(Kind.DEFINITE, "Bone length changes"),
    WEIGHT_INVALID(Kind.DEFINITE, "Invalid skin weights"),
    UNMAPPED_WEIGHTED_JOINT(Kind.HEURISTIC, "Skinned joint without an original part"),
    PERSISTENT_MESH_STRETCH(Kind.HEURISTIC, "Persistent skin stretch"),
    ROTATION_STEP(Kind.HEURISTIC, "Very fast joint turn"),
    ROTATION_SPIKE(Kind.HEURISTIC, "Joint flips and returns"),
    ROOT_STEP(Kind.HEURISTIC, "Body jumps between frames"),
    ROOT_SPIKE(Kind.HEURISTIC, "Body jumps away and back"),
    MESH_STRETCH(Kind.HEURISTIC, "Skin stretching or tearing"),
    FOOT_SLIDE(Kind.HEURISTIC, "Foot slides while planted"),
    GROUND_PENETRATION(Kind.HEURISTIC, "Body below the floor"),
    GRIP_SEPARATION(Kind.HEURISTIC, "Weapon leaves the grip");

    public final Kind kind;
    public final String label;

    Code(final Kind kind, final String label) {
      this.kind = kind;
      this.label = label;
    }
  }

  /** Thresholds and options. Distances are fractions of the character's rest height so the same values suit any model size. */
  public static final class Config {
    /** Poses between consecutive keys that are checked (1 = only the keys, 2 = also the middle). */
    public int samplesPerKey = 2;
    /** Relative bone length change that counts as a change. */
    public double boneLengthTolerance = 1e-3;
    /** One joint turning more than this between two consecutive keys (degrees). */
    public double rotationStepDeg = 170;
    /** A flip-and-return needs both turns at least this large (degrees) ... */
    public double spikeMinDeg = 120;
    /** ... while the net turn from the key before to the key after is less than this fraction of the smaller one. */
    public double spikeNetRatio = 0.35;
    /** The body moving more than this fraction of its height between two keys. */
    public double rootStepHeights = 1.0;
    /** Both legs of a root flip-and-return at least this fraction of the height. */
    public double rootSpikeMinHeights = 0.4;
    /** Torn-edge criterion of the accepted preparation: edge longer than this multiple of its rest length ... */
    public double stretchRatio = 2.0;
    /** ... and longer than this fraction of the rest height (1.2 percent, as in {@link StudioTearMeter}). */
    public double stretchMinHeights = 0.012;
    /** A pose is reported when at least this many edges are torn. */
    public int stretchWarnEdges = 20;
    /** Ankle within this fraction of the height above its rest height counts as touching the floor. */
    public double contactBandHeights = 0.03;
    /** Planted for at least this many consecutive keys. */
    public int contactMinKeys = 3;
    /** Horizontal travel of a planted ankle that counts as sliding. */
    public double slideHeights = 0.06;
    /** Travel beyond this is a dash or a deliberate step, not a drift. */
    public double slideMaxHeights = 0.25;
    /** Body below the floor (only when the pose is not grounded). */
    public double penetrationHeights = 0.05;
    /** Distance between the grip point on the weapon and the hand may move this far from its usual value in the clip. */
    public double gripToleranceHeights = 0.05;
    /** Most findings kept per code; the rest are counted. */
    public int maxFindingsPerCode = 200;
    public boolean deepCollision;

    public Config copy() {
      final Config c = new Config();
      c.samplesPerKey = this.samplesPerKey;
      c.boneLengthTolerance = this.boneLengthTolerance;
      c.rotationStepDeg = this.rotationStepDeg;
      c.spikeMinDeg = this.spikeMinDeg;
      c.spikeNetRatio = this.spikeNetRatio;
      c.rootStepHeights = this.rootStepHeights;
      c.rootSpikeMinHeights = this.rootSpikeMinHeights;
      c.stretchRatio = this.stretchRatio;
      c.stretchMinHeights = this.stretchMinHeights;
      c.stretchWarnEdges = this.stretchWarnEdges;
      c.contactBandHeights = this.contactBandHeights;
      c.contactMinKeys = this.contactMinKeys;
      c.slideHeights = this.slideHeights;
      c.slideMaxHeights = this.slideMaxHeights;
      c.penetrationHeights = this.penetrationHeights;
      c.gripToleranceHeights = this.gripToleranceHeights;
      c.maxFindingsPerCode = this.maxFindingsPerCode;
      c.deepCollision = this.deepCollision;
      return c;
    }

    public JsonObject toJson() {
      final JsonObject o = new JsonObject();
      o.addProperty("samples_per_key", this.samplesPerKey);
      o.addProperty("bone_length_tolerance", this.boneLengthTolerance);
      o.addProperty("rotation_step_deg", this.rotationStepDeg);
      o.addProperty("spike_min_deg", this.spikeMinDeg);
      o.addProperty("spike_net_ratio", this.spikeNetRatio);
      o.addProperty("root_step_heights", this.rootStepHeights);
      o.addProperty("root_spike_min_heights", this.rootSpikeMinHeights);
      o.addProperty("stretch_ratio", this.stretchRatio);
      o.addProperty("stretch_min_heights", this.stretchMinHeights);
      o.addProperty("stretch_warn_edges", this.stretchWarnEdges);
      o.addProperty("contact_band_heights", this.contactBandHeights);
      o.addProperty("contact_min_keys", this.contactMinKeys);
      o.addProperty("slide_heights", this.slideHeights);
      o.addProperty("slide_max_heights", this.slideMaxHeights);
      o.addProperty("penetration_heights", this.penetrationHeights);
      o.addProperty("grip_tolerance_heights", this.gripToleranceHeights);
      o.addProperty("max_findings_per_code", this.maxFindingsPerCode);
      o.addProperty("deep_collision",this.deepCollision);
      return o;
    }
  }

  /** Optional inputs the clip alone cannot give. */
  public record Context(boolean[] unmappedJoint, GripReference grip) {
    public static Context none() {
      return new Context(null, null);
    }
  }

  /** A weapon whose grip is known: the hand joint that holds it and the point on that hand (rest coordinates, the prop's {@code hand_joint_point}) where the weapon's origin is held. */
  public record GripReference(String handJoint, float[] handPoint) { }

  /** Cancellation and progress; called on the analysing thread. */
  public interface Progress {
    Progress NONE = new Progress() {
      @Override
      public void update(final double fraction, final String text) { }

      @Override
      public boolean cancelled() {
        return false;
      }
    };

    void update(double fraction, String text);

    boolean cancelled();
  }

  /** The poses of an animation, key by key. */
  public interface PoseSource {
    int keyCount();

    float fps();

    void sample(float keyPos, StudioPose out);

    default String mode() { return "clip"; }
    default String layerIdentity() { return ""; }
  }

  /** The clip as loaded (the original baseline without any correction). Works on a private copy so another thread may keep editing the clip. */
  public static PoseSource of(final StudioClip clip) {
    final StudioClip copy = snapshot(clip);
    return new PoseSource() {
      @Override
      public int keyCount() {
        return copy.keyframeCount();
      }

      @Override
      public float fps() {
        return copy.fps;
      }

      @Override
      public void sample(final float keyPos, final StudioPose out) {
        copy.sample(keyPos, out);
      }
    };
  }

  /** The clip with its correction layer applied exactly as the Blended preview and the export show it. Private copies of both. */
  public static PoseSource corrected(final StudioClip clip, final StudioCorrectionLayer layer, final StudioRig rig, final String handJoint) {
    final StudioClip copy = snapshot(clip);
    final StudioCorrectionLayer lay = layer.copy();
    final String identity=AnalysisFingerprint.layer(lay);
    final StudioPose tmp = new StudioPose(rig.jointCount);
    return new PoseSource() {
      public String mode() { return "generic"; }
      public String layerIdentity() { return identity; }
      @Override
      public int keyCount() {
        return copy.keyframeCount();
      }

      @Override
      public float fps() {
        return copy.fps;
      }

      @Override
      public void sample(final float keyPos, final StudioPose out) {
        copy.sample(keyPos, tmp);
        lay.evaluate(keyPos, tmp, out, lay.blendWeightAt(keyPos), rig, handJoint);
      }
    };
  }

  /** A deep copy of the key poses (small: keys times joints) so analysis never races with editing or playback. */
  public static StudioClip snapshot(final StudioClip c) {
    final List<StudioClip.Keyframe> keys = new ArrayList<>(c.keyframes.size());
    for(final StudioClip.Keyframe k : c.keyframes) {
      keys.add(new StudioClip.Keyframe(k.index, k.timeSec, k.pose.copy(), k.modified));
    }
    StudioClip copy = new StudioClip(c.character, c.sourceSha, c.clipSha, c.nativeModelSha, c.nativeAnimFile, c.nativeModelFile, c.cut, c.scene, c.slot, c.totalFrames, c.fps, c.domain, c.battleClipType,
      c.additionId, c.drgnDir, c.keyframeFingerprint, keys);
    copy.copyReplayMetadata(c);
    return copy;
  }

  // ---- results ---------------------------------------------------------------------------------------------------------------------------------------------------------

  /**
   * One finding. {@code startKey}..{@code endKey} are frame positions (-1 for a finding about the model rather than a frame); {@code peakKey} is the frame to open first. {@code value} is in
   * {@code unit}; {@code detail} is the technical sentence.
   */
  public record Finding(Code code, int startKey, int endKey, float peakKey, int joint, String jointName, String region, double value, double threshold, String unit, String detail) {
    public Kind kind() {
      return this.code.kind;
    }

    public boolean isDefinite() {
      return this.code.kind == Kind.DEFINITE;
    }

    /** Stable text identity (code, joint, interval); the same finding in a repeated analysis has the same id. */
    public String id() {
      return this.code.name() + ":" + (this.jointName.isEmpty() ? "-" : this.jointName) + ":" + this.startKey + "-" + this.endKey;
    }

    /** True when the other finding concerns the same thing: same code and joint, intervals overlapping (static findings match by code and joint). */
    public boolean sameAs(final Finding o) {
      if(this.code != o.code || !this.jointName.equals(o.jointName)) {
        return false;
      }
      if(this.startKey < 0 || o.startKey < 0) {
        return this.startKey < 0 && o.startKey < 0;
      }
      return this.startKey <= o.endKey && o.startKey <= this.endKey;
    }

    private String frames() {
      return this.startKey == this.endKey ? "frame " + this.startKey : "frames " + this.startKey + " to " + this.endKey;
    }

    private String where() {
      return this.region.isEmpty() ? "the body" : this.region.toLowerCase(Locale.ROOT);
    }

    /** Plain-language description for the Beginner view. */
    public String plain() {
      final String pct = String.format(Locale.ROOT, "%.0f%%", this.value * 100);
      return switch(this.code) {
        case NONFINITE_POSE -> "At " + this.frames() + " a pose value is not a valid number" + (this.jointName.isEmpty() ? "" : " (" + this.jointName + ")") + ", so the model cannot be shown correctly.";
        case NONFINITE_VERTEX -> "At " + this.frames() + " the skin produces invalid points, so parts of the model can vanish or flicker.";
        case BONE_LENGTH -> "At " + this.frames() + " a bone changes length (" + this.jointName + "). Bones should never stretch in this editor.";
        case WEIGHT_INVALID -> "Some of the model's skin weights are invalid (" + this.detail + "), so the skin may deform wrongly.";
        case UNMAPPED_WEIGHTED_JOINT -> "The joint " + this.jointName + " carries skin but is not matched to a body part of the original character, so the original animation cannot move it (" + this.detail + ").";
        case ROTATION_STEP -> "The " + this.where() + " turns very fast between " + this.frames() + " (" + String.format(Locale.ROOT, "%.0f", this.value) + " degrees in one step).";
        case ROTATION_SPIKE -> "The " + this.where() + " flips away and straight back around frame " + (int)this.peakKey + ", which often looks like a one-frame glitch.";
        case ROOT_STEP -> "The whole body jumps " + pct + " of its height between " + this.frames() + ".";
        case ROOT_SPIKE -> "The whole body jumps away and straight back around frame " + (int)this.peakKey + " (" + pct + " of its height).";
        case PERSISTENT_MESH_STRETCH -> (int)this.value + " triangle edges exceed the stretch limits in every valid sampled pose, mostly around the " + this.where() + ".";
        case MESH_STRETCH -> "At " + this.frames() + ", up to " + (int)this.value + " additional triangle edges exceed the stretch limits around the " + this.where() + ".";
        case FOOT_SLIDE -> "The " + this.where() + " seems to slide " + pct + " of the body height while it is on the floor (" + this.frames() + ").";
        case GROUND_PENETRATION -> "Part of the body goes " + pct + " of its height below the floor (" + this.frames() + ").";
        case GRIP_SEPARATION -> "The weapon moves " + pct + " of the body height away from where the hand usually holds it (" + this.frames() + ").";
      };
    }

    /** A suggested next action for the Beginner view. */
    public String action() {
      return switch(this.code) {
        case NONFINITE_POSE -> "Open that frame and use Reset Frame to Native, or type the value again.";
        case NONFINITE_VERTEX, BONE_LENGTH -> "This points at a damaged pose or rig: reset the frame to native, and calibrate the character again if it stays.";
        case WEIGHT_INVALID -> "Recalibrate in Studio. If invalid weights persist, correct the skin weights in Blender and reimport.";
        case UNMAPPED_WEIGHTED_JOINT -> "Check the skeleton mapping of that joint (File > Import Custom Character). If it is only a helper joint, ignore this.";
        case ROTATION_STEP -> "If the original game motion does this on purpose, leave it. Otherwise open the frame and correct that joint.";
        case ROTATION_SPIKE -> "Open the frame and compare it with the frames before and after; correct the joint if it looks wrong.";
        case ROOT_STEP, ROOT_SPIKE -> "If this is a jump or a lunge in the original, leave it. Otherwise open the frame and move the body back.";
        case PERSISTENT_MESH_STRETCH -> "Inspect the skin across the clip. If the issue recurs across native poses after calibration, inspect the skin weights in Blender.";
        case MESH_STRETCH -> "Inspect the indicated pose in Studio. Adjust an unintended joint angle there, or inspect the weights in Blender if the stretch recurs on native motion.";
        case FOOT_SLIDE -> "Open the first frame of the interval and use Plant Foot (IK tab), then apply it to the keys.";
        case GROUND_PENETRATION -> "Open the frame and raise the body, or turn grounding on for it.";
        case GRIP_SEPARATION -> "Open the frame and reposition the weapon in the hand (Weapon tab); a weapon release is not a defect.";
      };
    }

    public JsonObject toJson() {
      final JsonObject o = new JsonObject();
      o.addProperty("id", this.id());
      o.addProperty("code", this.code.name());
      o.addProperty("kind", this.code.kind.name());
      o.addProperty("start_frame", this.startKey);
      o.addProperty("end_frame", this.endKey);
      o.addProperty("peak_frame", this.peakKey);
      o.addProperty("joint", this.jointName);
      o.addProperty("joint_index", this.joint);
      o.addProperty("region", this.region);
      o.addProperty("value", round4(this.value));
      o.addProperty("threshold", round4(this.threshold));
      o.addProperty("unit", this.unit);
      o.addProperty("detail", this.detail);
      o.addProperty("plain", this.plain());
      o.addProperty("suggested_action", this.action());
      return o;
    }

    static Finding fromJson(final JsonObject o) {
      return new Finding(Code.valueOf(o.get("code").getAsString()), o.get("start_frame").getAsInt(), o.get("end_frame").getAsInt(), o.get("peak_frame").getAsFloat(), o.get("joint_index").getAsInt(),
        o.get("joint").getAsString(), o.get("region").getAsString(), o.get("value").getAsDouble(), o.get("threshold").getAsDouble(), o.get("unit").getAsString(), o.get("detail").getAsString());
    }
  }

  /** The outcome of one analysis. */
  public static final class Result {
    public String clipLabel = "";
    public String clipSha = "";
    public String keyframeFingerprint = "";
    /** Hash of the analysed poses themselves; differs between the original clip and a corrected one even though the clip identity is the same. */
    public String inputFingerprint = "";
    public String variant = "native";
    public int keys;
    public int samples;
    public float fps;
    public boolean complete = true;
    public Config config = new Config();
    public final List<Finding> findings = new ArrayList<>();
    public final Map<String, Double> measures = new LinkedHashMap<>();
    public final Map<String, Integer> dropped = new LinkedHashMap<>();
    ShadowReport shadow;
    String analysisMode="legacy";
    public String fingerprint = "", analysisFingerprint = "";
    public String rigFingerprint = "";
    public String profileIdentity = "";
    public String generatedUtc = "";
    private String diagnosticsVersion = VERSION;
    public final List<String> notes = new ArrayList<>();

    public int count(final Kind k) {
      int n = 0;
      for(final Finding f : this.findings) {
        if(f.kind() == k) {
          n++;
        }
      }
      return n;
    }

    public int count(final Code c) {
      int n = 0;
      for(final Finding f : this.findings) {
        if(f.code == c) {
          n++;
        }
      }
      return n;
    }

    public JsonObject toJson() {
      final JsonObject o = new JsonObject();
      o.addProperty("format", FORMAT);
      o.addProperty("version", 1);
      o.addProperty("diagnostics_version", this.diagnosticsVersion);
      o.addProperty("generated_utc", this.generatedUtc);
      o.addProperty("complete", this.complete);
      final JsonObject clip = new JsonObject();
      clip.addProperty("label", this.clipLabel);
      clip.addProperty("variant", this.variant);
      clip.addProperty("key_count", this.keys);
      clip.addProperty("samples", this.samples);
      clip.addProperty("fps", this.fps);
      clip.addProperty("clip_sha256", this.clipSha);
      clip.addProperty("keyframe_fingerprint", this.keyframeFingerprint);
      clip.addProperty("input_fingerprint", this.inputFingerprint);
      o.add("clip", clip);
      final JsonObject ch = new JsonObject();
      ch.addProperty("rig_fingerprint", this.rigFingerprint);
      ch.addProperty("profile_identity", this.profileIdentity);
      o.add("character", ch);
      o.add("config", this.config.toJson());
      o.addProperty("result_fingerprint", this.fingerprint);
      o.addProperty("analysis_mode",analysisMode);
      if(shadow!=null) o.add("shadow", GSON.toJsonTree(shadow));
      if(!analysisFingerprint.isEmpty()) o.addProperty("analysis_fingerprint", analysisFingerprint);
      final JsonObject sum = new JsonObject();
      sum.addProperty("definite", this.count(Kind.DEFINITE));
      sum.addProperty("heuristic", this.count(Kind.HEURISTIC));
      final JsonObject by = new JsonObject();
      for(final Code c : Code.values()) {
        final int n = this.count(c);
        if(n > 0) {
          by.addProperty(c.name(), n);
        }
      }
      sum.add("by_code", by);
      final JsonObject dr = new JsonObject();
      this.dropped.forEach(dr::addProperty);
      sum.add("dropped_beyond_limit", dr);
      o.add("summary", sum);
      final JsonObject m = new JsonObject();
      this.measures.forEach((k, v) -> m.addProperty(k, round4(v)));
      o.add("measures", m);
      final JsonArray f = new JsonArray();
      this.findings.forEach(x -> f.add(x.toJson()));
      o.add("findings", f);
      final JsonArray n = new JsonArray();
      this.notes.forEach(n::add);
      o.add("notes", n);
      final JsonArray lim = new JsonArray();
      lim.add("Heuristic warnings are measurements that crossed a threshold; a deliberate jump, a rapid strike, a weapon release or an exaggerated pose can cross them and be correct.");
      lim.add("Numbers do not establish that an animation looks right: look at the frame.");
      lim.add("Diagnostics only measure; they never change a pose, a keyframe or a weight.");
      o.add("limitations", lim);
      return o;
    }

    public String toJsonText() {
      return GSON.toJson(this.toJson());
    }

    public static Result fromJson(final JsonObject o) {
      final Result r = new Result();
      r.diagnosticsVersion = o.has("diagnostics_version") ? o.get("diagnostics_version").getAsString() : "";
      r.generatedUtc = o.has("generated_utc") ? o.get("generated_utc").getAsString() : "";
      r.complete = o.get("complete").getAsBoolean();
      final JsonObject clip = o.getAsJsonObject("clip");
      r.clipLabel = clip.get("label").getAsString();
      r.variant = clip.get("variant").getAsString();
      r.keys = clip.get("key_count").getAsInt();
      r.samples = clip.get("samples").getAsInt();
      r.fps = clip.get("fps").getAsFloat();
      r.clipSha = clip.get("clip_sha256").getAsString();
      r.keyframeFingerprint = clip.get("keyframe_fingerprint").getAsString();
      r.inputFingerprint = clip.get("input_fingerprint").getAsString();
      final JsonObject ch = o.getAsJsonObject("character");
      r.rigFingerprint = ch.get("rig_fingerprint").getAsString();
      r.profileIdentity = ch.get("profile_identity").getAsString();
      r.fingerprint = o.get("result_fingerprint").getAsString();
      if(o.has("analysis_mode")) r.analysisMode=o.get("analysis_mode").getAsString();
      if(o.has("config")) r.config=new GsonBuilder().setFieldNamingPolicy(com.google.gson.FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
          .create().fromJson(o.get("config"),Config.class);
      if(o.has("shadow")) r.shadow=GSON.fromJson(o.get("shadow"), ShadowReport.class);
      if(o.has("analysis_fingerprint")) r.analysisFingerprint = o.get("analysis_fingerprint").getAsString();
      for(final JsonElement e : o.getAsJsonArray("findings")) {
        r.findings.add(Finding.fromJson(e.getAsJsonObject()));
      }
      for(final var e : o.getAsJsonObject("measures").entrySet()) {
        r.measures.put(e.getKey(), e.getValue().getAsDouble());
      }
      return r;
    }
  }

  /** Baseline against corrected: which findings are gone, which remain and which are new. */
  public record Comparison(List<Finding> resolved, List<Finding> remaining, List<Finding> introduced) {
    public String plain() {
      return resolved.size() + " resolved, " + remaining.size() + " still present, " + introduced.size() + " new.";
    }
  }

  /** Why the two results cannot be compared, or null. Different clip, different calibration or an incomplete analysis are never compared silently. */
  public static String incomparable(final Result baseline, final Result corrected) {
    if(!baseline.complete || !corrected.complete) {
      return "One of the analyses was cancelled before it finished.";
    }
    if((baseline.analysisMode.endsWith("-replay") || corrected.analysisMode.endsWith("-replay"))
        && !baseline.analysisMode.equals(corrected.analysisMode)) {
      return "Analyse both clips with the same replay mode.";
    }
    if(!baseline.diagnosticsVersion.equals(corrected.diagnosticsVersion)) {
      return "The analyses use different diagnostic versions. Analyse both with the current Studio.";
    }
    if(!baseline.clipSha.equals(corrected.clipSha) || !baseline.keyframeFingerprint.equals(corrected.keyframeFingerprint) || baseline.keys != corrected.keys) {
      return "The two analyses are of different animations.";
    }
    if(!baseline.rigFingerprint.equals(corrected.rigFingerprint)) {
      return "The baseline was made for another calibration of this character.";
    }
    return null;
  }

  static boolean reusableBaseline(Result base, Result corrected, ReplaySampler empty, StudioRig rig, Config cfg,
                                  Context context, String profile) {
    if(base==null || !"native".equals(base.variant) || incomparable(base,corrected)!=null
        || !empty.mode().equals(base.analysisMode) || !base.analysisMode.equals(corrected.analysisMode)
        || base.shadow==null || !base.shadow.cacheable() || base.analysisFingerprint.isBlank()
        || corrected.analysisFingerprint.isBlank() || !base.config.toJson().equals(cfg.toJson())) return false;
    try {
      return base.analysisFingerprint.equals(AnalysisFingerprint.of(rig,empty.clip,cfg,profile,context,empty));
    } catch(java.util.concurrent.CancellationException cancelled) {
      throw cancelled;
    } catch(java.io.IOException | RuntimeException unavailable) {
      return false;
    }
  }

  public static Comparison compare(final Result baseline, final Result corrected) {
    final String why = incomparable(baseline, corrected);
    if(why != null) {
      throw new IllegalArgumentException(why);
    }
    final List<Finding> resolved = new ArrayList<>();
    final List<Finding> remaining = new ArrayList<>();
    final List<Finding> introduced = new ArrayList<>();
    for(final Finding b : baseline.findings) {
      (corrected.findings.stream().anyMatch(b::sameAs) ? remaining : resolved).add(b);
    }
    for(final Finding c : corrected.findings) {
      if(baseline.findings.stream().noneMatch(c::sameAs)) {
        introduced.add(c);
      }
    }
    return new Comparison(resolved, remaining, introduced);
  }

  // ---- preparation (per rig, reused by a whole clip inventory) --------------------------------------------------------------------------------------------------------

  /** Per-rig data that does not depend on a clip: mesh edges with their rest lengths, rest height, floor, feet and the weight checks. Immutable after construction. */
  public static final class Prepared {
    final StudioRig rig;
    final float restHeight;
    final float restMinY;
    final int[] ea;
    final int[] eb;
    final float[] edgeRest;
    final int[] feet;
    final String[] footNames;
    final int hips;

    public Prepared(final StudioRig rig) {
      this.rig = rig;
      float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
      for(int i = 1; i < rig.restPositions.length; i += 3) {
        lo = Math.min(lo, rig.restPositions[i]);
        hi = Math.max(hi, rig.restPositions[i]);
      }
      this.restMinY = lo;
      this.restHeight = hi - lo > 1e-6f ? hi - lo : 1f;
      final HashSet<Long> seen = new HashSet<>();
      final List<int[]> edges = new ArrayList<>();
      for(int t = 0; t < rig.indices.length / 3; t++) {
        for(int e = 0; e < 3; e++) {
          final int a = rig.indices[t * 3 + e], b = rig.indices[t * 3 + (e + 1) % 3];
          final int lw = Math.min(a, b), hg = Math.max(a, b);
          if(lw != hg && seen.add(((long)lw << 32) | hg)) {
            edges.add(new int[] {lw, hg});
          }
        }
      }
      this.ea = new int[edges.size()];
      this.eb = new int[edges.size()];
      this.edgeRest = new float[edges.size()];
      for(int i = 0; i < this.ea.length; i++) {
        this.ea[i] = edges.get(i)[0];
        this.eb[i] = edges.get(i)[1];
        final float dx = rig.restPositions[this.ea[i] * 3] - rig.restPositions[this.eb[i] * 3];
        final float dy = rig.restPositions[this.ea[i] * 3 + 1] - rig.restPositions[this.eb[i] * 3 + 1];
        final float dz = rig.restPositions[this.ea[i] * 3 + 2] - rig.restPositions[this.eb[i] * 3 + 2];
        this.edgeRest[i] = (float)Math.sqrt(dx * dx + dy * dy + dz * dz);
      }
      final List<Integer> feet = new ArrayList<>();
      final List<String> names = new ArrayList<>();
      for(final String n : new String[] {"LeftFoot", "RightFoot"}) {
        final int j = rig.indexOf(n);
        if(j >= 0) {
          feet.add(j);
          names.add(n);
        }
      }
      this.feet = feet.stream().mapToInt(Integer::intValue).toArray();
      this.footNames = names.toArray(new String[0]);
      final int h = rig.indexOf("Hips");
      int root = h;
      for(int j = 0; root < 0 && j < rig.jointCount; j++) {
        if(rig.parents[j] < 0) {
          root = j;
        }
      }
      this.hips = Math.max(root, 0);
    }

    public int edgeCount() {
      return this.ea.length;
    }
  }

  // ---- analysis ----------------------------------------------------------------------------------------------------------------------------------------------------------

  public static Result analyze(final StudioRig rig, final PoseSource src, final String label, final Config cfg, final Context ctx, final Progress prog) {
    return analyze(new Prepared(rig), src, label, "native", cfg, ctx, prog);
  }

  private static double round4(final double v) {
    return Double.isFinite(v) ? Math.round(v * 10000.0) / 10000.0 : v;
  }

  private static String fmt(final double v) {
    return String.format(Locale.ROOT, "%.4f", v);
  }

  /** Largest relative change of any bone's length, for rotations {@code rot} and joint positions {@code pos} of one pose; also the joint where it happens (index in element 1). Package-private for tests. */
  static double[] boneLengthDeviation(final StudioRig rig, final Matrix3f[] rot, final Vector3f[] pos) {
    double worst = 0;
    int at = -1;
    for(int j = 0; j < rig.jointCount; j++) {
      final int p = rig.parents[j];
      if(p < 0) {
        continue;
      }
      final double rest = new Vector3f(rig.pivots[j]).sub(rig.pivots[p]).length();
      if(rest < 1e-6) {
        continue;
      }
      final double posed = new Vector3f(pos[j]).sub(pos[p]).length();
      final double dev = Math.abs(posed - rest) / rest;
      // a non-rotation matrix at the parent also changes how the skin follows it
      final Matrix3f r = rot[p];
      final Matrix3f rt = new Matrix3f(r).transpose();
      final Matrix3f id = new Matrix3f(r).mul(rt);
      double ortho = 0;
      for(int a = 0; a < 3; a++) {
        for(int b = 0; b < 3; b++) {
          ortho = Math.max(ortho, Math.abs(id.get(a, b) - (a == b ? 1 : 0)));
        }
      }
      final double d = Math.max(dev, ortho);
      if(!(d <= worst)) {
        worst = d;
        at = j;
      }
    }
    return new double[] {worst, at};
  }

  public static Result analyze(final Prepared prep, final PoseSource src, final String label, final String variant, final Config cfg, final Context ctx, final Progress prog) {
    final StudioRig rig = prep.rig;
    final int n = rig.jointCount;
    final boolean gripAvailable = !(src instanceof ReplaySampler replay) || replay.gripObservable();
    final boolean replayMath = src instanceof ReplaySampler;
    final int keys = src.keyCount();
    final int per = Math.max(1, cfg.samplesPerKey);
    final int total = keys <= 1 ? 1 : (keys - 1) * per + 1;
    final Result res = new Result();
    res.clipLabel = label;
    res.variant = variant;
    res.keys = keys;
    res.samples = total;
    res.fps = src.fps();
    res.config = cfg.copy();
    res.rigFingerprint = rig.rigFingerprint;
    final double height = prep.restHeight;
    final List<Finding> raw = new ArrayList<>();
    final StudioPose pose = new StudioPose(n);
    final float[] skin = new float[rig.vertexCount * 3];
    final float minEdge = (float)(cfg.stretchMinHeights * height);
    final int[] tornAtJoint = new int[n];
    final int[] edgeHits = new int[prep.ea.length];
    final int[][] tornHist = new int[total][];
    int validSamples = 0;

    // per-sample records (small arrays only; no mesh is kept)
    final int[] tornCount = new int[total];
    final double[] tornLongest = new double[total];
    final int[] tornTop = new int[total];
    final double[] penetration = new double[total];
    final boolean[] grounded = new boolean[total];
    final boolean[] valid = new boolean[total];
    final float[][] hipsWorld = new float[total][3];
    final float[][][] footWorld = new float[prep.feet.length][total][3];
    final double[] grip = new double[total];
    Arrays.fill(grip, Double.NaN);
    final float[][] keyQuat = new float[keys][];
    final boolean[] keyValid = new boolean[keys];
    final StringBuilder input = new StringBuilder("poses-v1;");
    double maxBone = 0;
    String maxBoneJoint = "";

    final Quaternionf q = new Quaternionf();
    for(int s = 0; s < total; s++) {
      if(prog.cancelled()) {
        res.complete = false;
        res.notes.add("Analysis was cancelled at sample " + s + " of " + total + "; the result is incomplete and is not saved or compared.");
        return res;
      }
      if(s % 4 == 0) {
        prog.update((double)s / total, "Frame " + String.format(Locale.ROOT, "%.1f", s / (double)per) + " of " + (keys - 1));
      }
      final float keyPos = keys <= 1 ? 0f : (float)s / per;
      src.sample(keyPos, pose);
      final boolean isKey = s % per == 0;
      final int keyIdx = s / per;
      boolean finite = true;
      int badJoint = -1;
      for(int j = 0; j < n && finite; j++) {
        for(int a = 0; a < 3; a++) {
          if(!Float.isFinite(pose.euler[j][a])) {
            finite = false;
            badJoint = j;
          }
        }
      }
      for(int a = 0; a < 3; a++) {
        if(!Float.isFinite(pose.rootOffset[a]) || (pose.weaponVisible && (!Float.isFinite(pose.weaponEuler[a]) || !Float.isFinite(pose.weaponPos[a])))) {
          finite = false;
        }
      }
      if(isKey) {
        input.append(keyIdx).append(':');
        for(int j = 0; j < n; j++) {
          input.append(fmt(pose.euler[j][0])).append(',').append(fmt(pose.euler[j][1])).append(',').append(fmt(pose.euler[j][2])).append('|');
        }
        input.append(fmt(pose.rootOffset[0])).append(',').append(fmt(pose.rootOffset[1])).append(',').append(fmt(pose.rootOffset[2])).append(pose.ground ? 'g' : 'f').append(pose.weaponVisible ? 'w' : 'n');
        if(pose.weaponVisible) {
          input.append(fmt(pose.weaponEuler[0])).append(',').append(fmt(pose.weaponEuler[1])).append(',').append(fmt(pose.weaponEuler[2])).append(',')
            .append(fmt(pose.weaponPos[0])).append(',').append(fmt(pose.weaponPos[1])).append(',').append(fmt(pose.weaponPos[2]));
        }
        input.append(';');
      }
      if(!finite) {
        raw.add(new Finding(Code.NONFINITE_POSE, (int)Math.floor(keyPos), (int)Math.ceil(keyPos), keyPos, badJoint, badJoint >= 0 ? rig.names[badJoint] : "",
          badJoint >= 0 ? BodyRegion.forJoint(rig.names[badJoint]).label : "", Double.NaN, 0, "value", "A joint angle, the root offset or the weapon transform is NaN or infinite at frame " + fmt(keyPos) + "."));
        continue;
      }
      valid[s] = true;
      if(isKey) {
        keyValid[keyIdx] = true;
        final float[] qs = new float[n * 4];
        for(int j = 0; j < n; j++) {
          q.setFromNormalized(replayMath
            ? ReplaySampler.eulerMatrix(pose.euler[j][0], pose.euler[j][1], pose.euler[j][2])
            : StudioRig.eulerMatrix(pose.euler[j][0], pose.euler[j][1], pose.euler[j][2]));
          qs[j * 4] = q.x;
          qs[j * 4 + 1] = q.y;
          qs[j * 4 + 2] = q.z;
          qs[j * 4 + 3] = q.w;
        }
        keyQuat[keyIdx] = qs;
      }
      final Matrix3f[] rot = replayMath ? ReplaySampler.rotations(rig, pose.euler) : rig.rotations(pose.euler);
      final Vector3f[] pos = rig.positions(rot);
      final double[] bl = boneLengthDeviation(rig, rot, pos);
      if(bl[0] > maxBone) {
        maxBone = bl[0];
        maxBoneJoint = bl[1] >= 0 ? rig.names[(int)bl[1]] : "";
      }
      if(bl[0] > cfg.boneLengthTolerance && bl[1] >= 0) {
        final int j = (int)bl[1];
        raw.add(new Finding(Code.BONE_LENGTH, (int)Math.floor(keyPos), (int)Math.ceil(keyPos), keyPos, j, rig.names[j], BodyRegion.forJoint(rig.names[j]).label, bl[0], cfg.boneLengthTolerance, "relative",
          "Bone " + rig.names[j] + " changes length by " + fmt(bl[0]) + " (relative) at frame " + fmt(keyPos) + "."));
      }
      rig.skin(rot, pos, skin, null);
      int badVertex = -1;
      for(int i = 0; i < skin.length; i++) {
        if(!Float.isFinite(skin[i])) {
          badVertex = i / 3;
          break;
        }
      }
      if(badVertex >= 0) {
        final int j = rig.dominantJoint(badVertex);
        raw.add(new Finding(Code.NONFINITE_VERTEX, (int)Math.floor(keyPos), (int)Math.ceil(keyPos), keyPos, j, rig.names[j], BodyRegion.forJoint(rig.names[j]).label, badVertex, 0, "vertex",
          "Skinned vertex " + badVertex + " (mostly weighted to " + rig.names[j] + ") is not finite at frame " + fmt(keyPos) + "."));
        valid[s] = false;
        continue;
      }
      final Vector3f shift = pose.ground ? StudioCorrectionLayer.CorrectiveKeyframe.groundShift(rig, skin, pose.rootOffset) : new Vector3f(pose.rootOffset[0], pose.rootOffset[1], pose.rootOffset[2]);
      grounded[s] = pose.ground;
      float low = Float.MAX_VALUE;
      for(int i = 1; i < skin.length; i += 3) {
        low = Math.min(low, skin[i]);
      }
      penetration[s] = pose.ground ? 0 : prep.restMinY - (low + shift.y);
      hipsWorld[s][0] = pos[prep.hips].x + shift.x;
      hipsWorld[s][1] = pos[prep.hips].y + shift.y;
      hipsWorld[s][2] = pos[prep.hips].z + shift.z;
      for(int f = 0; f < prep.feet.length; f++) {
        final Vector3f p = pos[prep.feet[f]];
        footWorld[f][s][0] = p.x + shift.x;
        footWorld[f][s][1] = p.y + shift.y;
        footWorld[f][s][2] = p.z + shift.z;
      }
      if(gripAvailable && ctx.grip() != null && pose.weaponVisible) {
        final int hj = rig.indexOf(ctx.grip().handJoint());
        if(hj >= 0) {
          // the weapon's origin is where the weapon is held (the editor's "snap to hand" puts it on the hand point)
          final Vector3f hand = StudioWeapon.handWorldTarget(rig, rot, pos, ctx.grip().handJoint(), ctx.grip().handPoint()).add(shift);
          grip[s] = hand.distance(pose.weaponPos[0], pose.weaponPos[1], pose.weaponPos[2]);
        }
      }
      // torn edges (the accepted criterion)
      int count = 0;
      double longest = 0;
      Arrays.fill(tornAtJoint, 0);
      for(int i = 0; i < prep.ea.length; i++) {
        final float r0 = prep.edgeRest[i];
        if(r0 <= 1e-5f) {
          continue;
        }
        final int a = prep.ea[i], b = prep.eb[i];
        final double dx = (double)skin[a * 3] - skin[b * 3], dy = (double)skin[a * 3 + 1] - skin[b * 3 + 1], dz = (double)skin[a * 3 + 2] - skin[b * 3 + 2];
        final double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if(len / r0 > cfg.stretchRatio && len > minEdge) {
          count++;
          longest = Math.max(longest, len);
          tornAtJoint[rig.dominantJoint(a)]++;
          edgeHits[i]++;
        }
      }
      tornCount[s] = count;
      tornLongest[s] = longest;
      tornHist[s] = count > 0 ? tornAtJoint.clone() : null;
      validSamples++;
    }
    // Count edges shared by all valid samples separately from frame-specific edges.
    int constantEdges = 0;
    final int[] constantHist = new int[n];
    if(validSamples > 0) {
      for(int i = 0; i < edgeHits.length; i++) {
        if(edgeHits[i] == validSamples) {
          constantEdges++;
          constantHist[rig.dominantJoint(prep.ea[i])]++;
        }
      }
    }
    for(int s = 0; s < total; s++) {
      if(!valid[s]) {
        continue;
      }
      tornCount[s] -= constantEdges;
      int top = 0;
      if(tornHist[s] != null) {
        for(int j = 1; j < n; j++) {
          if(tornHist[s][j] - constantHist[j] > tornHist[s][top] - constantHist[top]) {
            top = j;
          }
        }
      }
      tornTop[s] = top;
      tornHist[s] = null;
    }
    res.inputFingerprint = StudioCharacterGlb.sha256(input.toString().getBytes(StandardCharsets.UTF_8));

    // ---- static checks (model, not frame)
    int badWeights = 0;
    double worstSum = 0;
    final int[] weightedVertices = new int[n];
    for(int v = 0; v < rig.vertexCount; v++) {
      double sum = 0;
      boolean bad = false;
      for(int k = 0; k < 4; k++) {
        final float w = rig.weightOf(v, k);
        final int j = rig.influenceOf(v, k);
        if(!Float.isFinite(w) || w < -1e-6f || w > 1.0001f || (w > 0 && (j < 0 || j >= n))) {
          bad = true;
        } else if(w > 0) {
          sum += w;
          weightedVertices[j]++;
        }
      }
      worstSum = Math.max(worstSum, Math.abs(sum - 1));
      if(bad || Math.abs(sum - 1) > 0.01) {
        badWeights++;
      }
    }
    res.measures.put("worst_weight_sum_error", worstSum);
    if(badWeights > 0) {
      raw.add(new Finding(Code.WEIGHT_INVALID, -1, -1, 0, -1, "", "", badWeights, 0, "vertices", badWeights + " vertices have non-finite or out-of-range weights or a weight sum off by more than 0.01 (worst " + fmt(worstSum) + ")."));
    }
    if(ctx.unmappedJoint() != null && ctx.unmappedJoint().length == n) {
      for(int j = 0; j < n; j++) {
        if(ctx.unmappedJoint()[j] && weightedVertices[j] > 0) {
          raw.add(new Finding(Code.UNMAPPED_WEIGHTED_JOINT, -1, -1, 0, j, rig.names[j], BodyRegion.forJoint(rig.names[j]).label, weightedVertices[j], 0, "vertices",
            weightedVertices[j] + " vertices (" + String.format(Locale.ROOT, "%.2f", 100.0 * weightedVertices[j] / rig.vertexCount) + "% of the skin) are weighted to " + rig.names[j] + ", which has no original part."));
        }
      }
    } else if(ctx.unmappedJoint() == null) {
      res.notes.add("Skeleton mapping not available: unmapped weighted joints were not checked.");
    }

    // ---- key-to-key joint rotation: steps and flip-and-return spikes (angle between rotations, so Euler poles cannot cause false alarms)
    double maxStep = 0;
    String maxStepJoint = "";
    for(int k = 1; k < keys; k++) {
      if(!keyValid[k] || !keyValid[k - 1]) {
        continue;
      }
      for(int j = 0; j < n; j++) {
        final double a = angleDeg(keyQuat[k - 1], keyQuat[k], j);
        if(a > maxStep) {
          maxStep = a;
          maxStepJoint = rig.names[j];
        }
        if(a > cfg.rotationStepDeg) {
          raw.add(new Finding(Code.ROTATION_STEP, k - 1, k, k, j, rig.names[j], BodyRegion.forJoint(rig.names[j]).label, a, cfg.rotationStepDeg, "degrees",
            rig.names[j] + " turns " + fmt(a) + " degrees between frame " + (k - 1) + " and " + k + " (limit " + fmt(cfg.rotationStepDeg) + ")."));
        }
      }
    }
    double maxSpike = 0;
    for(int k = 1; k + 1 < keys; k++) {
      if(!keyValid[k - 1] || !keyValid[k] || !keyValid[k + 1]) {
        continue;
      }
      for(int j = 0; j < n; j++) {
        final double a = angleDeg(keyQuat[k - 1], keyQuat[k], j), c = angleDeg(keyQuat[k], keyQuat[k + 1], j), net = angleDeg(keyQuat[k - 1], keyQuat[k + 1], j);
        final double smaller = Math.min(a, c);
        if(a >= cfg.spikeMinDeg && c >= cfg.spikeMinDeg && net < cfg.spikeNetRatio * smaller) {
          maxSpike = Math.max(maxSpike, smaller);
          raw.add(new Finding(Code.ROTATION_SPIKE, k - 1, k + 1, k, j, rig.names[j], BodyRegion.forJoint(rig.names[j]).label, smaller, cfg.spikeMinDeg, "degrees",
            rig.names[j] + " turns " + fmt(a) + " then " + fmt(c) + " degrees but ends only " + fmt(net) + " degrees from where it started (frames " + (k - 1) + " to " + (k + 1) + ")."));
        }
      }
    }
    res.measures.put("max_bone_length_deviation", maxBone);
    res.measures.put("max_rotation_step_deg", maxStep);
    res.measures.put("max_rotation_spike_deg", maxSpike);

    // ---- body path: steps and spikes of the hips in the world (grounding and root offset included)
    double maxRoot = 0;
    for(int k = 1; k < keys; k++) {
      final int s0 = (k - 1) * per, s1 = k * per;
      if(!valid[s0] || !valid[s1]) {
        continue;
      }
      final double d = dist(hipsWorld[s0], hipsWorld[s1]) / height;
      maxRoot = Math.max(maxRoot, d);
      if(d > cfg.rootStepHeights) {
        raw.add(new Finding(Code.ROOT_STEP, k - 1, k, k, prep.hips, rig.names[prep.hips], BodyRegion.HIPS_ROOT.label, d, cfg.rootStepHeights, "body height",
          "The hips move " + fmt(d) + " body heights between frame " + (k - 1) + " and " + k + " (limit " + fmt(cfg.rootStepHeights) + ")."));
      }
    }
    for(int k = 1; k + 1 < keys; k++) {
      final int sa = (k - 1) * per, sb = k * per, sc = (k + 1) * per;
      if(!valid[sa] || !valid[sb] || !valid[sc]) {
        continue;
      }
      final double a = dist(hipsWorld[sa], hipsWorld[sb]) / height, c = dist(hipsWorld[sb], hipsWorld[sc]) / height, net = dist(hipsWorld[sa], hipsWorld[sc]) / height;
      if(a >= cfg.rootSpikeMinHeights && c >= cfg.rootSpikeMinHeights && net < cfg.spikeNetRatio * Math.min(a, c)) {
        raw.add(new Finding(Code.ROOT_SPIKE, k - 1, k + 1, k, prep.hips, rig.names[prep.hips], BodyRegion.HIPS_ROOT.label, Math.min(a, c), cfg.rootSpikeMinHeights, "body height",
          "The hips move " + fmt(a) + " then " + fmt(c) + " body heights but end only " + fmt(net) + " from where they started (frames " + (k - 1) + " to " + (k + 1) + ")."));
      }
    }
    res.measures.put("max_root_step_body_heights", maxRoot);

    // ---- skin stretching: runs of samples at or above the warning count
    int peakTorn = 0;
    int runStart = -1;
    for(int s = 0; s <= total; s++) {
      final boolean on = s < total && valid[s] && tornCount[s] >= cfg.stretchWarnEdges;
      if(s < total && valid[s]) {
        peakTorn = Math.max(peakTorn, tornCount[s]);
      }
      if(on && runStart < 0) {
        runStart = s;
      } else if(!on && runStart >= 0) {
        int peak = runStart;
        for(int t = runStart; t < s; t++) {
          if(tornCount[t] > tornCount[peak]) {
            peak = t;
          }
        }
        final int j = tornTop[peak];
        raw.add(new Finding(Code.MESH_STRETCH, (int)Math.floor(runStart / (double)per), (int)Math.ceil((s - 1) / (double)per), peak / (float)per, j, rig.names[j], BodyRegion.forJoint(rig.names[j]).label,
          tornCount[peak], cfg.stretchWarnEdges, "edges", tornCount[peak] + " edges are more than " + fmt(cfg.stretchRatio) + " times their rest length (longest " + fmt(tornLongest[peak] / height) + " body heights), mostly around " + rig.names[j] + "."));
        runStart = -1;
      }
    }
    res.measures.put("peak_stretched_edges", (double)peakTorn);
    res.measures.put("constant_stretched_edges", (double)constantEdges);
    if(constantEdges > 0) {
      int top = 0;
      for(int j = 1; j < n; j++) {
        if(constantHist[j] > constantHist[top]) {
          top = j;
        }
      }
      raw.add(new Finding(Code.PERSISTENT_MESH_STRETCH, -1, -1, -1, top, rig.names[top], BodyRegion.forJoint(rig.names[top]).label,
        constantEdges, 0, "edges", "Each edge exceeded " + fmt(cfg.stretchRatio) + " times rest length and "
        + fmt(minEdge / height) + " body heights in all " + validSamples + " valid samples. One qualifying edge is sufficient for this warning."));
    }
    res.measures.put("mesh_edges", (double)prep.edgeCount());

    // ---- planted feet that slide: runs where the ankle stays within a band of its rest height above the floor
    double maxSlide = 0;
    final int minRunSamples = (Math.max(2, cfg.contactMinKeys) - 1) * per + 1;
    for(int f = 0; f < prep.feet.length; f++) {
      final double restAnkle = rig.pivots[prep.feet[f]].y - prep.restMinY;
      int start = -1;
      for(int s = 0; s <= total; s++) {
        final boolean contact = s < total && valid[s] && footWorld[f][s][1] - prep.restMinY - restAnkle <= cfg.contactBandHeights * height;
        if(contact && start < 0) {
          start = s;
        } else if(!contact && start >= 0) {
          final int end = s - 1;
          if(end - start + 1 >= minRunSamples) {
            double far = 0;
            int farAt = start;
            for(int t = start; t <= end; t++) {
              final double dx = footWorld[f][t][0] - footWorld[f][start][0], dz = footWorld[f][t][2] - footWorld[f][start][2];
              final double d = Math.sqrt(dx * dx + dz * dz) / height;
              if(d > far) {
                far = d;
                farAt = t;
              }
            }
            if(far <= cfg.slideMaxHeights) {
              maxSlide = Math.max(maxSlide, far);
            }
            if(far > cfg.slideHeights && far <= cfg.slideMaxHeights) {
              final int j = prep.feet[f];
              raw.add(new Finding(Code.FOOT_SLIDE, (int)Math.floor(start / (double)per), (int)Math.ceil(end / (double)per), farAt / (float)per, j, rig.names[j], BodyRegion.forJoint(rig.names[j]).label,
                far, cfg.slideHeights, "body height", rig.names[j] + " stays within " + fmt(cfg.contactBandHeights) + " body heights of the floor from frame " + fmt(start / (double)per) + " to " + fmt(end / (double)per)
                + " while moving " + fmt(far) + " body heights sideways."));
            }
          }
          start = -1;
        }
      }
    }
    res.measures.put("max_planted_foot_travel_body_heights", maxSlide);

    // ---- below the floor (only meaningful when the pose is not grounded)
    double maxPen = 0;
    int penStart = -1;
    for(int s = 0; s <= total; s++) {
      final boolean on = s < total && valid[s] && !grounded[s] && penetration[s] > cfg.penetrationHeights * height;
      if(s < total && valid[s] && !grounded[s]) {
        maxPen = Math.max(maxPen, penetration[s] / height);
      }
      if(on && penStart < 0) {
        penStart = s;
      } else if(!on && penStart >= 0) {
        int peak = penStart;
        for(int t = penStart; t < s; t++) {
          if(penetration[t] > penetration[peak]) {
            peak = t;
          }
        }
        raw.add(new Finding(Code.GROUND_PENETRATION, (int)Math.floor(penStart / (double)per), (int)Math.ceil((s - 1) / (double)per), peak / (float)per, -1, "", "", penetration[peak] / height, cfg.penetrationHeights,
          "body height", "The lowest skin point is " + fmt(penetration[peak] / height) + " body heights below the floor (limit " + fmt(cfg.penetrationHeights) + "); the pose is not grounded."));
        penStart = -1;
      }
    }
    res.measures.put("max_penetration_body_heights", maxPen);

    // ---- weapon grip: deviation of the grip-to-hand distance from its usual value in this clip
    if(gripAvailable && ctx.grip() != null) {
      final double[] finite = Arrays.stream(grip).filter(Double::isFinite).sorted().toArray();
      if(finite.length > 0) {
        final double median = finite[finite.length / 2];
        double maxDev = 0;
        int gs = -1;
        for(int s = 0; s <= total; s++) {
          final boolean has = s < total && Double.isFinite(grip[s]);
          final boolean on = has && Math.abs(grip[s] - median) / height > cfg.gripToleranceHeights;
          if(has) {
            maxDev = Math.max(maxDev, Math.abs(grip[s] - median) / height);
          }
          if(on && gs < 0) {
            gs = s;
          } else if(!on && gs >= 0) {
            int peak = gs;
            for(int t = gs; t < s; t++) {
              if(Double.isFinite(grip[t]) && Math.abs(grip[t] - median) > Math.abs(grip[peak] - median)) {
                peak = t;
              }
            }
            raw.add(new Finding(Code.GRIP_SEPARATION, (int)Math.floor(gs / (double)per), (int)Math.ceil((s - 1) / (double)per), peak / (float)per, rig.indexOf(ctx.grip().handJoint()), ctx.grip().handJoint(),
              BodyRegion.forJoint(ctx.grip().handJoint()).label, Math.abs(grip[peak] - median) / height, cfg.gripToleranceHeights, "body height",
              "Grip point to hand distance is " + fmt(grip[peak] / height) + " body heights, the usual value in this clip is " + fmt(median / height) + "."));
            gs = -1;
          }
        }
        res.measures.put("max_grip_deviation_body_heights", maxDev);
        res.measures.put("usual_grip_distance_body_heights", median / height);
      } else {
        res.notes.add("A weapon grip reference was given but the weapon is not shown in any frame of this clip: grip separation was not measured.");
      }
    } else {
      res.notes.add("No weapon with a grip reference: grip separation was not measured.");
    }
    res.measures.put("rest_height", height);
    res.measures.put("mesh_min_edge_length", (double)minEdge);
    res.notes.add(maxBoneJoint.isEmpty() ? "" : "Largest bone length deviation at " + maxBoneJoint + ".");
    res.notes.removeIf(String::isEmpty);
    if(!maxStepJoint.isEmpty()) {
      res.notes.add("Fastest joint turn between two keys: " + maxStepJoint + ".");
    }

    // ---- order, cap, fingerprint
    raw.sort(Comparator.comparingInt((Finding f) -> f.code().ordinal()).thenComparingInt(Finding::startKey).thenComparingInt(Finding::joint).thenComparingInt(Finding::endKey));
    final Map<Code, Integer> kept = new LinkedHashMap<>();
    for(final Finding f : raw) {
      final int have = kept.merge(f.code(), 1, Integer::sum);
      if(have <= cfg.maxFindingsPerCode) {
        res.findings.add(f);
      } else {
        res.dropped.merge(f.code().name(), 1, Integer::sum);
      }
    }
    res.fingerprint = fingerprintOf(res);
    prog.update(1.0, "Done");
    return res;
  }

  private static double dist(final float[] a, final float[] b) {
    final double dx = (double)a[0] - b[0], dy = (double)a[1] - b[1], dz = (double)a[2] - b[2];
    return Math.sqrt(dx * dx + dy * dy + dz * dz);
  }

  private static double angleDeg(final float[] qa, final float[] qb, final int j) {
    final double dot = Math.abs((double)qa[j * 4] * qb[j * 4] + (double)qa[j * 4 + 1] * qb[j * 4 + 1] + (double)qa[j * 4 + 2] * qb[j * 4 + 2] + (double)qa[j * 4 + 3] * qb[j * 4 + 3]);
    return Math.toDegrees(2 * Math.acos(Math.min(1.0, dot)));
  }

  /** Hash of everything that defines the result (no clock, no path). */
  static String fingerprintOf(final Result r) {
    final StringBuilder sb = new StringBuilder("diag-v1;").append(VERSION).append(';').append(r.clipSha).append(';').append(r.keyframeFingerprint).append(';').append(r.inputFingerprint).append(';')
      .append(r.rigFingerprint).append(';').append(r.keys).append(';').append(r.samples).append(';').append(r.config.toJson()).append(';');
    for(final Finding f : r.findings) {
      sb.append(f.id()).append('|').append(f.peakKey()).append('|').append(fmt(f.value())).append('|').append(f.detail()).append(';');
    }
    r.measures.forEach((k, v) -> sb.append(k).append('=').append(fmt(v)).append(';'));
    r.dropped.forEach((k, v) -> sb.append("drop:").append(k).append('=').append(v).append(';'));
    return StudioCharacterGlb.sha256(sb.toString().getBytes(StandardCharsets.UTF_8));
  }

  /** Stamps identity and time on a finished result (the time is not part of the fingerprint). */
  public static void stamp(final Result r, final StudioClip clip, final String profileIdentity) {
    r.clipSha = clip.clipSha;
    r.keyframeFingerprint = clip.keyframeFingerprint;
    r.profileIdentity = profileIdentity == null ? "" : profileIdentity;
    r.generatedUtc = Instant.now().toString();
    r.fingerprint = fingerprintOf(r);
  }

  @FunctionalInterface
  interface ShadowScan { void run() throws java.io.IOException; }

  static void guardedShadow(Result result, PoseSource source, ShadowScan scan) {
    try {
      scan.run();
    } catch(java.util.concurrent.CancellationException cancelled) {
      result.complete=false;
      result.analysisFingerprint="";
    } catch(java.io.IOException | RuntimeException failure) {
      // Preserve the completed legacy findings, never a partially built shadow.
      result.shadow=ShadowReport.failed(source,failure);
      result.analysisFingerprint="";
    }
  }

  /** Analyses a clip with the identity of the clip filled in (the usual entry point). */
  public static Result analyzeClip(final Prepared prep, final StudioClip clip, final PoseSource src, final String label, final String variant, final Config cfg, final Context ctx, final String profileIdentity,
                                   final Progress prog) {
    final Progress legacy = new Progress() {
      public boolean cancelled() { return prog.cancelled(); }
      public void update(double fraction,String text) {
        if(fraction<1) prog.update(.7*fraction,text);
      }
    };
    final Result r = analyze(prep, src, label, variant, cfg, ctx, legacy);
    r.analysisMode=src.mode();
    r.clipSha = clip.clipSha;
    r.keyframeFingerprint = clip.keyframeFingerprint;
    r.profileIdentity = profileIdentity == null ? "" : profileIdentity;
    if(r.complete) {
      r.fingerprint = fingerprintOf(r);
      guardedShadow(r,src,()->{
        prog.update(.70,"Preparing advisory measurements");
        r.shadow = ShadowReport.scan(prep,clip,src,r,prog);
        if(r.complete && r.shadow.cacheable()) {
          prog.update(.98,"Checking analysis inputs");
          r.analysisFingerprint = AnalysisFingerprint.of(prep.rig,clip,r.config,profileIdentity,ctx,src);
        }
      });
      if(prog.cancelled() || Thread.currentThread().isInterrupted()) r.complete=false;
      if(!r.complete) r.analysisFingerprint="";
      else prog.update(1,"Done");
    }
    r.generatedUtc = Instant.now().toString();
    return r;
  }
}
