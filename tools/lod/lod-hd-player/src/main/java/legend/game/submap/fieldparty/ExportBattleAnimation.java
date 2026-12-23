package legend.game.submap.fieldparty;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import legend.core.gte.GsCOORDINATE2;
import legend.core.gte.ModelPart10;
import legend.game.Models;
import legend.game.combat.hd.BattleCalibrationFingerprint;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.types.CContainer;
import legend.game.types.Model124;
import legend.game.types.TmdAnimationFile;
import legend.game.unpacker.FileData;
import legend.game.unpacker.Unpacker;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

/**
 * Generic parameterized exporter that converts a native battle {@link TmdAnimationFile} (raw or BPE-compressed)
 * into an HD Pose Studio battle animation clip ({@code hd-pose-studio-clip} v1, {@code domain: "battle"})
 * for both v3 ({@link FieldPartyRigSkin}) and v2 ({@code DartFieldSkin}) battle rigs.
 */
public final class ExportBattleAnimation {
  private static final int BPE_MAGIC = 0x1a45_5042;
  private static final String[] DART_V2_NAMES = {
    "LeftForeArm", "RightForeArm", "Spine", "LeftFoot", "RightFoot",
    "LeftHand", "RightHand", "Head", "Hips", "LeftLeg",
    "RightLeg", "LeftArm", "RightArm", "LeftUpLeg", "RightUpLeg"
  };
  private static final int[] DART_V2_PARENTS = {
    11, 12, 8, 9, 10,
    0, 1, 2, -1, 13,
    14, 2, 2, 8, 8
  };

  private ExportBattleAnimation() { }

