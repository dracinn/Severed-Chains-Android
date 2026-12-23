package legend.game.posestudio;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import legend.game.combat.hd.BattleCalibrationFingerprint;
import legend.game.combat.trellis.TrellisMeshData;
import org.joml.Matrix3f;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Skeleton + skinned mesh of an HD rig for the HD Pose Studio. Works in the rig's source frame (+Y up, metres).
 * <p>
 * Every joint has a <b>bone frame</b> {@code B}: Y along the bone (toward its main child), X as close as possible to the model's left-right axis,
 * Z = X x Y. A joint's pose is three Euler angles in degrees in that frame, composed as {@code Q = Rx * Ry * Rz}; Y is the twist about the bone,
 * X and Z are the two bends. The joint's absolute rotation is {@code M[j] = M[parent] * B * Q * B^T}, turning about the joint's own pivot, so
 * zero angles are exactly the rest pose and a limb carries everything below it.
 * <p>
 * The format of the rig files is the one the engine already uses for HD field characters (bind.json + native-weights.bin + mesh.trls).
 */
public final class StudioRig {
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

  public final Path rigDir;
  public final String character;
  public final String sourceSha;
  public final String nativeModelSha;
  public final String nativeModelFingerprint;
  public final String calibrationFingerprint;
  public final int bindVersion;
  public final boolean isBattleRig;
  /** Identifies a calibrated imported character, including bodies eligible for development package replay. */
  public final boolean imported;
  /** The intake id of an imported character, or an empty string. */
  public final String importedId;
  public final String importedNativeCharacter;
  /** Phase 12B.2: identity of the calibrated payload of an imported rig (hash of the file hashes its manifest records); empty for every other rig. Clips and projects made on an imported rig carry it. */
  public final String rigFingerprint;
  public final String[] names;
  public final int[] parents;
  public final Vector3f[] pivots;
  public final int jointCount;
  public final int vertexCount;
  /** Rest positions xyz per vertex. */
  public final float[] restPositions;
  public final float[] restNormals;
  /** u, v per vertex. */
  public final float[] uvs;
  public final int[] indices;
  private final int[] influences;
  private final float[] weights;
  private final int[] order;
  private final int[][] children;
  private final Matrix3f[] frames;
  /** The opposite-side joint (Left/Right swapped in the name) or -1. */
  public final int[] mirrorOf;
  /** Unit horizontal direction the character faces (from the toes), in the source frame. */
  public final Vector3f forward;
  private final float[][] limitLow;
  private final float[][] limitHigh;

