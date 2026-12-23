package legend.game.submap.rosefield;

import com.google.gson.JsonParser;
import legend.core.gte.MV;
import legend.core.renderer.*;
import legend.game.combat.trellis.HdRenderContext;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.submap.fieldparty.FieldPartyRigSkin;
import legend.game.submap.fieldparty.PoseStudioFieldPose;
import legend.game.submap.feyrbrand.FeyrbrandFieldModel;
import legend.game.types.Model124;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static legend.core.GameEngine.*;
import static legend.game.Graphics.GsGetLw;

/** Samples prepared authored joint transforms and skins the original Tripo mesh. */
final class RoseFieldModel {
  private static final int JOINTS = 65, STRIDE = 21;
  // Native standing slot 0 spans 94.05 units from head to sole.
  private static final float HEIGHT = 94.05f;
  private static final Set<String> PAYLOAD = Set.of("mesh.trls", "weights.bin", "basecolor.png", "wait.bin", "run.bin");
  private final boolean holdAtEnd;
  private final Vector3f stonePalm;
  private final FieldPartyRigSkin nativeRig;
  private double leanBlend;
  private boolean walkLegFix;
  private static final int CROSSFADE_FRAMES = 6;
  private float[] prevVerts;
  private boolean hasPrevVerts;
  private int blendLeft;
  private final float[] source, weights;
  private final byte[] joints;
  private final Clip wait, run, land, hold, rise, rescue, turn, lean, release, stoneView, stoneReact;
  private final Mesh mesh;
  private final MeshObj object;
  private final Texture texture;
  private final MV root = new MV();
  private Clip previous;
  private int frame = -1;

  private record Clip(int count, float[] palettes) {
    static Clip load(Path path) throws IOException {
      var data = bytes(path);
      if(data.remaining() < 12 || data.getInt() != 60 || data.getInt() != JOINTS) {
        throw new IOException("Invalid Rose clip header");
      }
      int count = data.getInt();
      if(count <= 0 || data.remaining() != (long)count * JOINTS * STRIDE * Float.BYTES) {
        throw new IOException("Invalid Rose clip length");
      }
      var palettes = new float[count * JOINTS * STRIDE];
      data.asFloatBuffer().get(palettes);
      for(float value : palettes) if(!Float.isFinite(value)) throw new IOException("Nonfinite Rose palette");
      return new Clip(count, palettes);
    }
  }

  static void verify(Path assets, boolean crouch, boolean model5, boolean model6) throws Exception {
    var manifest = JsonParser.parseString(Files.readString(assets.resolve("manifest.json"))).getAsJsonObject();
    var payload = new java.util.HashSet<>(PAYLOAD);
    if(crouch) payload.addAll(Set.of("land.bin", "hold.bin", "rise.bin"));
    if(model5) payload.addAll(Set.of("rescue.bin", "turn.bin", "lean.bin", "release.bin"));
    if(model6) payload.addAll(Set.of("stone_view.bin", "stone_react.bin"));
    if(!manifest.keySet().equals(payload)) throw new IOException("Unexpected Rose field payload");
    for(String name : payload) {
      if(!FeyrbrandFieldModel.hash(assets.resolve(name)).equals(manifest.get(name).getAsString())) {
        throw new IOException("Modified Rose field payload " + name);
      }
    }
  }