  public static void main(final String[] args) throws Exception {
    Path rigDir = null;
    String character = null;
    Path animFile = null;
    Path modelFile = null;
    Path weaponDir = null;
    Path outFile = null;
    String clipType = "";
    String additionId = "";
    String drgnDir = "";
    int slot = -1;
    int keyIndexOnly = -1;
    float fps = 15.0f;
    boolean ground = false;
    boolean rootMotion = true;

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
        case "--model" -> modelFile = val.isBlank() ? null : Path.of(val);
        case "--weapon" -> weaponDir = val.isBlank() ? null : Path.of(val);
        case "--out" -> outFile = Path.of(val);
        case "--clip-type" -> clipType = val;
        case "--addition" -> additionId = val;
        case "--drgn-dir" -> drgnDir = val;
        case "--slot" -> slot = Integer.parseInt(val);
        case "--key" -> keyIndexOnly = Integer.parseInt(val);
        case "--fps" -> fps = Float.parseFloat(val);
        case "--ground" -> ground = Boolean.parseBoolean(val);
        case "--root-motion" -> rootMotion = Boolean.parseBoolean(val);
        default -> throw new IllegalArgumentException("Unknown argument: " + flag);
      }
    }

    if(rigDir == null || character == null || animFile == null || outFile == null) {
      throw new IllegalArgumentException("Usage: --rig <dir> --character <name> --anim <file> --out <file> [--model <file>] [--weapon <dir>] [--clip-type <type>] [--addition <id>] [--drgn-dir <dir>] [--slot <idx>] [--key <idx>] [--fps <15.0>] [--ground <false|true>] [--root-motion <true|false>]");
    }

    final JsonObject bind = JsonParser.parseString(Files.readString(rigDir.resolve("bind.json"))).getAsJsonObject();
    final int version = bind.get("version").getAsInt();
    final String sourceSha = bind.get("source_sha256").getAsString();

    final byte[] rawAnimBytes = Files.readAllBytes(animFile);
    final String clipSha = sha256(rawAnimBytes);
    FileData fd = new FileData(rawAnimBytes);
    final boolean wasBpe = rawAnimBytes.length >= 8 && fd.readInt(0x4) == BPE_MAGIC;
    if(wasBpe) {
      fd = new FileData(Unpacker.decompress(fd));
    }
    final TmdAnimationFile anim = new TmdAnimationFile(fd);
    final int keyCount = anim.partTransforms_10.length;
    if(keyCount == 0) {
      throw new IOException("Animation has 0 keyframes: " + animFile);
    }

    String nativeModelSha = "";
    if(modelFile != null) {
      final byte[] modelBytes = Files.readAllBytes(modelFile);
      nativeModelSha = sha256(modelBytes);
      new CContainer(character + " native battle model", new FileData(modelBytes));
    }

    final WeaponAttach weaponAttach = weaponDir != null ? WeaponAttach.load(weaponDir) : null;
    final JsonArray keyframes = new JsonArray();
    final String calibrationFingerprint;
    if(version == 3) {
      calibrationFingerprint = exportV3(rigDir, character, bind, sourceSha, anim, weaponAttach, keyIndexOnly, fps, ground, rootMotion, keyframes);
    } else if(version == 2) {
      exportV2(rigDir, character, bind, anim, weaponAttach, keyIndexOnly, fps, ground, rootMotion, keyframes);
      calibrationFingerprint = "";
    } else {
      throw new IOException("Unsupported bind.json version: " + version);
    }

    if(keyIndexOnly >= 0) {
      final JsonObject doc = new JsonObject();
      doc.addProperty("version", 1);
      doc.addProperty("format", "hd-pose-studio");
      doc.addProperty("domain", "battle");
      doc.addProperty("character", character);
      doc.addProperty("source_sha256", sourceSha);
      final JsonObject pose = keyframes.get(0).getAsJsonObject().getAsJsonObject("pose");
      doc.add("joints", pose.get("joints"));
      doc.add("root_offset_m", pose.get("root_offset_m"));
      doc.add("ground", pose.get("ground"));
      if(pose.has("weapon")) {
        doc.add("weapon", pose.get("weapon"));
      }
      writeJson(outFile, doc);
      System.out.printf("Exported battle static pose: key=%d/%d bpe=%s clipSha=%s -> %s%n", keyIndexOnly, keyCount, wasBpe, clipSha, outFile);
      return;
    }

    final JsonObject clip = new JsonObject();
    clip.addProperty("version", 1);
    clip.addProperty("format", "hd-pose-studio-clip");
    clip.addProperty("domain", "battle");
    clip.addProperty("character", character);
    clip.addProperty("source_sha256", sourceSha);
    clip.addProperty("clip_sha256", clipSha);
    clip.addProperty("keyframe_fingerprint", BattleAnimationCorrection.fingerprint(anim.partTransforms_10));
    if(!calibrationFingerprint.isEmpty()) {
      clip.addProperty(BattleCalibrationFingerprint.KEY, calibrationFingerprint);
    }
    if(!nativeModelSha.isEmpty()) {
      clip.addProperty("native_model_sha256", nativeModelSha);
    }
    clip.addProperty("rig_dir", rigDir.toAbsolutePath().normalize().toString());
    if(weaponDir != null) {
      clip.addProperty("weapon_dir", weaponDir.toAbsolutePath().normalize().toString());
    }
    if(!clipType.isBlank()) {
      clip.addProperty("battle_clip_type", clipType);
    }
    if(!additionId.isBlank()) {
      clip.addProperty("addition_id", additionId);
    }
    if(!drgnDir.isBlank()) {
      clip.addProperty("drgn_dir", drgnDir);
    }
    if(slot >= 0) {
      clip.addProperty("battle_slot", slot);
    }
    clip.addProperty("native_anim_file", animFile.toString());
    if(modelFile != null) {
      clip.addProperty("native_model_file", modelFile.toString());
    }
    clip.addProperty("bpe_compressed", wasBpe);
    clip.addProperty("total_frames", anim.totalFrames_0e);
    clip.addProperty("keyframe_count", keyCount);
    clip.addProperty("fps", fps);
    clip.add("keyframes", keyframes);
    writeJson(outFile, clip);
    System.out.printf("Exported battle animation clip: char=%s keys=%d totalFrames=%d bpe=%s fps=%.2f clipSha=%s -> %s%n",
      character, keyCount, anim.totalFrames_0e, wasBpe, fps, clipSha, outFile);
  }

  private static String exportV3(
    final Path rigDir,
    final String character,
    final JsonObject bind,
    final String sourceSha,
    final TmdAnimationFile anim,
    final WeaponAttach weaponAttach,
    final int keyIndexOnly,
    final float fps,
    final boolean ground,
    final boolean rootMotion,
    final JsonArray keyframes
  ) throws IOException {
    final JsonArray pv = bind.getAsJsonArray("source_pivots");
    final Vector3f[] pivots = new Vector3f[pv.size()];
    for(int j = 0; j < pivots.length; j++) {
      pivots[j] = readVec3(pv.get(j).getAsJsonArray());
    }
    final Vector3f hipsRef = readVec3(bind.getAsJsonArray("native_hips_reference"));
    final int hipsPart = bind.has("hips_part") ? bind.get("hips_part").getAsInt() : 8;
    final byte[] mesh = Files.readAllBytes(rigDir.resolve("mesh.trls"));
    final TrellisMeshData meshData = TrellisMeshData.decode(mesh);
    final FieldPartyRigSkin skin = new FieldPartyRigSkin(meshData.vertices(), rigDir, sourceSha, BattleCalibrationFingerprint.sha256(mesh));
    final int partCount = Math.max(anim.modelPartCount_0c, hipsPart + 1);
    final Model124 model = newModel(character, partCount);
    final int[] order = skin.jointOrder();
    final Matrix3f[] frames = PoseStudioFieldPose.buildFrames(skin, order);
    final Matrix3f nativeAxes = new Matrix3f().scaling(1, -1, -1);
    final float[] scratchVerts = new float[meshData.vertices().length];

    final int start = keyIndexOnly >= 0 ? keyIndexOnly : 0;
    final int end = keyIndexOnly >= 0 ? keyIndexOnly + 1 : anim.partTransforms_10.length;
    for(int k = start; k < end; k++) {
      model.keyframes_90 = anim.partTransforms_10;
      model.currentKeyframe_94 = k;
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
        addJointEuler(jointsObj, skin.jointName(j), euler[j]);
      }

      final float[] rootOffset = new float[3];
      if(rootMotion && hipsPart < model.modelParts_00.length) {
        final Vector3f delta = new Vector3f(model.modelParts_00[hipsPart].coord2_04.coord.transfer).sub(hipsRef);
        final float invScale = 1f / skin.scale();
        rootOffset[0] = delta.x * invScale;
        rootOffset[1] = -delta.y * invScale;
        rootOffset[2] = -delta.z * invScale;
      }

      final JsonObject pose = buildPoseObject(jointsObj, rootOffset, ground);
      if(weaponAttach != null) {
        final Matrix3f[] sRot = new Matrix3f[jointCount];
        final Vector3f[] sPos = new Vector3f[jointCount];
        computeStudioKinematics(order, skin::parentOf, frames, pivots, euler, sRot, sPos);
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
          pose.add("weapon", buildWeaponObject(wEuler, p1));
        }
      }
      keyframes.add(wrapKeyframe(k, fps, pose));
    }
    return skin.calibrationFingerprint();
  }

  private static void exportV2(
    final Path rigDir,
    final String character,
    final JsonObject bind,
    final TmdAnimationFile anim,
    final WeaponAttach weaponAttach,
    final int keyIndexOnly,
    final float fps,
    final boolean ground,
    final boolean rootMotion,
    final JsonArray keyframes
  ) throws IOException {
    final int nativeParts = bind.get("native_parts").getAsInt();
    final float scale = bind.get("scale").getAsFloat();
    final float invScale = 1f / scale;
    final int[] drivers = new int[15];
    final Vector3f[] pivots = new Vector3f[15];
    final Vector3f[] offsets = new Vector3f[15];
    final Matrix3f[] base = new Matrix3f[15];
    final int[] childPart = new int[15];
    final int[] childRole = new int[15];
    final Vector3f[] endpoints = new Vector3f[15];
    Arrays.fill(childPart, -1);
    Arrays.fill(childRole, -1);

    for(int r = 0; r < 15; r++) {
      drivers[r] = bind.has("native_drivers") ? bind.getAsJsonArray("native_drivers").get(r).getAsInt() : r;
      pivots[r] = readVec3(bind.getAsJsonArray("source_pivots").get(r).getAsJsonArray());
      offsets[r] = bind.has("native_local_offsets") ? readVec3(bind.getAsJsonArray("native_local_offsets").get(r).getAsJsonArray()) : new Vector3f();
      base[r] = new Matrix3f();
      final JsonArray rows = bind.getAsJsonArray("source_to_part_linears").get(r).getAsJsonArray();
      for(int row = 0; row < 3; row++) {
        for(int col = 0; col < 3; col++) {
          base[r].set(col, row, rows.get(row).getAsJsonArray().get(col).getAsFloat());
        }
      }
    }
    for(final var el : bind.getAsJsonArray("endpoint_constraints")) {
      final JsonObject item = el.getAsJsonObject();
      final int role = item.get("role").getAsInt();
      final int child = item.get("native_child").getAsInt();
      endpoints[role] = readVec3(item.getAsJsonArray("source_endpoint")).sub(pivots[role]);
      childPart[role] = child;
      for(int other = 0; other < 15; other++) {
        if(drivers[other] == child) {
          childRole[role] = other;
          break;
        }
      }
    }

    final int[] order = hierarchyOrder(DART_V2_PARENTS);
    final Matrix3f[] frames = buildFramesV2(order, DART_V2_PARENTS, pivots);
    final Matrix3f nativeAxes = new Matrix3f().scaling(1, -1, -1);
    final int hipsRole = 8;
    final int hipsPart = drivers[hipsRole];
    final Vector3f hipsRef = new Vector3f(pivots[hipsRole].x * scale, -pivots[hipsRole].y * scale, -pivots[hipsRole].z * scale);

    final int partCount = Math.max(anim.modelPartCount_0c, nativeParts);
    final Model124 model = newModel(character, partCount);

    final int start = keyIndexOnly >= 0 ? keyIndexOnly : 0;
    final int end = keyIndexOnly >= 0 ? keyIndexOnly + 1 : anim.partTransforms_10.length;
    for(int k = start; k < end; k++) {
      model.keyframes_90 = anim.partTransforms_10;
      model.currentKeyframe_94 = k;
      model.subFrameIndex = 0;
      model.disableInterpolation_a2 = true;
      Models.applyKeyframe(model);

      final Matrix3f[] worldRot = new Matrix3f[15];
      for(int r = 0; r < 15; r++) {
        final var coord = model.modelParts_00[drivers[r]].coord2_04.coord;
        final Matrix3f linear = new Matrix3f(coord).mul(base[r]);
        final Vector3f trans = coord.transform(new Vector3f(offsets[r])).add(coord.transfer.x, coord.transfer.y, coord.transfer.z);
        if(childPart[r] >= 0) {
          final var cc = model.modelParts_00[childPart[r]].coord2_04.coord;
          final Vector3f desired = cc.transform(new Vector3f(offsets[childRole[r]])).add(cc.transfer.x, cc.transfer.y, cc.transfer.z).sub(trans);
          final Vector3f d = endpoints[r];
          final Vector3f delta = new Vector3f(desired).sub(linear.transform(new Vector3f(d))).div(d.lengthSquared());
          for(int row = 0; row < 3; row++) {
            for(int col = 0; col < 3; col++) {
              linear.set(col, row, linear.get(col, row) + delta.get(row) * d.get(col));
            }
          }
        }
        worldRot[r] = new Matrix3f().set(new Quaternionf().setFromUnnormalized(linear));
      }

      final float[][] euler = new float[15][3];
      final JsonObject jointsObj = new JsonObject();
      for(final int j : order) {
        final int p = DART_V2_PARENTS[j];
        final Matrix3f local = p < 0 ? new Matrix3f(nativeAxes).mul(worldRot[j]) : new Matrix3f(worldRot[p]).transpose().mul(worldRot[j]);
        final Matrix3f q = new Matrix3f(frames[j]).transpose().mul(local).mul(frames[j]);
        euler[j] = eulerAngles(q);
        addJointEuler(jointsObj, DART_V2_NAMES[j], euler[j]);
      }

      final float[] rootOffset = new float[3];
      final Vector3f hipsTrans = hipsPart < model.modelParts_00.length
        ? new Vector3f(model.modelParts_00[hipsPart].coord2_04.coord.transfer)
        : new Vector3f(hipsRef);
      if(rootMotion && hipsPart < model.modelParts_00.length) {
        final Vector3f delta = new Vector3f(hipsTrans).sub(hipsRef);
        rootOffset[0] = delta.x * invScale;
        rootOffset[1] = -delta.y * invScale;
        rootOffset[2] = -delta.z * invScale;
      }

      final JsonObject pose = buildPoseObject(jointsObj, rootOffset, ground);
      if(weaponAttach != null) {
        if(weaponAttach.nativePart >= 0 && weaponAttach.nativePart < model.modelParts_00.length && !weaponAttach.hasHandPoint) {
          final var wp = model.modelParts_00[weaponAttach.nativePart].coord2_04.coord;
          final Matrix3f wRot = new Matrix3f(nativeAxes).mul(wp).mul(nativeAxes);
          final Vector3f wPos = new Vector3f(wp.transfer.x - hipsTrans.x, -(wp.transfer.y - hipsTrans.y), -(wp.transfer.z - hipsTrans.z))
            .mul(invScale)
            .add(pivots[hipsRole])
            .add(rootOffset[0], rootOffset[1], rootOffset[2]);
          pose.add("weapon", buildWeaponObject(eulerAngles(wRot), wPos));
        } else {
          final Matrix3f[] sRot = new Matrix3f[15];
          final Vector3f[] sPos = new Vector3f[15];
          computeStudioKinematics(order, j -> DART_V2_PARENTS[j], frames, pivots, euler, sRot, sPos);
          int h1 = -1;
          for(int j = 0; j < 15; j++) {
            if(DART_V2_NAMES[j].equals(weaponAttach.handJoint)) {
              h1 = j;
              break;
            }
          }
          if(h1 >= 0) {
            final Vector3f p1 = handTarget(sRot, sPos, pivots, h1, weaponAttach.handPoint);
            pose.add("weapon", buildWeaponObject(eulerAngles(sRot[h1]), p1));
          }
        }
      }
      keyframes.add(wrapKeyframe(k, fps, pose));
    }
  }

  private static Matrix3f[] buildFramesV2(final int[] order, final int[] parents, final Vector3f[] pivots) {
    final int n = parents.length;
    final List<List<Integer>> kids = new ArrayList<>();
    for(int j = 0; j < n; j++) {
      kids.add(new ArrayList<>());
    }
    for(int j = 0; j < n; j++) {
      if(parents[j] >= 0) {
        kids.get(parents[j]).add(j);
      }
    }
    final Matrix3f[] frames = new Matrix3f[n];
    final Vector3f[] dir = new Vector3f[n];
    for(final int j : order) {
      final Vector3f parentDir = parents[j] < 0 ? new Vector3f(0, 1, 0) : dir[parents[j]];
      Vector3f best = null;
      float bestDot = -2f;
      for(final int c : kids.get(j)) {
        final Vector3f d = new Vector3f(pivots[c]).sub(pivots[j]);
        if(d.lengthSquared() < 1e-12f) {
          continue;
        }
        d.normalize();
        final float dot = d.dot(parentDir);
        if(best == null || dot > bestDot) {
          best = d;
          bestDot = dot;
        }
      }
      if(best == null && parents[j] >= 0) {
        final Vector3f d = new Vector3f(pivots[j]).sub(pivots[parents[j]]);
        best = d.lengthSquared() < 1e-12f ? new Vector3f(parentDir) : d.normalize();
      }
      dir[j] = best != null ? best : new Vector3f(parentDir);
      final Vector3f y = dir[j];
      Vector3f ref = new Vector3f(1, 0, 0);
      if(Math.abs(y.dot(ref)) > 0.85f) {
        ref = new Vector3f(0, 0, 1);
      }
      final Vector3f x = new Vector3f(ref).fma(-ref.dot(y), y).normalize();
      final Vector3f z = new Vector3f(x).cross(y).normalize();
      final Matrix3f b = new Matrix3f();
      b.setColumn(0, x);
      b.setColumn(1, y);
      b.setColumn(2, z);
      frames[j] = b;
    }
    return frames;
  }

  private static int[] hierarchyOrder(final int[] parents) {
    final int[] order = new int[parents.length];
    final boolean[] done = new boolean[parents.length];
    int next = 0;
    while(next < order.length) {
      boolean progress = false;
      for(int j = 0; j < parents.length; j++) {
        if(!done[j] && (parents[j] < 0 || done[parents[j]])) {
          order[next++] = j;
          done[j] = true;
          progress = true;
        }
      }
      if(!progress) {
        throw new IllegalArgumentException("Cyclic skeleton");
      }
    }
    return order;
  }

  private static Model124 newModel(final String character, final int partCount) {
    final Model124 model = new Model124(character);
    model.modelParts_00 = new ModelPart10[partCount];
    for(int i = 0; i < partCount; i++) {
      model.modelParts_00[i] = new ModelPart10();
      model.modelParts_00[i].coord2_04 = new GsCOORDINATE2();
    }
    return model;
  }

  private static void computeStudioKinematics(
    final int[] order,
    final java.util.function.IntUnaryOperator parentOf,
    final Matrix3f[] frames,
    final Vector3f[] pivots,
    final float[][] euler,
    final Matrix3f[] sRot,
    final Vector3f[] sPos
  ) {
    for(final int j : order) {
      final int p = parentOf.applyAsInt(j);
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
  }

  private static void addJointEuler(final JsonObject jointsObj, final String name, final float[] euler) {
    if(euler[0] != 0 || euler[1] != 0 || euler[2] != 0) {
      final JsonArray arr = new JsonArray();
      arr.add(round2(euler[0]));
      arr.add(round2(euler[1]));
      arr.add(round2(euler[2]));
      jointsObj.add(name, arr);
    }
  }

  private static JsonObject buildPoseObject(final JsonObject jointsObj, final float[] rootOffset, final boolean ground) {
    final JsonObject pose = new JsonObject();
    pose.add("joints", jointsObj);
    final JsonArray rootArr = new JsonArray();
    rootArr.add(round4(rootOffset[0]));
    rootArr.add(round4(rootOffset[1]));
    rootArr.add(round4(rootOffset[2]));
    pose.add("root_offset_m", rootArr);
    pose.addProperty("ground", ground);
    return pose;
  }

  private static JsonObject buildWeaponObject(final float[] wEuler, final Vector3f pos) {
    final JsonObject wObj = new JsonObject();
    final JsonArray we = new JsonArray();
    final JsonArray wp = new JsonArray();
    we.add(round2(wEuler[0]));
    we.add(round2(wEuler[1]));
    we.add(round2(wEuler[2]));
    wp.add(round4(pos.x));
    wp.add(round4(pos.y));
    wp.add(round4(pos.z));
    wObj.add("euler", we);
    wObj.add("pos_m", wp);
    wObj.addProperty("visible", true);
    return wObj;
  }

  private static JsonObject wrapKeyframe(final int index, final float fps, final JsonObject pose) {
    final JsonObject kf = new JsonObject();
    kf.addProperty("index", index);
    kf.addProperty("time_s", round4(index / fps));
    kf.add("pose", pose);
    return kf;
  }

  private static Vector3f handTarget(final Matrix3f[] rot, final Vector3f[] pos, final Vector3f[] pivots, final int j, final Vector3f localPt) {
    final Vector3f off = localPt.lengthSquared() == 0f
      ? new Vector3f()
      : rot[j].transform(new Vector3f(localPt).sub(pivots[j]));
    return new Vector3f(pos[j]).add(off);
  }

  static float[] eulerAngles(final Matrix3f q) {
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

  static String sha256(final byte[] bytes) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  static void writeJson(final Path target, final JsonObject doc) throws IOException {
    final Path abs = target.toAbsolutePath();
    if(abs.getParent() != null) {
      Files.createDirectories(abs.getParent());
    }
    Files.writeString(abs, new GsonBuilder().setPrettyPrinting().create().toJson(doc), StandardCharsets.UTF_8);
  }

  private record WeaponAttach(String handJoint, Vector3f handPoint, boolean hasHandPoint, String handJoint2, Vector3f handPoint2, boolean hasHand2Point, int nativePart) {
    static WeaponAttach load(final Path weaponDir) throws IOException {
      final Path p = weaponDir.resolve("attach.json");
      if(!Files.exists(p)) {
        return new WeaponAttach("RightHand", new Vector3f(), false, null, new Vector3f(), false, -1);
      }
      final JsonObject a = JsonParser.parseString(Files.readString(p)).getAsJsonObject();
      final String hj = a.has("hand_joint") ? a.get("hand_joint").getAsString() : "RightHand";
      final boolean has1 = a.has("hand_joint_point") && a.get("hand_joint_point").isJsonArray();
      final Vector3f hp = has1 ? readVec3(a.getAsJsonArray("hand_joint_point")) : new Vector3f();
      final String hj2 = a.has("hand_joint_2") && a.get("hand_joint_2").isJsonPrimitive() ? a.get("hand_joint_2").getAsString() : null;
      final boolean has2 = a.has("hand_joint_2_point") && a.get("hand_joint_2_point").isJsonArray();
      final Vector3f hp2 = has2 ? readVec3(a.getAsJsonArray("hand_joint_2_point")) : new Vector3f();
      final int np = a.has("native_part") ? a.get("native_part").getAsInt() : -1;
      return new WeaponAttach(hj, hp, has1, hj2, hp2, has2, np);
    }
  }
}