  public StudioRig(final Path dir, final String character) throws IOException {
    this.rigDir = dir.toAbsolutePath().normalize();
    this.character = character;
    final String normalizedPath = this.rigDir.toString().replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
    this.isBattleRig = normalizedPath.contains("/battle/");
    boolean imp = false;
    String impId = "";
    String nativeCharacter = "";
    String fingerprint = "";
    final Path manifestFile = dir.resolve("manifest.json");
    if(Files.isRegularFile(manifestFile)) {
      try {
        final JsonObject man = JsonParser.parseString(Files.readString(manifestFile)).getAsJsonObject();
        imp = man.has("studio_only_imported") && man.get("studio_only_imported").getAsBoolean();
        impId = imp && man.has("intake_id") ? man.get("intake_id").getAsString() : "";
        if(imp) {
          nativeCharacter = man.has("character") ? man.get("character").getAsString() : "";
          fingerprint = StudioCharacterProfile.rigFingerprintOf(man);
        }
      } catch(final RuntimeException ignored) {
        // a manifest that cannot be read does not make the rig an imported one
      }
    }
    this.imported = imp;
    this.importedId = impId;
    this.importedNativeCharacter = nativeCharacter;
    this.rigFingerprint = fingerprint;
    final byte[] bindBytes = Files.readAllBytes(dir.resolve("bind.json"));
    final JsonObject bind = JsonParser.parseString(new String(bindBytes, StandardCharsets.UTF_8)).getAsJsonObject();
    final int version = bind.get("version").getAsInt();
    this.bindVersion = version;
    this.sourceSha = bind.get("source_sha256").getAsString();
    this.nativeModelSha = bind.has("native_sha256") ? bind.get("native_sha256").getAsString() : "";
    this.nativeModelFingerprint = bind.has("native_fingerprint") ? bind.get("native_fingerprint").getAsString() : "";
    if(version == 3 && "source_rig_preserve_lengths".equals(bind.get("mode").getAsString())) {
      final JsonArray n = bind.getAsJsonArray("joint_names");
      final JsonArray p = bind.getAsJsonArray("parents");
      final JsonArray pv = bind.getAsJsonArray("source_pivots");
      this.jointCount = n.size();
      if(p.size() != this.jointCount || pv.size() != this.jointCount) {
        throw new IOException("Joint array sizes differ");
      }
      this.names = new String[this.jointCount];
      this.parents = new int[this.jointCount];
      this.pivots = new Vector3f[this.jointCount];
      for(int j = 0; j < this.jointCount; j++) {
        this.names[j] = n.get(j).getAsString();
        this.parents[j] = p.get(j).getAsInt();
        final JsonArray v = pv.get(j).getAsJsonArray();
        this.pivots[j] = new Vector3f(v.get(0).getAsFloat(), v.get(1).getAsFloat(), v.get(2).getAsFloat());
      }
    } else if(version == 2) {
      final JsonArray pv = bind.getAsJsonArray("source_pivots");
      this.jointCount = DART_V2_NAMES.length;
      if(pv.size() != this.jointCount) {
        throw new IOException("Expected 15 source_pivots for version 2 bind.json, got " + pv.size());
      }
      this.names = DART_V2_NAMES.clone();
      this.parents = DART_V2_PARENTS.clone();
      this.pivots = new Vector3f[this.jointCount];
      for(int j = 0; j < this.jointCount; j++) {
        final JsonArray v = pv.get(j).getAsJsonArray();
        this.pivots[j] = new Vector3f(v.get(0).getAsFloat(), v.get(1).getAsFloat(), v.get(2).getAsFloat());
      }
    } else {
      throw new IOException("Unsupported bind.json version/mode: " + version);
    }

    final byte[] meshBytes = Files.readAllBytes(dir.resolve("mesh.trls"));
    final TrellisMeshData mesh = TrellisMeshData.decode(meshBytes);
    this.vertexCount = mesh.vertices().length / 16;
    this.indices = mesh.indices();
    this.restPositions = new float[this.vertexCount * 3];
    this.restNormals = new float[this.vertexCount * 3];
    this.uvs = new float[this.vertexCount * 2];
    for(int i = 0; i < this.vertexCount; i++) {
      final int o = i * 16;
      System.arraycopy(mesh.vertices(), o, this.restPositions, i * 3, 3);
      System.arraycopy(mesh.vertices(), o + 4, this.restNormals, i * 3, 3);
      this.uvs[i * 2] = mesh.vertices()[o + 7];
      this.uvs[i * 2 + 1] = mesh.vertices()[o + 8];
    }

    final byte[] weightBytes = Files.readAllBytes(dir.resolve("native-weights.bin"));
    final ByteBuffer data = ByteBuffer.wrap(weightBytes).order(ByteOrder.LITTLE_ENDIAN);
    this.calibrationFingerprint = (version == 3 || version == 2) && !this.nativeModelFingerprint.isEmpty()
      ? BattleCalibrationFingerprint.of(bindBytes, BattleCalibrationFingerprint.sha256(meshBytes), weightBytes)
      : "";
    this.influences = new int[this.vertexCount * 4];
    this.weights = new float[this.vertexCount * 4];
    if(version == 3) {
      if(data.remaining() != 20L + this.vertexCount * 32L || data.getInt() != 0x52574754 || data.getInt() != 1 || data.getInt() != this.vertexCount || data.getInt() != 4 || data.getInt() != this.jointCount) {
        throw new IOException("Weights do not match the mesh and skeleton");
      }
      for(int i = 0; i < this.influences.length; i++) {
        this.influences[i] = data.getInt();
      }
      for(int i = 0; i < this.weights.length; i++) {
        this.weights[i] = data.getFloat();
      }
    } else {
      if(data.remaining() != 16L + this.vertexCount * 15L * 4L || data.getInt() != 0x57534c50 || data.getInt() != 1 || data.getInt() != this.vertexCount || data.getInt() != 15) {
        throw new IOException("v2 weights do not match the mesh and 15-role skeleton");
      }
      final float[] row = new float[15];
      for(int v = 0; v < this.vertexCount; v++) {
        for(int r = 0; r < 15; r++) {
          row[r] = data.getFloat();
        }
        final int[] topIdx = new int[4];
        final float[] topW = new float[4];
        float sum = 0f;
        for(int k = 0; k < 4; k++) {
          int bestR = 0;
          float bestW = -1f;
          for(int r = 0; r < 15; r++) {
            boolean used = false;
            for(int p = 0; p < k; p++) {
              if(topIdx[p] == r) {
                used = true;
                break;
              }
            }
            if(!used && row[r] > bestW) {
              bestW = row[r];
              bestR = r;
            }
          }
          topIdx[k] = bestR;
          topW[k] = Math.max(0f, bestW);
          sum += topW[k];
        }
        final float inv = sum > 1e-8f ? 1f / sum : 0f;
        for(int k = 0; k < 4; k++) {
          this.influences[v * 4 + k] = topIdx[k];
          this.weights[v * 4 + k] = inv > 0f ? topW[k] * inv : (k == 0 ? 1f : 0f);
        }
      }
    }

    this.order = hierarchyOrder(this.parents);
    final List<List<Integer>> kids = new ArrayList<>();
    for(int j = 0; j < this.jointCount; j++) {
      kids.add(new ArrayList<>());
    }
    for(int j = 0; j < this.jointCount; j++) {
      if(this.parents[j] >= 0) {
        kids.get(this.parents[j]).add(j);
      }
    }
    this.children = new int[this.jointCount][];
    for(int j = 0; j < this.jointCount; j++) {
      this.children[j] = kids.get(j).stream().mapToInt(Integer::intValue).toArray();
    }

    this.mirrorOf = new int[this.jointCount];
    for(int j = 0; j < this.jointCount; j++) {
      this.mirrorOf[j] = this.indexOf(swapSide(this.names[j]));
    }
    this.frames = new Matrix3f[this.jointCount];
    this.buildFrames();
    this.forward = this.findForward();
    this.limitLow = new float[this.jointCount][3];
    this.limitHigh = new float[this.jointCount][3];
    this.buildLimits();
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

  static String swapSide(final String name) {
    if(name.startsWith("Left")) {
      return "Right" + name.substring(4);
    }
    if(name.startsWith("Right")) {
      return "Left" + name.substring(5);
    }
    return name;
  }

  /** Skin influence k (0..3) of a vertex: the joint index. Read-only. */
  public int influenceOf(final int vertex, final int k) {
    return this.influences[vertex * 4 + k];
  }

  /** Skin weight k (0..3) of a vertex. Read-only. */
  public float weightOf(final int vertex, final int k) {
    return this.weights[vertex * 4 + k];
  }

  /**
   * Weight Optimizer V3: replaces the skin held in memory so the viewport can compare candidate skins on the same pose and playhead. Nothing is written to disk and the rig files are untouched;
   * reopening the rig restores the calibrated skin. Refused (false) when the arrays do not match this mesh.
   */
  boolean useSkin(final int[] joints, final float[] w) {
    if(joints.length != this.influences.length || w.length != this.weights.length) {
      return false;
    }
    for(final int j : joints) {
      if(j < 0 || j >= this.jointCount) {
        return false;
      }
    }
    System.arraycopy(joints, 0, this.influences, 0, joints.length);
    System.arraycopy(w, 0, this.weights, 0, w.length);
    return true;
  }

  /** A copy of the skin currently held in memory (joint indices and weights, four per vertex). */
  int[] skinJoints() {
    return this.influences.clone();
  }

  float[] skinWeights() {
    return this.weights.clone();
  }

  /** Joints in parents-first order. */
  public int[] order() {
    return this.order.clone();
  }

  /** The base-colour texture of a rig folder: {@code basecolor.png}, or {@code basecolor.jpg} for an imported character whose texture is a JPEG kept byte for byte. */
  public static Path textureFile(final Path rigDir) {
    final Path png = rigDir.resolve("basecolor.png");
    if(Files.isRegularFile(png)) {
      return png;
    }
    final Path jpg = rigDir.resolve("basecolor.jpg");
    return Files.isRegularFile(jpg) ? jpg : png;
  }

  public int indexOf(final String name) {
    for(int j = 0; j < this.names.length; j++) {
      if(this.names[j].equals(name)) {
        return j;
      }
    }
    return -1;
  }

  /** The joint with the largest skin weight on vertex {@code v} (read-only; Phase 10 uses it to find the sole of a foot from the rig's own weights). */
  public int dominantJoint(final int v) {
    int best = this.influences[v * 4];
    float bestW = this.weights[v * 4];
    for(int k = 1; k < 4; k++) {
      if(this.weights[v * 4 + k] > bestW) {
        bestW = this.weights[v * 4 + k];
        best = this.influences[v * 4 + k];
      }
    }
    return best;
  }

  /** True for finger and thumb joints (hidden by default in the viewport). */
  public boolean isFinger(final int j) {
    final String s = this.names[j];
    return s.contains("Index") || s.contains("Middle") || s.contains("Pinky") || s.contains("Ring") || s.contains("Thumb");
  }

  public int[] childrenOf(final int j) {
    return this.children[j];
  }

  /** The bone frame B of a joint: columns are the bone-frame X, Y, Z axes in the source frame. */
  public Matrix3f frame(final int j) {
    return new Matrix3f(this.frames[j]);
  }

  // ---- frames

  private void buildFrames() {
    final Vector3f[] dir = new Vector3f[this.jointCount];
    for(final int j : this.order) {
      final Vector3f parentDir = this.parents[j] < 0 ? new Vector3f(0, 1, 0) : dir[this.parents[j]];
      Vector3f best = null;
      float bestDot = -2;
      for(final int c : this.children[j]) {
        if(this.names[c].equals("neutral_bone")) {
          continue;
        }
        final Vector3f d = new Vector3f(this.pivots[c]).sub(this.pivots[j]);
        if(d.lengthSquared() < 1e-12f) {
          continue;
        }
        d.normalize();
        final float dot = d.dot(parentDir);
        if(dot > bestDot) {
          bestDot = dot;
          best = d;
        }
      }
      if(best == null && this.parents[j] >= 0) {
        final Vector3f d = new Vector3f(this.pivots[j]).sub(this.pivots[this.parents[j]]);
        best = d.lengthSquared() < 1e-12f ? new Vector3f(parentDir) : d.normalize();
      }
      dir[j] = best != null ? best : new Vector3f(parentDir);
      final Vector3f y = dir[j];
      Vector3f reference = new Vector3f(1, 0, 0);
      if(Math.abs(y.dot(reference)) > 0.85f) {
        reference = new Vector3f(0, 0, 1);
      }
      final Vector3f x = new Vector3f(reference).fma(-reference.dot(y), y).normalize();
      final Vector3f z = new Vector3f(x).cross(y).normalize();
      final Matrix3f b = new Matrix3f();
      b.setColumn(0, x);
      b.setColumn(1, y);
      b.setColumn(2, z);
      this.frames[j] = b;
    }
  }

  private Vector3f findForward() {
    // Both feet: the toes of each foot splay outward, the sum cancels the sideways part.
    final Vector3f sum = new Vector3f();
    for(final String side : new String[] {"Left", "Right"}) {
      final int foot = this.indexOf(side + "Foot");
      final int toe = this.indexOf(side + "ToeBase");
      if(foot >= 0 && toe >= 0) {
        sum.add(new Vector3f(this.pivots[toe]).sub(this.pivots[foot]));
      }
    }
    sum.y = 0;
    return sum.lengthSquared() > 1e-8f ? sum.normalize() : new Vector3f(0, 0, 1);
  }

  // ---- Euler angles

  public static Matrix3f eulerMatrix(final float xDeg, final float yDeg, final float zDeg) {
    final Matrix3f rx = new Matrix3f().rotationX((float)Math.toRadians(xDeg));
    final Matrix3f ry = new Matrix3f().rotationY((float)Math.toRadians(yDeg));
    final Matrix3f rz = new Matrix3f().rotationZ((float)Math.toRadians(zDeg));
    return rx.mul(ry).mul(rz);
  }

  /** Inverse of {@link #eulerMatrix}: angles in degrees for Q = Rx * Ry * Rz (Y limited to [-90, 90], the usual Euler ambiguity). */
  public static float[] eulerAngles(final Matrix3f q) {
    final double r02 = q.get(2, 0); // row 0, column 2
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
    } else { // gimbal lock: fold everything into X
      x = Math.atan2(q.get(1, 2), q.get(1, 1)); // r21, r11
      z = 0;
    }
    return new float[] {(float)Math.toDegrees(x), (float)Math.toDegrees(y), (float)Math.toDegrees(z)};
  }

