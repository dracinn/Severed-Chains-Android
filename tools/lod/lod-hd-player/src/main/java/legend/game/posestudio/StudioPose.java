package legend.game.posestudio;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** A pose of a {@link StudioRig}: Euler angles (degrees, bone frame, Q = Rx*Ry*Rz) per joint. All zero = rest pose. */
public final class StudioPose {
  public static final int VERSION = 1;

  public final float[][] euler;
  /** Pelvis translation in metres (x, y, z) on top of the rest pose. Y is ignored while {@link #ground} is on. */
  public float[] rootOffset = new float[3];
  /** Keep the lowest point of the model on the rest-pose floor (so a kneeling or sitting pose touches the ground without hand-tuning the pelvis height). */
  public boolean ground = true;
  /** Optional weapon prop Euler angles (degrees, Q = Rx*Ry*Rz) and position (metres) in the rig's source frame. */
  public float[] weaponEuler = new float[3];
  public float[] weaponPos = new float[3];
  public boolean weaponVisible = true;

  public StudioPose(final int joints) {
    this.euler = new float[joints][3];
  }

  public StudioPose copy() {
    final StudioPose p = new StudioPose(this.euler.length);
    p.set(this);
    return p;
  }

  public void set(final StudioPose other) {
    for(int j = 0; j < this.euler.length; j++) {
      this.euler[j] = other.euler[j].clone();
    }
    this.rootOffset = other.rootOffset.clone();
    this.ground = other.ground;
    this.weaponEuler = other.weaponEuler.clone();
    this.weaponPos = other.weaponPos.clone();
    this.weaponVisible = other.weaponVisible;
  }

  public boolean isRest() {
    for(final float[] e : this.euler) {
      if(e[0] != 0 || e[1] != 0 || e[2] != 0) {
        return false;
      }
    }
    return this.rootOffset[0] == 0 && this.rootOffset[1] == 0 && this.rootOffset[2] == 0
      && this.weaponEuler[0] == 0 && this.weaponEuler[1] == 0 && this.weaponEuler[2] == 0
      && this.weaponPos[0] == 0 && this.weaponPos[1] == 0 && this.weaponPos[2] == 0;
  }

  public JsonObject toJson(final StudioRig rig) {
    final JsonObject o = new JsonObject();
    o.addProperty("version", VERSION);
    o.addProperty("format", "hd-pose-studio");
    o.addProperty("character", rig.character);
    o.addProperty("source_sha256", rig.sourceSha);
    o.addProperty("convention", "Per joint [x, y, z] degrees in the joint's bone frame (Y along the bone), Q = Rx*Ry*Rz; absolute rotation = parent * B * Q * B^T about the joint pivot. Joints not listed are at rest.");
    this.writePoseFields(rig, o);
    return o;
  }

  /** Writes joints, root_offset_m, ground, and weapon fields into {@code o}. */
  public void writePoseFields(final StudioRig rig, final JsonObject o) {
    final JsonObject joints = new JsonObject();
    for(int j = 0; j < this.euler.length; j++) {
      final float[] e = this.euler[j];
      if(e[0] != 0 || e[1] != 0 || e[2] != 0) {
        final JsonArray a = new JsonArray();
        a.add(round(e[0]));
        a.add(round(e[1]));
        a.add(round(e[2]));
        joints.add(rig.names[j], a);
      }
    }
    o.add("joints", joints);
    final JsonArray root = new JsonArray();
    // Phase 8.1F.4: metres to 0.1 mm (was 0.01 m, which capped editor-to-engine root parity at about 5 mm per axis and quantized an embedded production baseline root)
    root.add(Math.round(this.rootOffset[0] * 10000f) / 10000f);
    root.add(Math.round(this.rootOffset[1] * 10000f) / 10000f);
    root.add(Math.round(this.rootOffset[2] * 10000f) / 10000f);
    o.add("root_offset_m", root);
    o.addProperty("ground", this.ground);
    if(this.weaponEuler[0] != 0 || this.weaponEuler[1] != 0 || this.weaponEuler[2] != 0 || this.weaponPos[0] != 0 || this.weaponPos[1] != 0 || this.weaponPos[2] != 0 || !this.weaponVisible) {
      final JsonObject w = new JsonObject();
      final JsonArray we = new JsonArray();
      final JsonArray wp = new JsonArray();
      for(int k = 0; k < 3; k++) {
        we.add(round(this.weaponEuler[k]));
        wp.add(Math.round(this.weaponPos[k] * 10000f) / 10000f);
      }
      w.add("euler", we);
      w.add("pos_m", wp);
      w.addProperty("visible", this.weaponVisible);
      o.add("weapon", w);
    }
  }