  RoseFieldModel(Path assets, boolean crouch, boolean holdAtEnd, boolean model5, boolean model6, boolean v3) throws Exception {
    this.holdAtEnd = holdAtEnd;
    // Preserve the hand-local glow anchor across the two source bind poses.
    this.stonePalm = v3 ? new Vector3f(0.209688f, 0.529343f, 0.023083f) : new Vector3f(0.254f, 0.522f, 0.053f);
    verify(assets, crouch, model5, model6);
    var data = TrellisMeshData.read(assets.resolve("mesh.trls"));
    source = data.vertices();
    String rigProp = v3 ? System.getProperty("roseField.rigAssets") : null;
    nativeRig = rigProp != null ? new FieldPartyRigSkin(source, Path.of(rigProp), RoseFieldMod.V3_SOURCE_SHA) : null;
    String leanPoseProp = v3 ? System.getProperty("roseField.leanPose") : null;
    FieldPartyRigSkin.Corrector leanCorrector = null;
    if(nativeRig != null && leanPoseProp != null && Files.isRegularFile(Path.of(leanPoseProp))) {
      PoseStudioFieldPose leanPose = PoseStudioFieldPose.load(Path.of(leanPoseProp), nativeRig, RoseFieldMod.V3_SOURCE_SHA);
      leanCorrector = leanPose.blendedFullPoseCorrector(nativeRig, () -> leanBlend);
      org.apache.logging.log4j.LogManager.getLogger(RoseFieldModel.class).info("Loaded Rose lean pose: {}", leanPoseProp);
    }
    if(nativeRig != null) {
      int rUpLeg = nativeRig.jointIndex("RightUpLeg");
      int rFoot = nativeRig.jointIndex("RightFoot");
      org.joml.Matrix3f hipOut = new org.joml.Matrix3f().rotation((float)Math.toRadians(10.0), 0, 1, 0);
      org.joml.Matrix3f footOut = new org.joml.Matrix3f().rotation((float)Math.toRadians(20.0), 0, 1, 0);
      FieldPartyRigSkin.Corrector finalLean = leanCorrector;
      nativeRig.setCorrector((skin, mappings, model) -> {
        if(finalLean != null && leanBlend > 0.0) finalLean.correct(skin, mappings, model);
        if(walkLegFix && rUpLeg >= 0 && rFoot >= 0) {
          skin.rotateSubtree(mappings, rUpLeg, hipOut);
          skin.rotateSubtree(mappings, rFoot, footOut);
        }
      });
    }
    joints = new byte[source.length / 4];
    weights = new float[joints.length];
    var skin = bytes(assets.resolve("weights.bin"));
    if(skin.remaining() != joints.length * 5) throw new IOException("Invalid Rose skin length");
    skin.get(joints);
    skin.asFloatBuffer().get(weights);
    for(int vertex = 0; vertex < weights.length; vertex += 4) {
      float sum = 0;
      for(int i = vertex; i < vertex + 4; i++) {
        if(Byte.toUnsignedInt(joints[i]) >= JOINTS || !Float.isFinite(weights[i]) || weights[i] < 0) {
          throw new IOException("Invalid Rose influence");
        }
        sum += weights[i];
      }
      if(Math.abs(sum - 1) > 0.000002f) throw new IOException("Unnormalized Rose weights");
    }
    wait = Clip.load(assets.resolve("wait.bin"));
    run = Clip.load(assets.resolve("run.bin"));
    land = crouch ? Clip.load(assets.resolve("land.bin")) : null;
    hold = crouch ? Clip.load(assets.resolve("hold.bin")) : null;
    rise = crouch ? Clip.load(assets.resolve("rise.bin")) : null;
    rescue = model5 ? Clip.load(assets.resolve("rescue.bin")) : null;
    turn = model5 ? Clip.load(assets.resolve("turn.bin")) : null;
    lean = model5 ? Clip.load(assets.resolve("lean.bin")) : null;
    release = model5 ? Clip.load(assets.resolve("release.bin")) : null;
    stoneView = model6 ? Clip.load(assets.resolve("stone_view.bin")) : null;
    stoneReact = model6 ? Clip.load(assets.resolve("stone_react.bin")) : null;
    var adjacency = new int[data.indices().length * 2];
    for(int i = 0; i < data.indices().length; i++) {
      adjacency[i * 2] = adjacency[i * 2 + 1] = data.indices()[i];
    }
    Texture loaded = null;
    Mesh made = null;
    try {
      loaded = Texture.filteredPng("Rose HD field base color", assets.resolve("basecolor.png"));
      made = RENDERER.api().makeMesh("Rose HD field", VertexOrder.TRIANGLES_ADJACENCY,
        legend.game.combat.trellis.HdLighting.vertices(source.clone()), adjacency, true, false, null, BufferUsage.DYNAMIC);
      int[] sizes = {4, 3, 2, 1, 1, 4, 1};
      int offset = 0;
      for(int i = 0; i < sizes.length; i++) {
        made.attribute(i, offset, sizes[i], 16);
        offset += sizes[i];
      }
      object = new MeshObj("Rose HD field", new Mesh[]{made}, false);
      texture = loaded;
      mesh = made;
    } catch(Throwable error) {
      if(made != null) made.delete();
      if(loaded != null) loaded.delete();
      throw error;
    }
  }