  // ---- forward kinematics and skinning

  /** Absolute joint rotations for the given per-joint Euler angles (degrees, [joint][x,y,z]). */
  public Matrix3f[] rotations(final float[][] euler) {
    final Matrix3f[] m = new Matrix3f[this.jointCount];
    for(final int j : this.order) {
      final Matrix3f b = this.frames[j];
      final Matrix3f local = new Matrix3f(b).mul(eulerMatrix(euler[j][0], euler[j][1], euler[j][2])).mul(new Matrix3f(b).transpose());
      m[j] = this.parents[j] < 0 ? local : new Matrix3f(m[this.parents[j]]).mul(local);
    }
    return m;
  }

  /** Joint pivot positions after the pose (the root pivot stays in place). */
  public Vector3f[] positions(final Matrix3f[] m) {
    return this.positions(m, null, null, 0f);
  }

  Vector3f[] positions(final Matrix3f[] m, final Vector3f[] firstOffsets, final Vector3f[] nextOffsets, final float fraction) {
    final Vector3f[] pos = new Vector3f[this.jointCount];
    for(final int j : this.order) {
      final int parent = this.parents[j];
      if(parent < 0) {
        pos[j] = new Vector3f(this.pivots[j]);
      } else {
        final Vector3f d = new Vector3f(this.pivots[j]).sub(this.pivots[parent]);
        if(firstOffsets != null && firstOffsets[j] != null) {
          d.fma(1f - fraction, firstOffsets[j]);
        }
        if(nextOffsets != null && nextOffsets[j] != null && fraction != 0f) {
          d.fma(fraction, nextOffsets[j]);
        }
        m[parent].transform(d);
        pos[j] = new Vector3f(pos[parent]).add(d);
      }
    }
    return pos;
  }

