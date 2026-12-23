package legend.game.submap.fieldparty;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import legend.core.gte.GsCOORDINATE2;
import legend.core.gte.ModelPart10;
import legend.game.Models;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.types.CContainer;
import legend.game.types.Model124;
import legend.game.types.TmdAnimationFile;
import legend.game.unpacker.FileData;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * Generic parameterized exporter that converts a native {@link TmdAnimationFile} (all keyframes or a single keyframe)
 * into an HD Pose Studio animation clip ({@code hd-pose-studio-clip} v1) or static pose ({@code hd-pose-studio} v1),
 * reusing {@link FieldPartyRigSkin}, {@link Models#applyKeyframe}, and {@link PoseStudioFieldPose#buildFrames}.
 */
public final class ExportFieldAnimation {
  private ExportFieldAnimation() { }

  public static void main(final String[] args) throws Exception {
    Path rigDir = null;
    String character = null;
    Path animFile = null;
    Path modelFile = null;
    Path weaponDir = null;
    Path outFile = null;
    int singleKey = -1;
    int cut = -1;
    int scene = -1;
    int slot = -1;
    int actorSlot = -1;
    float fps = 15.0f;
    boolean ground = true;
    boolean rootMotion = true;
    boolean nativeProp = false;

    for(int i = 0; i < args.length; i++) {
      final String flag = args[i];
      if(i + 1 >= args.length) {
        throw new IllegalArgumentException("Missing value for " + flag);
      }
      final String val = args[++i];
      switch(flag) {
        case "--rig" -> rigDir = Path.of(val);
        case "--character" -> character = val;
        case "--anim" -> animFile = Path.of(val);
        case "--model" -> modelFile = Path.of(val);
        case "--weapon" -> weaponDir = val.isBlank() ? null : Path.of(val);
        case "--out" -> outFile = Path.of(val);
        case "--key" -> singleKey = Integer.parseInt(val);
        case "--cut" -> cut = Integer.parseInt(val);
        case "--scene" -> scene = Integer.parseInt(val);
        case "--slot" -> slot = Integer.parseInt(val);
        case "--actor-slot" -> actorSlot = Integer.parseInt(val);
        case "--native-prop" -> nativeProp = Boolean.parseBoolean(val);
        case "--fps" -> fps = Float.parseFloat(val);
        case "--ground" -> ground = Boolean.parseBoolean(val);
        case "--root-motion" -> rootMotion = Boolean.parseBoolean(val);
        default -> throw new IllegalArgumentException("Unknown argument: " + flag);
      }
    }

    if(rigDir == null || character == null || animFile == null || outFile == null) {
      throw new IllegalArgumentException("Usage: --rig <dir> --character <name> --anim <file> --out <file> [--model <file>] [--weapon <dir>] [--key <idx>] [--fps <15.0>] [--ground <true|false>] [--root-motion <true|false>]");
    }
    if(actorSlot != -1 && (actorSlot < 0 || actorSlot > 255 || cut < 0 || scene < 0 || slot < 0 || slot > 31
      || singleKey >= 0 || modelFile == null
      || !modelFile.toAbsolutePath().normalize().getParent().equals(animFile.toAbsolutePath().normalize().getParent())
      || !modelFile.getFileName().toString().equals(Integer.toString(actorSlot * 33))
      || !animFile.getFileName().toString().equals(Integer.toString(actorSlot * 33 + slot + 1)))) {
      throw new IllegalArgumentException("Actor scope needs an animation clip with cut, scene, and the selected actor's exact model and animation bank entries");
    }

    final JsonObject bind = JsonParser.parseString(Files.readString(rigDir.resolve("bind.json"))).getAsJsonObject();
    final String sourceSha = bind.get("source_sha256").getAsString();
    final JsonArray pv = bind.getAsJsonArray("source_pivots");
    final Vector3f[] pivots = new Vector3f[pv.size()];
    for(int j = 0; j < pivots.length; j++) {
      final JsonArray v = pv.get(j).getAsJsonArray();
      pivots[j] = new Vector3f(v.get(0).getAsFloat(), v.get(1).getAsFloat(), v.get(2).getAsFloat());
    }
    final Vector3f hipsRef = readVec3(bind.getAsJsonArray("native_hips_reference"));
    final int hipsPart = bind.has("hips_part") ? bind.get("hips_part").getAsInt() : 8;

    final TrellisMeshData meshData = TrellisMeshData.read(rigDir.resolve("mesh.trls"));
    final FieldPartyRigSkin skin = new FieldPartyRigSkin(meshData.vertices(), rigDir, sourceSha);
    final byte[] animBytes = Files.readAllBytes(animFile);
    final String clipSha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(animBytes));
    final TmdAnimationFile anim = new TmdAnimationFile(new FileData(animBytes));

    String nativeModelSha = "";
    if(modelFile != null) {
      final byte[] modelBytes = Files.readAllBytes(modelFile);
      nativeModelSha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(modelBytes));
      // Validate native model container loads cleanly.
      new CContainer(character + " native model", new FileData(modelBytes));
    }
    final int partCount = Math.max(anim.modelPartCount_0c, hipsPart + 1);
    final Model124 model = new Model124(character);
    model.modelParts_00 = new ModelPart10[partCount];
    for(int i = 0; i < partCount; i++) {
      model.modelParts_00[i] = new ModelPart10();
      model.modelParts_00[i].coord2_04 = new GsCOORDINATE2();
    }

    final WeaponAttach weaponAttach = weaponDir != null ? WeaponAttach.load(weaponDir) : null;
    if(nativeProp && (weaponAttach == null || weaponAttach.nativePart < 0 || weaponAttach.nativePart >= anim.modelPartCount_0c)) {
      throw new IllegalArgumentException("Native prop export requires a rigid prop attached directly to a native part");
    }
    final int[] order = skin.jointOrder();
    final Matrix3f[] frames = PoseStudioFieldPose.buildFrames(skin, order);
    final Matrix3f nativeAxes = new Matrix3f().scaling(1, -1, -1);
    final float[] scratchVerts = new float[meshData.vertices().length];

    final int keyCount = anim.partTransforms_10.length;
    if(keyCount == 0) {
      throw new IOException("Animation has 0 keyframes: " + animFile);
    }

    if(singleKey >= 0) {
      if(singleKey >= keyCount) {
        throw new IllegalArgumentException("Key index " + singleKey + " out of range (0.." + (keyCount - 1) + ")");
      }
      final JsonObject poseObj = exportKey(
        anim, model, skin, order, frames, pivots, hipsPart, hipsRef, nativeAxes,
        scratchVerts, weaponAttach, singleKey, ground, rootMotion, nativeProp
      );
      final JsonObject doc = new JsonObject();
      doc.addProperty("version", 1);
      doc.addProperty("format", "hd-pose-studio");
      doc.addProperty("character", character);
      doc.addProperty("source_sha256", sourceSha);
      doc.addProperty("convention", "Per joint [x, y, z] degrees in the joint's bone frame (Y along the bone), Q = Rx*Ry*Rz; absolute rotation = parent * B * Q * B^T about the joint pivot. Joints not listed are at rest.");
      doc.add("joints", poseObj.get("joints"));
      doc.add("root_offset_m", poseObj.get("root_offset_m"));
      doc.add("ground", poseObj.get("ground"));
      if(poseObj.has("weapon")) {
        doc.add("weapon", poseObj.get("weapon"));
      }
      writeJson(outFile, doc);
      System.out.printf("Exported static pose: key=%d/%d clipSha=%s -> %s%n", singleKey, keyCount, clipSha, outFile);
      return;
    }

    final JsonArray keyframes = new JsonArray();
    for(int k = 0; k < keyCount; k++) {
      final JsonObject kf = new JsonObject();
      kf.addProperty("index", k);
      kf.addProperty("time_s", round4(k / fps));
      kf.add("pose", exportKey(
        anim, model, skin, order, frames, pivots, hipsPart, hipsRef, nativeAxes,
        scratchVerts, weaponAttach, k, ground, rootMotion, nativeProp
      ));
      keyframes.add(kf);
    }

    final JsonObject clip = new JsonObject();
    clip.addProperty("version", 1);
    clip.addProperty("format", "hd-pose-studio-clip");
    clip.addProperty("character", character);
    clip.addProperty("source_sha256", sourceSha);
    clip.addProperty("clip_sha256", clipSha);
    if(!nativeModelSha.isEmpty()) {
      clip.addProperty("native_model_sha256", nativeModelSha);
    }
    clip.addProperty("rig_dir", rigDir.toAbsolutePath().normalize().toString());
    if(weaponDir != null) {
      clip.addProperty("weapon_dir", weaponDir.toAbsolutePath().normalize().toString());
    }
    if(cut >= 0) {
      clip.addProperty("cut", cut);
    }
    if(scene >= 0) {
      clip.addProperty("scene", scene);
    }
    if(slot >= 0) {
      clip.addProperty("slot", slot);
    }
    if(actorSlot >= 0) {
      clip.addProperty("actor_slot", actorSlot);
    }
    clip.addProperty("native_anim_file", animFile.toString());
    if(modelFile != null) {
      clip.addProperty("native_model_file", modelFile.toString());
    }
    clip.addProperty("total_frames", anim.totalFrames_0e);
    clip.addProperty("keyframe_count", keyCount);
    clip.addProperty("fps", fps);
    clip.add("keyframes", keyframes);
    writeJson(outFile, clip);
    System.out.printf("Exported animation clip: keys=%d totalFrames=%d fps=%.2f clipSha=%s -> %s%n",
      keyCount, anim.totalFrames_0e, fps, clipSha, outFile);
  }

  private static JsonObject exportKey(
    final TmdAnimationFile anim,
    final Model124 model,
    final FieldPartyRigSkin skin,
    final int[] order,
    final Matrix3f[] frames,
    final Vector3f[] pivots,
    final int hipsPart,
    final Vector3f hipsRef,
    final Matrix3f nativeAxes,
    final float[] scratchVerts,
    final WeaponAttach weaponAttach,
    final int keyIndex,
    final boolean ground,
    final boolean rootMotion,
    final boolean nativeProp
  ) {
    model.keyframes_90 = anim.partTransforms_10;
    model.currentKeyframe_94 = keyIndex;
    model.subFrameIndex = 0;
    model.disableInterpolation_a2 = true;
    Models.applyKeyframe(model);
    skin.apply(model, scratchVerts);

    final int jointCount = skin.joints();
    final float[][] euler = new float[jointCount][3];
    final JsonObject jointsObj = new JsonObject();
    for(final int j : order) {
      final int p = skin.parentOf(j);
      final Matrix3f m = skin.jointMapping(j);
      final Matrix3f local = p < 0 ? new Matrix3f(nativeAxes).mul(m) : skin.jointMapping(p).transpose().mul(m);
      final Matrix3f q = new Matrix3f(frames[j]).transpose().mul(local).mul(frames[j]);
      euler[j] = eulerAngles(q);
      if(euler[j][0] != 0 || euler[j][1] != 0 || euler[j][2] != 0) {
        final JsonArray arr = new JsonArray();
        arr.add(round2(euler[j][0]));
        arr.add(round2(euler[j][1]));
        arr.add(round2(euler[j][2]));
        jointsObj.add(skin.jointName(j), arr);
      }
    }

    final float[] rootOffset = new float[3];
    if(rootMotion && hipsPart < model.modelParts_00.length) {
      final Vector3f delta = new Vector3f(model.modelParts_00[hipsPart].coord2_04.coord.transfer).sub(hipsRef);
      final float invScale = 1f / skin.scale();
      rootOffset[0] = delta.x * invScale;
      rootOffset[1] = -delta.y * invScale;
      rootOffset[2] = -delta.z * invScale;
    }

    final JsonObject pose = new JsonObject();
    pose.add("joints", jointsObj);
    final JsonArray rootArr = new JsonArray();
    rootArr.add(round4(rootOffset[0]));
    rootArr.add(round4(rootOffset[1]));
    rootArr.add(round4(rootOffset[2]));
    pose.add("root_offset_m", rootArr);
    pose.addProperty("ground", ground);

    if(nativeProp) {
      final var part = model.modelParts_00[weaponAttach.nativePart].coord2_04.coord;
      final var position = nativeAxes.transform(new Vector3f(part.transfer).sub(skin.studioSceneOrigin())).div(skin.scale());
      final var rotation = new Matrix3f(nativeAxes).mul(part).mul(nativeAxes);
      pose.add("weapon", weaponPose(position, eulerAngles(rotation)));
    } else if(weaponAttach != null) {
      final Matrix3f[] sRot = new Matrix3f[jointCount];
      final Vector3f[] sPos = new Vector3f[jointCount];
      for(final int j : order) {
        final int p = skin.parentOf(j);
        final Matrix3f b = frames[j];
        final Matrix3f q = PoseStudioFieldPose.eulerMatrix(euler[j][0], euler[j][1], euler[j][2]);
        final Matrix3f local = new Matrix3f(b).mul(q).mul(new Matrix3f(b).transpose());
        sRot[j] = p < 0 ? local : new Matrix3f(sRot[p]).mul(local);
        if(p < 0) {
          sPos[j] = new Vector3f(pivots[j]);
        } else {
          final Vector3f d = new Vector3f(pivots[j]).sub(pivots[p]);
          sRot[p].transform(d);
          sPos[j] = new Vector3f(sPos[p]).add(d);
        }
      }
      final int h1 = skin.jointIndex(weaponAttach.handJoint);
      if(h1 >= 0) {
        final Vector3f p1 = handTarget(sRot, sPos, pivots, h1, weaponAttach.handPoint);
        final int h2 = weaponAttach.handJoint2 != null ? skin.jointIndex(weaponAttach.handJoint2) : -1;
        final float[] wEuler;
        if(h2 >= 0 && weaponAttach.hasHand2Point) {
          final Vector3f p2 = handTarget(sRot, sPos, pivots, h2, weaponAttach.handPoint2);
          final Vector3f dir = new Vector3f(p1).sub(p2);
          if(dir.lengthSquared() > 1e-8f) {
            final Quaternionf q = new Quaternionf().rotationTo(new Vector3f(1, 0, 0), dir.normalize());
            wEuler = eulerAngles(new Matrix3f().set(q));
          } else {
            wEuler = eulerAngles(sRot[h1]);
          }
        } else {
          wEuler = eulerAngles(sRot[h1]);
        }
        pose.add("weapon", weaponPose(p1, wEuler));
      }
    }
    return pose;
  }

  private static JsonObject weaponPose(final Vector3f position, final float[] euler) {
    final JsonObject weapon = new JsonObject();
    final JsonArray angles = new JsonArray();
    final JsonArray translation = new JsonArray();
    for(final float angle : euler) angles.add(round2(angle));
    translation.add(round4(position.x));
    translation.add(round4(position.y));
    translation.add(round4(position.z));
    weapon.add("euler", angles);
    weapon.add("pos_m", translation);
    weapon.addProperty("visible", true);
    return weapon;
  }

  private static Vector3f handTarget(final Matrix3f[] rot, final Vector3f[] pos, final Vector3f[] pivots, final int j, final Vector3f localPt) {
    final Vector3f off = localPt.lengthSquared() == 0f
      ? new Vector3f()
      : rot[j].transform(new Vector3f(localPt).sub(pivots[j]));
    return new Vector3f(pos[j]).add(off);
  }

  /** Inverse of {@code eulerMatrix}: Q = Rx * Ry * Rz. */
  private static float[] eulerAngles(final Matrix3f q) {
    final double r02 = q.get(2, 0);
    final double r12 = q.get(2, 1);
    final double r22 = q.get(2, 2);
    final double r01 = q.get(1, 0);
    final double r00 = q.get(0, 0);
    final double y = Math.asin(Math.max(-1, Math.min(1, r02)));
    final double x;
    final double z;
    if(Math.abs(r02) < 0.999999) {
      x = Math.atan2(-r12, r22);
      z = Math.atan2(-r01, r00);
    } else {
      x = Math.atan2(q.get(1, 2), q.get(1, 1));
      z = 0;
    }
    return new float[] {(float)Math.toDegrees(x), (float)Math.toDegrees(y), (float)Math.toDegrees(z)};
  }

  private static Vector3f readVec3(final JsonArray a) {
    if(a == null || a.size() < 3) {
      return new Vector3f();
    }
    return new Vector3f(a.get(0).getAsFloat(), a.get(1).getAsFloat(), a.get(2).getAsFloat());
  }

  private static float round2(final float v) {
    return Math.round(v * 100f) / 100f;
  }

  private static float round4(final float v) {
    return Math.round(v * 10000f) / 10000f;
  }

  private static void writeJson(final Path target, final JsonObject doc) throws IOException {
    final Path abs = target.toAbsolutePath();
    if(abs.getParent() != null) {
      Files.createDirectories(abs.getParent());
    }
    Files.writeString(abs, new GsonBuilder().setPrettyPrinting().create().toJson(doc), StandardCharsets.UTF_8);
  }

  private record WeaponAttach(String handJoint, Vector3f handPoint, String handJoint2, Vector3f handPoint2, boolean hasHand2Point, int nativePart) {
    static WeaponAttach load(final Path weaponDir) throws IOException {
      final Path p = weaponDir.resolve("attach.json");
      if(!Files.exists(p)) {
        return new WeaponAttach("RightHand", new Vector3f(), null, new Vector3f(), false, -1);
      }
      final JsonObject a = JsonParser.parseString(Files.readString(p)).getAsJsonObject();
      final String hj = a.has("hand_joint") ? a.get("hand_joint").getAsString() : "RightHand";
      final Vector3f hp = a.has("hand_joint_point") ? readVec3(a.getAsJsonArray("hand_joint_point")) : new Vector3f();
      final String hj2 = a.has("hand_joint_2") && a.get("hand_joint_2").isJsonPrimitive() ? a.get("hand_joint_2").getAsString() : null;
      final boolean has2 = a.has("hand_joint_2_point") && a.get("hand_joint_2_point").isJsonArray();
      final Vector3f hp2 = has2 ? readVec3(a.getAsJsonArray("hand_joint_2_point")) : new Vector3f();
      final int part = a.has("native_part") && !a.has("mode") && !a.has("hand_part")
        && !a.has("front_offset") && !a.has("pose") ? a.get("native_part").getAsInt() : -1;
      return new WeaponAttach(hj, hp, hj2, hp2, has2, part);
    }
  }
}
