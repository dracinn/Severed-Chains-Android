package legend.game.combat.hd;

import legend.game.submap.fieldparty.FieldPartyRigSkin;
import legend.game.types.Model124;
import org.joml.Matrix3f;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Test aid, OFF unless {@code -Dhdbattle.capture=<file>} is set (Claude, 2026-11-23): records, for every HD draw of the character named by {@code -Dhdbattle.captureChar} (default 4), the native part
 * transforms the rig was driven with and the joint affines the engine skinned from them. The anatomy harness replays the native poses offline and compares them with the recorded joints.
 * Binary, big endian (DataOutputStream): header (magic, version, parts, joints, label count) then per draw: label id, clip hash, keyframe count, keyframe, sub frame, parts x 12 floats (3x3 row major + translation),
 * joints x 12 floats (3x4 row major). Labels are written to the sidecar {@code <file>.labels}.
 */
public final class HdBattleCapture {
  private static final String PATH = System.getProperty("hdbattle.capture");
  private static final int CHAR = Integer.getInteger("hdbattle.captureChar", 4);
  private static final String MESH_CLIP = System.getProperty("hdbattle.captureMeshClip", "");
  private static final long MESH_BYTE_LIMIT = 96L * 1024 * 1024;
  /** Set by the test before each phase; written once per change to the sidecar. */
  public static volatile String label = "";
  private static DataOutputStream out;
  private static final java.util.ArrayList<String> LABELS = new java.util.ArrayList<>();
  private static int lastLabel = -1;
  private static int parts, joints;
  private static DataOutputStream meshOut;
  private static long meshBytes;

  private HdBattleCapture() { }

  static boolean wants(final int charId) {
    return PATH != null && charId == CHAR;
  }