  void skin(final Matrix3f[] m, final Vector3f[] pos, final float[] outPositions, final float[] outNormals, final boolean dualQuaternion) {
    if(dualQuaternion) {
      new StudioDualQuaternionSkin(m, pos, this.pivots).apply(this.restPositions, this.restNormals, this.influences, this.weights, outPositions, outNormals);
    } else {
      this.skin(m, pos, outPositions, outNormals);
    }
  }

  /** Default linear blend skinning. Writes posed positions and optional normals. */
  public void skin(final Matrix3f[] m, final Vector3f[] pos, final float[] outPositions, final float[] outNormals) {
    final float[][] lin = new float[this.jointCount][9];
    final float[][] off = new float[this.jointCount][3];
    for(int j = 0; j < this.jointCount; j++) {
      for(int r = 0; r < 3; r++) {
        for(int c = 0; c < 3; c++) {
          lin[j][r * 3 + c] = m[j].get(c, r);
        }
      }
      final Vector3f o = m[j].transform(new Vector3f(this.pivots[j])).negate().add(pos[j]);
      off[j][0] = o.x;
      off[j][1] = o.y;
      off[j][2] = o.z;
    }
    for(int i = 0; i < this.vertexCount; i++) {
      final float x = this.restPositions[i * 3];
      final float y = this.restPositions[i * 3 + 1];
      final float z = this.restPositions[i * 3 + 2];
      final float nx = this.restNormals[i * 3];
      final float ny = this.restNormals[i * 3 + 1];
      final float nz = this.restNormals[i * 3 + 2];
      float px = 0, py = 0, pz = 0, vx = 0, vy = 0, vz = 0;
      for(int k = 0; k < 4; k++) {
        final float w = this.weights[i * 4 + k];
        if(w == 0) {
          continue;
        }
        final int j = this.influences[i * 4 + k];
        final float[] a = lin[j];
        final float[] t = off[j];
        px += w * (a[0] * x + a[1] * y + a[2] * z + t[0]);
        py += w * (a[3] * x + a[4] * y + a[5] * z + t[1]);
        pz += w * (a[6] * x + a[7] * y + a[8] * z + t[2]);
        vx += w * (a[0] * nx + a[1] * ny + a[2] * nz);
        vy += w * (a[3] * nx + a[4] * ny + a[5] * nz);
        vz += w * (a[6] * nx + a[7] * ny + a[8] * nz);
      }
      final float len = (float)Math.sqrt(vx * vx + vy * vy + vz * vz);
      outPositions[i * 3] = px;
      outPositions[i * 3 + 1] = py;
      outPositions[i * 3 + 2] = pz;
      if(outNormals != null) {
        outNormals[i * 3] = len > 1e-9f ? vx / len : nx;
        outNormals[i * 3 + 1] = len > 1e-9f ? vy / len : ny;
        outNormals[i * 3 + 2] = len > 1e-9f ? vz / len : nz;
      }
    }
  }