  private static ByteBuffer bytes(Path path) throws IOException {
    return ByteBuffer.wrap(Files.readAllBytes(path)).order(ByteOrder.LITTLE_ENDIAN);
  }

  private void beginCrossfade(boolean restart) {
    if(restart && hasPrevVerts) {
      if(prevVerts == null) prevVerts = new float[source.length];
      System.arraycopy(mesh.vertices(), 0, prevVerts, 0, source.length);
      blendLeft = CROSSFADE_FRAMES;
    }
  }

  private void applyCrossfade(float[] output) {
    if(blendLeft > 0 && prevVerts != null) {
      float alpha = (float)(CROSSFADE_FRAMES - blendLeft + 1) / (CROSSFADE_FRAMES + 1);
      for(int v = 0; v < source.length; v += 16) {
        output[v] = prevVerts[v] + (output[v] - prevVerts[v]) * alpha;
        output[v + 1] = prevVerts[v + 1] + (output[v + 1] - prevVerts[v + 1]) * alpha;
        output[v + 2] = prevVerts[v + 2] + (output[v + 2] - prevVerts[v + 2]) * alpha;
        float nx = prevVerts[v + 4] + (output[v + 4] - prevVerts[v + 4]) * alpha;
        float ny = prevVerts[v + 5] + (output[v + 5] - prevVerts[v + 5]) * alpha;
        float nz = prevVerts[v + 6] + (output[v + 6] - prevVerts[v + 6]) * alpha;
        float len = (float)Math.sqrt(nx * nx + ny * ny + nz * nz);
        if(len > 1e-9f) {
          output[v + 4] = nx / len;
          output[v + 5] = ny / len;
          output[v + 6] = nz / len;
        }
      }
      blendLeft--;
    }
    hasPrevVerts = true;
  }

  private static double modelProgress(Model124 model, int frameStep) {
    int keys = model.keyframes_90 != null ? model.keyframes_90.length : model.totalFrames_9a;
    int total = Math.max(1, keys - 1);
    int ticks = Math.max(1, Math.round(Math.max(1, frameStep) * model.interpolationScale));
    double key = model.currentKeyframe_94 + (frameStep > 0 ? model.subFrameIndex / (double)ticks : 0.0);
    double p = Math.max(0.0, Math.min(1.0, key / total));
    return p * p * (3.0 - 2.0 * p);
  }

  void updateNative(Model124 model, int nativeSlot, int frameStep, boolean restart) {
    if(nativeRig == null) throw new IllegalStateException("Rose V3 native rig assets not configured");
    beginCrossfade(restart);
    if(nativeSlot == 10) leanBlend = modelProgress(model, frameStep);
    else if(nativeSlot == 11) leanBlend = 1.0 - modelProgress(model, frameStep);
    else leanBlend = 0.0;
    walkLegFix = nativeSlot == 1;
    float[] output = mesh.vertices();
    nativeRig.apply(model, output);
    applyCrossfade(output);
    mesh.update();
    previous = null;
    frame = 0;
  }

