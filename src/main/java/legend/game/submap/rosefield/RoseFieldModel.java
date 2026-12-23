package legend.game.submap.rosefield;

import com.google.gson.JsonParser;
import legend.core.gte.MV;
import legend.core.renderer.*;
import legend.game.combat.trellis.TrellisMeshData;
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

  RoseFieldModel(Path assets, boolean crouch, boolean holdAtEnd, boolean model5, boolean model6) throws Exception {
    this.holdAtEnd = holdAtEnd;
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
    var data = TrellisMeshData.read(assets.resolve("mesh.trls"));
    source = data.vertices();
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
        source.clone(), adjacency, true, false, null, BufferUsage.DYNAMIC);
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

  void update(int slot, int frameStep, boolean restart) {
    Clip clip = switch(slot) {
      case 0 -> wait;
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
    int next = restart || previous != clip ? 0 : oneShot
      ? Math.min(frame + frameStep, clip.count - 1) : (frame + frameStep) % clip.count;
    if(previous == clip && next == frame) return;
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
    mesh.update();
    previous = clip;
    frame = next;
  }

  int frame() { return frame; }

  void stonePosition(Vector3f position) {
    // LeftHand bind-space palm point, between the wrist and finger bases.
    int offset = (frame * JOINTS + 17) * STRIDE;
    float[] p = previous.palettes;
    float x = 0.254f, y = 0.522f, z = 0.053f;
    position.set(
      (p[offset] * x + p[offset + 1] * y + p[offset + 2] * z + p[offset + 3]) * HEIGHT,
      -(p[offset + 4] * x + p[offset + 5] * y + p[offset + 6] * z + p[offset + 7]) * HEIGHT,
      -(p[offset + 8] * x + p[offset + 9] * y + p[offset + 10] * z + p[offset + 11]) * HEIGHT);
    root.transform(position).add(root.transfer);
  }

  void queue(Model124 model) {
    GsGetLw(model.coord2_14, root);
    RENDERER.queueModel(object, root, QueuedModelTmd.class).texture(texture, 0)
      .screenspaceOffset(GPU.getOffsetX() + GTE.getScreenOffsetX() - 184, GPU.getOffsetY() + GTE.getScreenOffsetY() - 120)
      .depthOffset(model.zOffset_a0 * 4).usePs1Depth(model.usePs1Depth);
  }

  void delete() {
    object.delete();
    texture.delete();
  }
}