  private static float round(final float v) {
    return Math.round(v * 100f) / 100f;
  }

  /** Reads a pose; joints that the rig does not have are an error (a pose for another character must not load silently). */
  public static StudioPose parse(final StudioRig rig, final String text) {
    final JsonObject o = JsonParser.parseString(text).getAsJsonObject();
    if(o.get("version").getAsInt() != VERSION || !"hd-pose-studio".equals(o.get("format").getAsString())) {
      throw new IllegalArgumentException("Not a LOD Character Studio file");
    }
    if(!rig.sourceSha.equals(o.get("source_sha256").getAsString())) {
      throw new IllegalArgumentException("The pose was made for a different model (source hash differs)");
    }
    return parsePoseFields(rig, o);
  }

  /** Parses joints, root_offset_m, ground, and weapon from a pose object. */
  public static StudioPose parsePoseFields(final StudioRig rig, final JsonObject o) {
    final StudioPose pose = new StudioPose(rig.jointCount);
    for(final var entry : o.getAsJsonObject("joints").entrySet()) {
      final int j = rig.indexOf(entry.getKey());
      if(j < 0) {
        throw new IllegalArgumentException("Unknown joint " + entry.getKey());
      }
      final JsonArray a = entry.getValue().getAsJsonArray();
      for(int k = 0; k < 3; k++) {
        final float v = a.get(k).getAsFloat();
        if(!Float.isFinite(v) || Math.abs(v) > 180.001f) {
          throw new IllegalArgumentException("Angle out of range on " + entry.getKey());
        }
        pose.euler[j][k] = v;
      }
    }
    if(o.has("root_offset_m")) {
      final JsonArray a = o.getAsJsonArray("root_offset_m");
      for(int k = 0; k < 3; k++) {
        final float v = a.get(k).getAsFloat();
        if(!Float.isFinite(v) || Math.abs(v) > 5f) {
          throw new IllegalArgumentException("root_offset_m out of range");
        }
        pose.rootOffset[k] = v;
      }
    }
    pose.ground = !o.has("ground") || o.get("ground").getAsBoolean();
    if(o.has("weapon")) {
      final JsonObject w = o.getAsJsonObject("weapon");
      if(w.has("euler")) {
        final JsonArray we = w.getAsJsonArray("euler");
        for(int k = 0; k < 3; k++) {
          pose.weaponEuler[k] = we.get(k).getAsFloat();
        }
      }
      if(w.has("pos_m")) {
        final JsonArray wp = w.getAsJsonArray("pos_m");
        for(int k = 0; k < 3; k++) {
          pose.weaponPos[k] = wp.get(k).getAsFloat();
        }
      }
      pose.weaponVisible = !w.has("visible") || w.get("visible").getAsBoolean();
    }
    return pose;
  }

  /** Atomic write: temp file, then move, so a reader (the game, later) never sees half a file. */
  public void write(final StudioRig rig, final Path target) throws IOException {
    Files.createDirectories(target.toAbsolutePath().getParent());
    final Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
    Files.writeString(tmp, new GsonBuilder().setPrettyPrinting().create().toJson(this.toJson(rig)), StandardCharsets.UTF_8);
    try {
      Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch(final IOException e) {
      Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }
}
