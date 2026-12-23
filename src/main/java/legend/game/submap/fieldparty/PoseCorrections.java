package legend.game.submap.fieldparty;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Live, additive pose and weapon corrections for an HD field character, read from a JSON file that the HD Pose Editor (or a text editor)
 * rewrites while the game runs. Opt-in: -Dfieldparty.poseCorrections=&lt;file&gt;; without the property nothing here is active.
 * Keyed to a binding identity (spec name + native sha) and native animation identities (the object's native animation index list); an
 * optional "frameRanges" array is accepted and reserved for later (not interpreted yet). An invalid or unreadable file keeps the last valid settings.
 * Angles are degrees added on top of the native-driven pose; they never replace the native animation.
 */
public final class PoseCorrections {
  private static final Logger LOGGER = LogManager.getLogger(PoseCorrections.class);
  public static final int VERSION = 1;

  /** Per arm corrections: shoulder abduction (toward the outside of the body), flexion (toward the front), rotation (about the upper arm), elbow flexion, wrist rotation (about the forearm) and flexion. */
  public record Arm(float abduction, float flexion, float rotation, float elbowFlexion, float wristRotation, float wristFlexion) {
    public static final Arm ZERO = new Arm(0, 0, 0, 0, 0, 0);
    public boolean isZero() { return this.equals(ZERO); }
  }

  /** lockAfter = once a listed (reference) animation has been shown, keep the arm corrections on for later animations and lock the weapon rigidly to the right hand with the relative transform recorded in the reference animation. */
  /** slide = replace the checkpoint attachment by a grip solve that puts the shaft point at gripFraction (from the butt) on the gripping palm; pitch/yaw/roll rotate the weapon about the palm. */
  public record Weapon(boolean slide, float gripFraction, float pitch, float yaw, float roll, boolean lockAfter) {
    public static final Weapon NONE = new Weapon(false, 0.2f, 0, 0, 0, false);
  }

  public record Snapshot(boolean enabled, String spec, String nativeSha, int[] animations, String pose, Arm left, Arm right, Weapon weapon) {
    public boolean identity(final String spec, final String nativeSha) {
      return this.enabled && this.spec.equals(spec) && this.nativeSha.equals(nativeSha);
    }

    public boolean matches(final String spec, final String nativeSha, final int animation) {
      if(!this.identity(spec, nativeSha)) {
        return false;
      }
      for(final int a : this.animations) {
        if(a == animation) {
          return true;
        }
      }
      return false;
    }

    public JsonObject toJson() {
      final JsonObject o = new JsonObject();
      o.addProperty("version", VERSION);
      o.addProperty("enabled", this.enabled);
      o.addProperty("spec", this.spec);
      o.addProperty("nativeSha", this.nativeSha);
      o.addProperty("pose", this.pose);
      final JsonArray anims = new JsonArray();
      for(final int a : this.animations) {
        anims.add(a);
      }
      o.add("animations", anims);
      o.add("frameRanges", com.google.gson.JsonNull.INSTANCE); // reserved for frame-specific corrections
      o.add("left", armJson(this.left));
      o.add("right", armJson(this.right));
      final JsonObject w = new JsonObject();
      w.addProperty("slide", this.weapon.slide);
      w.addProperty("gripFraction", this.weapon.gripFraction);
      w.addProperty("pitch", this.weapon.pitch);
      w.addProperty("yaw", this.weapon.yaw);
      w.addProperty("roll", this.weapon.roll);
      w.addProperty("lockAfter", this.weapon.lockAfter);
      o.add("weapon", w);
      return o;
    }
  }

  private static JsonObject armJson(final Arm a) {
    final JsonObject o = new JsonObject();
    final JsonObject s = new JsonObject();
    s.addProperty("abduction", a.abduction); s.addProperty("flexion", a.flexion); s.addProperty("rotation", a.rotation);
    final JsonObject e = new JsonObject();
    e.addProperty("flexion", a.elbowFlexion);
    final JsonObject w = new JsonObject();
    w.addProperty("rotation", a.wristRotation); w.addProperty("flexion", a.wristFlexion);
    o.add("shoulder", s); o.add("elbow", e); o.add("wrist", w);
    return o;
  }

  // Live feedback for the editor panel (written by the prop each frame while the feature is on).
  public static volatile int liveAnimation = -1;
  public static volatile String liveSpec = "";
  public static volatile boolean liveLowered;

  private static java.util.List<Snapshot> accepted;

  /** True when any correction source is configured: the live editor file and/or the accepted-corrections folder. */
  public static boolean active() {
    return path() != null || System.getProperty("fieldparty.poseCorrectionsAccepted") != null;
  }

  /**
   * The correction that applies to a binding and native animation: the live editor settings win when they match (so Reset all in the editor really resets),
   * otherwise the user-approved files in -Dfieldparty.poseCorrectionsAccepted=&lt;folder&gt; (every *.json, same format; loaded once). Null when nothing matches.
   */
  public static synchronized Snapshot find(final String spec, final String nativeSha, final int animation) {
    final Snapshot live = current();
    if(live != null && live.matches(spec, nativeSha, animation)) {
      return live;
    }
    if(accepted == null) {
      accepted = new java.util.ArrayList<>();
      final String dir = System.getProperty("fieldparty.poseCorrectionsAccepted");
      if(dir != null) {
        try(java.util.stream.Stream<Path> files = Files.list(Path.of(dir))) {
          for(final Path f : files.filter(x -> x.getFileName().toString().endsWith(".json")).sorted().toList()) {
            try {
              accepted.add(parse(Files.readString(f, StandardCharsets.UTF_8)));
            } catch(final Exception e) {
              LOGGER.warn("Accepted pose corrections file {} ignored: {}", f.getFileName(), e.toString());
            }
          }
        } catch(final Exception e) {
          LOGGER.warn("Accepted pose corrections folder unreadable: {}", e.toString());
        }
      }
    }
    for(final Snapshot s : accepted) {
      if(s.matches(spec, nativeSha, animation)) {
        return s;
      }
    }
    return null;
  }

  private static Snapshot last;
  private static long lastModified = -1, lastLength = -1, nextPoll;

  public static Path path() {
    final String p = System.getProperty("fieldparty.poseCorrections");
    return p == null ? null : Path.of(p);
  }

  /** The last valid snapshot (polls the file at most five times a second); null when the feature is off or no valid file has ever been read. */
  public static synchronized Snapshot current() {
    final Path p = path();
    if(p == null) {
      return null;
    }
    final long now = System.nanoTime();
    if(now < nextPoll) {
      return last;
    }
    nextPoll = now + 200_000_000L;
    try {
      if(!Files.exists(p)) {
        return last;
      }
      final long modified = Files.getLastModifiedTime(p).toMillis();
      final long length = Files.size(p);
      if(modified == lastModified && length == lastLength) {
        return last;
      }
      lastModified = modified;
      lastLength = length;
      try {
        last = parse(Files.readString(p, StandardCharsets.UTF_8));
      } catch(final Exception e) {
        LOGGER.warn("Pose corrections file invalid; keeping the last valid settings: {}", e.toString());
      }
    } catch(final Exception e) {
      LOGGER.warn("Pose corrections file unreadable; keeping the last valid settings: {}", e.toString());
    }
    return last;
  }

  public static Snapshot parse(final String text) {
    final JsonObject o = JsonParser.parseString(text).getAsJsonObject();
    if(o.get("version").getAsInt() != VERSION) {
      throw new IllegalArgumentException("version");
    }
    final boolean enabled = !o.has("enabled") || o.get("enabled").getAsBoolean();
    final String spec = o.get("spec").getAsString();
    final String sha = o.get("nativeSha").getAsString();
    final JsonArray a = o.getAsJsonArray("animations");
    final int[] animations = new int[a.size()];
    for(int i = 0; i < animations.length; i++) {
      animations[i] = a.get(i).getAsInt();
    }
    final String pose = o.has("pose") ? o.get("pose").getAsString() : "";
    final Arm left = parseArm(o.getAsJsonObject("left"));
    final Arm right = parseArm(o.getAsJsonObject("right"));
    Weapon weapon = Weapon.NONE;
    if(o.has("weapon") && o.get("weapon").isJsonObject()) {
      final JsonObject w = o.getAsJsonObject("weapon");
      final float grip = num(w, "gripFraction", 0, 1);
      weapon = new Weapon(w.has("slide") && w.get("slide").getAsBoolean(), grip, num(w, "pitch", -180, 180), num(w, "yaw", -180, 180), num(w, "roll", -180, 180), w.has("lockAfter") && w.get("lockAfter").getAsBoolean());
    }
    return new Snapshot(enabled, spec, sha, animations, pose, left, right, weapon);
  }

  private static Arm parseArm(final JsonObject o) {
    final JsonObject s = o.getAsJsonObject("shoulder"), e = o.getAsJsonObject("elbow"), w = o.getAsJsonObject("wrist");
    return new Arm(num(s, "abduction", -180, 180), num(s, "flexion", -180, 180), num(s, "rotation", -180, 180), num(e, "flexion", -180, 180), num(w, "rotation", -180, 180), num(w, "flexion", -180, 180));
  }

  private static float num(final JsonObject o, final String key, final float min, final float max) {
    final float v = o.get(key).getAsFloat();
    if(!Float.isFinite(v) || v < min || v > max) {
      throw new IllegalArgumentException(key + " out of range");
    }
    return v;
  }

  /** Atomic write (temp file in the same folder, then move) so the game never reads a half-written file. */
  public static void write(final Path target, final Snapshot snapshot) throws java.io.IOException {
    Files.createDirectories(target.toAbsolutePath().getParent());
    final Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
    Files.writeString(tmp, new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(snapshot.toJson()), StandardCharsets.UTF_8);
    // On Windows the replace can fail while the game is reading the target at that instant: retry briefly, then fall back to a plain replace.
    java.io.IOException failure = null;
    for(int attempt = 0; attempt < 20; attempt++) {
      try {
        Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        return;
      } catch(final java.nio.file.AtomicMoveNotSupportedException e) {
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        return;
      } catch(final java.io.IOException e) {
        failure = e;
        try {
          Thread.sleep(25);
        } catch(final InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          break;
        }
      }
    }
    try {
      Files.copy(tmp, target, StandardCopyOption.REPLACE_EXISTING);
      Files.deleteIfExists(tmp);
    } catch(final java.io.IOException e) {
      throw failure != null ? failure : e;
    }
  }
}