  void update(int slot, int frameStep, boolean restart) {
    Clip clip = switch(slot) {
      case 0, RoseFieldMod.PERCH -> wait;
      case 1 -> run;
      case 4 -> rise;
      case 5 -> land;
      case 8 -> hold;
      case 3 -> rescue;
      case 9 -> turn;
      case 10 -> lean;
      case 11 -> release;
      case 12 -> stoneView;
      case 13 -> stoneReact;
      default -> throw new IllegalArgumentException("Unsupported Rose slot " + slot);
    };
    boolean oneShot = slot != 0 && slot != 1 && (slot != 8 || holdAtEnd);
    int next = slot == RoseFieldMod.PERCH || restart || previous != clip ? 0 : oneShot
      ? Math.min(frame + frameStep, clip.count - 1) : (frame + frameStep) % clip.count;
    if(previous == clip && next == frame && blendLeft == 0) return;
    beginCrossfade(restart);
    float[] output = mesh.vertices();
    float[] p = clip.palettes;
    int base = next * JOINTS * STRIDE;
    for(int v = 0; v < source.length; v += 16) {
      float x = source[v], y = source[v + 1], z = source[v + 2];
      float nx = source[v + 4], ny = source[v + 5], nz = source[v + 6];
      float px = 0, py = 0, pz = 0, sx = 0, sy = 0, sz = 0;
      for(int i = v / 4; i < v / 4 + 4; i++) {
        float w = weights[i];
        if(w == 0) continue;
        int a = base + Byte.toUnsignedInt(joints[i]) * STRIDE;
        px += w * (p[a] * x + p[a+1] * y + p[a+2] * z + p[a+3]);
        py += w * (p[a+4] * x + p[a+5] * y + p[a+6] * z + p[a+7]);
        pz += w * (p[a+8] * x + p[a+9] * y + p[a+10] * z + p[a+11]);
        sx += w * (p[a+12] * nx + p[a+13] * ny + p[a+14] * nz);
        sy += w * (p[a+15] * nx + p[a+16] * ny + p[a+17] * nz);
        sz += w * (p[a+18] * nx + p[a+19] * ny + p[a+20] * nz);
      }
      float length = (float)Math.sqrt(sx*sx + sy*sy + sz*sz);
      if(!Float.isFinite(px) || !Float.isFinite(py) || !Float.isFinite(pz) || !Float.isFinite(length) || length < 1e-9f) {
        throw new IllegalArgumentException("Invalid skinned Rose vertex");
      }
      output[v] = px * HEIGHT;
      output[v + 1] = -py * HEIGHT;
      output[v + 2] = -pz * HEIGHT;
      output[v + 4] = sx / length;
      output[v + 5] = -sy / length;
      output[v + 6] = -sz / length;
    }
    applyCrossfade(output);
    mesh.update();
    previous = clip;
    frame = next;
  }

  int frame() { return frame; }

  void stonePosition(Vector3f position) {
    // LeftHand bind-space palm point, between the wrist and finger bases.
    int offset = (frame * JOINTS + 17) * STRIDE;
    float[] p = previous.palettes;
    float x = stonePalm.x, y = stonePalm.y, z = stonePalm.z;
    position.set(
      (p[offset] * x + p[offset + 1] * y + p[offset + 2] * z + p[offset + 3]) * HEIGHT,
      -(p[offset + 4] * x + p[offset + 5] * y + p[offset + 6] * z + p[offset + 7]) * HEIGHT,
      -(p[offset + 8] * x + p[offset + 9] * y + p[offset + 10] * z + p[offset + 11]) * HEIGHT);
    root.transform(position).add(root.transfer);
  }

  void queue(Model124 model) {
    GsGetLw(model.coord2_14, root);
    HdRenderContext.applyLegacyTmd(RENDERER.queueModel(object, root, QueuedModelTmd.class).texture(texture, 0), model);
  }

  void delete() {
    object.delete();
    texture.delete();
  }
}