  // ---- mirror

  /** Euler angles of joint j mirrored (left-right) onto its opposite joint: {@code Q' = C Q C^T}, {@code C = B'^T S B}, S = x-flip. */
  public float[] mirrored(final int j, final float[] euler) {
    final int k = this.mirrorOf[j];
    if(k < 0 || k == j) {
      return euler.clone();
    }
    final Matrix3f s = new Matrix3f().scaling(-1, 1, 1);
    final Matrix3f c = new Matrix3f(this.frames[k]).transpose().mul(s).mul(this.frames[j]);
    final Matrix3f q = eulerMatrix(euler[0], euler[1], euler[2]);
    return eulerAngles(new Matrix3f(c).mul(q).mul(new Matrix3f(c).transpose()));
  }

  // ---- anatomical limits

  /** Lower limit (degrees) of one Euler angle of a joint. */
  public float limitLow(final int j, final int axis) {
    return this.limitLow[j][axis];
  }

  public float limitHigh(final int j, final int axis) {
    return this.limitHigh[j][axis];
  }

  public float[] clamp(final int j, final float[] euler) {
    final float[] out = new float[3];
    for(int a = 0; a < 3; a++) {
      out[a] = Math.max(this.limitLow[j][a], Math.min(this.limitHigh[j][a], euler[a]));
    }
    return out;
  }