  static synchronized void record(final Model124 model, final FieldPartyRigSkin skin, final String clipFingerprint, final float[] submittedVertices) {
    try {
      if(out == null) {
        final Path p = Path.of(PATH);
        if(p.getParent() != null) {
          Files.createDirectories(p.getParent());
        }
        out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(p), 1 << 20));
        parts = model.modelParts_00.length;
        joints = skin.joints();
        Runtime.getRuntime().addShutdownHook(new Thread(HdBattleCapture::flush));
        out.writeInt(0x43415048);
        out.writeInt(1);
        out.writeInt(parts);
        out.writeInt(joints);
      }
      int id = LABELS.indexOf(label);
      if(id < 0) {
        LABELS.add(label);
        id = LABELS.size() - 1;
        Files.writeString(Path.of(PATH + ".labels"), String.join("\n", LABELS));
      }
      lastLabel = id;
      recordCount++;
      out.writeInt(id);
      int hash = 17;
      if(model.keyframes_90 != null && model.keyframes_90.length > 0) {
        for(final var k : model.keyframes_90[0]) {
          hash = hash * 31 + Float.floatToIntBits(k.rotate_00.x) * 7 + Float.floatToIntBits(k.rotate_00.y) * 13 + Float.floatToIntBits(k.rotate_00.z) * 29 + Float.floatToIntBits(k.translate_06.x);
        }
      }
      out.writeInt(hash);
      out.writeInt(model.keyframes_90 == null ? 0 : model.keyframes_90.length);
      out.writeInt(model.currentKeyframe_94);
      out.writeInt(model.subFrameIndex);
      for(int i = 0; i < parts; i++) {
        final var c = model.modelParts_00[i].coord2_04.coord;
        final Matrix3f m = new Matrix3f(c);
        for(int r = 0; r < 3; r++) {
          for(int k = 0; k < 3; k++) {
            out.writeFloat(m.get(k, r));
          }
        }
        out.writeFloat(c.transfer.x);
        out.writeFloat(c.transfer.y);
        out.writeFloat(c.transfer.z);
      }
      for(int j = 0; j < joints; j++) {
        for(final float f : skin.jointAffine(j)) {
          out.writeFloat(f);
        }
      }
      if(!MESH_CLIP.isEmpty() && MESH_CLIP.equals(clipFingerprint)) {
        recordMesh(submittedVertices);
      }
    } catch(final IOException e) {
      throw new RuntimeException(e);
    }
  }

  /** Selected clip only. The record ordinal joins the six submitted CPU lanes to the draw and palette. */
  private static void recordMesh(final float[] vertices) throws IOException {
    final int count = vertices.length / 16;
    final long bytes = Integer.BYTES + (long)count * 6 * Float.BYTES;
    if(meshBytes + bytes > MESH_BYTE_LIMIT) {
      throw new IOException("HD battle mesh capture exceeded its byte limit");
    }
    if(meshOut == null) {
      meshOut = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(Path.of(PATH + ".mesh.bin"), StandardOpenOption.CREATE_NEW), 1 << 20));
      meshOut.writeInt(0x48444d53);
      meshOut.writeInt(1);
      meshOut.writeInt(count);
    }
    meshOut.writeInt(recordCount - 1);
    for(int v = 0; v < vertices.length; v += 16) {
      for(int i = 0; i < 3; i++) meshOut.writeFloat(vertices[v + i]);
      for(int i = 4; i < 7; i++) meshOut.writeFloat(vertices[v + i]);
    }
    meshBytes += bytes;
  }

  // ---- Phase 8.1F.3C.2: per-draw production metadata sidecar (default off with the capture itself) ---------------------------------------------------------------

  private static java.io.BufferedWriter meta;
  private static int recordCount;

  /**
   * Sidecar {@code <capture>.draws.csv}, one row per {@link #record} call of the same draw (row {@code index} = the capture record ordinal, so the two files can be joined and verified):
   * clip key count, counter, sub-frame, draw key position, explicit prop visibility (the native script said the weapon is shown) and whether the HD prop was drawn, holder side (0 right, 1 left, -1 none),
   * model root (row-major 3x3 then translation), the drawn weapon world matrix (same layout), the HD palm point. The header records skinning mode (LBS or DQS), the production correction identity
   * (anatomy corrections payload hash or none) and how many Pose Studio runtime corrections were installed (must be 0 for a production baseline). Never written without {@code -Dhdbattle.capture}.
   */
  static synchronized void recordMeta(final String character, final boolean dualQuaternion, final String correctionsIdentity, final int animCorrectionCount, final String calibration, final String clipFingerprint, final Model124 model, final float drawKeyPos,
    final boolean propVisible, final boolean propDrawn, final int holderSide, final float[] root12, final float[] weapon12, final float[] palm3) {
    try {
      if(meta == null) {
        meta = Files.newBufferedWriter(Path.of(PATH + ".draws.csv"));
        meta.write("#format=hd-battle-capture-draws\n#version=1\n#character=" + character + "\n#skin=" + (dualQuaternion ? "DQS" : "LBS") + "\n#production_corrections=" + correctionsIdentity
          + "\n#anim_correction_count=" + animCorrectionCount + "\n#studio_runtime_corrections=" + (animCorrectionCount == 0 ? "disabled" : "enabled")
          + "\n#calibration_fingerprint=" + calibration + "\n");
        meta.write("index,label,keys,counter,sub,drawKeyPos,propVisible,propDrawn,holder,root0..11,weapon0..11,palm0..2,keyframeFingerprint\n");
      }
      final StringBuilder sb = new StringBuilder();
      sb.append(recordCount - 1).append(',').append(label.replace(',', ';')).append(',').append(model.keyframes_90 == null ? 0 : model.keyframes_90.length).append(',').append(model.currentKeyframe_94).append(',')
        .append(model.subFrameIndex).append(',').append(drawKeyPos).append(',').append(propVisible).append(',').append(propDrawn).append(',').append(holderSide);
      for(final float f : root12) {
        sb.append(',').append(f);
      }
      for(final float f : weapon12) {
        sb.append(',').append(f);
      }
      for(final float f : palm3) {
        sb.append(',').append(f);
      }
      meta.write(sb.append(',').append(clipFingerprint).append('\n').toString());
    } catch(final IOException e) {
      throw new RuntimeException(e);
    }
  }

  /** Flushes the file; called by the test after the run. */
  public static synchronized void flush() {
    try {
      if(meta != null) {
        meta.flush();
      }
      if(out != null) {
        out.flush();
      }
      if(meshOut != null) {
        meshOut.flush();
      }
    } catch(final IOException e) {
      throw new RuntimeException(e);
    }
  }
}