  private void buildLimits() {
    for(int j = 0; j < this.jointCount; j++) {
      for(int a = 0; a < 3; a++) {
        this.limitLow[j][a] = a == 1 ? -90 : -180; // Euler Y (twist) is only unambiguous within +-90
        this.limitHigh[j][a] = a == 1 ? 90 : 180;
      }
      final String name = this.names[j];
      final String bare = name.startsWith("Left") ? name.substring(4) : name.startsWith("Right") ? name.substring(5) : name;
      final boolean sided = name.startsWith("Left") || name.startsWith("Right");
      final float outward = sided ? Math.signum(this.pivots[j].x - this.pivots[0].x) : 0;
      final Vector3f fwd = this.forward;
      final Vector3f back = new Vector3f(fwd).negate();
      final Vector3f out = new Vector3f(outward != 0 ? outward : 1, 0, 0);
      switch(bare) {
        case "Leg" -> { // knee
          this.directional(j, 0, back, 150, 3);
          this.symmetric(j, 1, 12);
          this.symmetric(j, 2, 6);
        }
        case "ForeArm" -> { // elbow and forearm twist
          this.directional(j, 0, fwd, 150, 5);
          this.symmetric(j, 1, 90);
          this.symmetric(j, 2, 8);
        }
        case "Arm" -> { // shoulder
          this.directional(j, 0, fwd, 170, 60);
          this.directional(j, 2, out, 175, 45);
          this.symmetric(j, 1, 90);
        }
        case "Shoulder" -> {
          this.symmetric(j, 0, 15);
          this.symmetric(j, 1, 10);
          this.symmetric(j, 2, 20);
        }
        case "UpLeg" -> { // hip
          this.directional(j, 0, fwd, 125, 25);
          this.directional(j, 2, out, 60, 30);
          this.symmetric(j, 1, 45);
        }
        case "Foot" -> {
          this.symmetric(j, 0, 45);
          this.symmetric(j, 1, 25);
          this.symmetric(j, 2, 25);
        }
        case "ToeBase" -> {
          this.symmetric(j, 0, 45);
          this.symmetric(j, 1, 10);
          this.symmetric(j, 2, 10);
        }
        case "Hand" -> {
          this.symmetric(j, 0, 70);
          this.symmetric(j, 1, 35);
          this.symmetric(j, 2, 30);
        }
        default -> {
          switch(name) {
            case "Hips" -> {
              this.symmetric(j, 0, 35);
              this.symmetric(j, 1, 70);
              this.symmetric(j, 2, 30);
            }
            case "Spine", "Spine1", "Spine2" -> {
              this.symmetric(j, 0, 30);
              this.symmetric(j, 1, 35);
              this.symmetric(j, 2, 25);
            }
            case "Neck" -> {
              this.symmetric(j, 0, 35);
              this.symmetric(j, 1, 45);
              this.symmetric(j, 2, 30);
            }
            case "Head" -> {
              this.symmetric(j, 0, 45);
              this.symmetric(j, 1, 65);
              this.symmetric(j, 2, 35);
            }
            default -> {
              if(this.isFinger(j)) {
                this.symmetric(j, 0, 110);
                this.symmetric(j, 1, 30);
                this.symmetric(j, 2, 30);
              }
            }
          }
        }
      }
    }
  }

  private void symmetric(final int j, final int axis, final float degrees) {
    this.limitLow[j][axis] = -degrees;
    this.limitHigh[j][axis] = degrees;
  }

  /**
   * Limit the bend about a bone-frame axis so the main child can swing at most {@code toward} degrees toward {@code target} and {@code away} degrees the other way.
   * Which sign of the angle is "toward" is measured on the rig itself, so the table does not depend on the rig's axis conventions.
   */
  private void directional(final int j, final int axis, final Vector3f target, final float toward, final float away) {
    int child = -1;
    for(final int c : this.children[j]) {
      if(!this.names[c].equals("neutral_bone")) {
        child = c;
        break;
      }
    }
    final Vector3f arm = child >= 0 ? new Vector3f(this.pivots[child]).sub(this.pivots[j]) : new Vector3f(0, 1, 0);
    final Vector3f probe = new Vector3f(this.frames[j].getColumn(axis, new Vector3f()));
    final Vector3f moved = new Matrix3f().rotation((float)Math.toRadians(1), probe.x, probe.y, probe.z).transform(new Vector3f(arm)).sub(arm);
    final float s = moved.dot(target);
    if(s >= 0) {
      this.limitLow[j][axis] = -away;
      this.limitHigh[j][axis] = toward;
    } else {
      this.limitLow[j][axis] = -toward;
      this.limitHigh[j][axis] = away;
    }
  }
}
