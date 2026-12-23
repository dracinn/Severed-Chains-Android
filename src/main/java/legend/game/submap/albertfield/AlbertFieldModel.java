package legend.game.submap.albertfield;

import com.google.gson.JsonParser;
import legend.core.gte.MV;
import legend.core.renderer.*;
import legend.game.combat.trellis.HdRenderContext;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.submap.feyrbrand.FeyrbrandFieldModel;
import legend.game.types.Model124;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static legend.core.GameEngine.*;
import static legend.game.Graphics.GsGetLw;

/**
 * Samples prepared authored joint palettes (tools/albertfield/prepare.py) and CPU-skins Albert and his sceptre.
 * The sceptre is a second mesh already baked into Albert's bind space and bound to the RightHand joint, so both
 * parts use the same palette stream and cannot drift apart.
 */
final class AlbertFieldModel {
  static final String VERSION_BASELINE = "affcef0cba71819515fdf05521c1fedb1d7a92f0";
  /** Clip names in payload order; also the index into the draw counters. */
  static final int[] TURN_ANGLES = {30, 60, 90, 135, 180};
  /** Clip names in payload order; also the index into the draw counters. Turns are named turnL<angle> / turnR<angle>. */
  static final List<String> CLIPS = clipNames();
  private static final Set<String> ONE_SHOT = oneShots();
  static final String RUN_CLIP = "slot2_run";
  private static final Set<String> FILES = files();

  private static List<String> clipNames() {
    var names = new java.util.ArrayList<>(List.of("slot0", "slot1_walk", "slot5", "slot6", "slot7", "slot8", "slot10"));
    for(int angle : TURN_ANGLES) { names.add("turnL" + angle); names.add("turnR" + angle); }
    names.add(RUN_CLIP);
    return List.copyOf(names);
  }

  private static Set<String> oneShots() {
    var names = new java.util.HashSet<>(Set.of("slot5", "slot6", "slot7", "slot10"));
    for(var name : clipNames()) if(name.startsWith("turn")) names.add(name);
    return Set.copyOf(names);
  }

  private static Set<String> files() {
    var names = new java.util.HashSet<>(Set.of("mesh.trls", "weights.bin", "basecolor.png", "sceptre.trls", "sceptre_weights.bin", "sceptre.png"));
    for(var name : clipNames()) if(!RUN_CLIP.equals(name)) names.add(name + ".bin");
    return Set.copyOf(names);
  }
  /** Profiling counters (nanoseconds and calls) for CPU skinning and queueing, reported in the AlbertField summary. */
  static volatile long skinNanos, skinCalls, queueNanos, queueCalls, bodyVerts, spearVerts;
  private static final int RATE = 60, STRIDE = 21;
  /** Native standing body (without the native sceptre) spans 89.45 units; native soles sit 1.4 units below the actor origin. */
  private static final float HEIGHT = 89.45f, FOOT = 1.4f;

  record Clip(int count, float[] palettes) { }

  /** One skinned mesh (body or sceptre). */
  private static final class Part {
    final float[] source;
    final byte[] joints;
    final float[] weights;
    final Mesh mesh;
    final MeshObj object;
    final Texture texture;
    final MV root = new MV();

    Part(String name, Path trls, Path skin, Path png, int jointCount) throws Exception {
      var data = TrellisMeshData.read(trls);
      source = data.vertices();
      joints = new byte[source.length / 4];
      weights = new float[joints.length];
      var bytes = bytes(skin);
      if(bytes.remaining() != joints.length * 5) throw new IOException("Invalid " + name + " skin length");
      bytes.get(joints);
      bytes.asFloatBuffer().get(weights);
      for(int v = 0; v < weights.length; v += 4) {
        float sum = 0;
        for(int i = v; i < v + 4; i++) {
          if(Byte.toUnsignedInt(joints[i]) >= jointCount || !Float.isFinite(weights[i]) || weights[i] < 0) {
            throw new IOException("Invalid " + name + " influence");
          }
          sum += weights[i];
        }
        if(Math.abs(sum - 1) > 0.000002f) throw new IOException("Unnormalized " + name + " weights");
      }
      var adjacency = new int[data.indices().length * 2];
      for(int i = 0; i < data.indices().length; i++) adjacency[i * 2] = adjacency[i * 2 + 1] = data.indices()[i];
      Texture loaded = null;
      Mesh made = null;
      try {
        loaded = Texture.filteredPng("Albert HD field " + name + " base color", png);
        made = RENDERER.api().makeMesh("Albert HD field " + name, VertexOrder.TRIANGLES_ADJACENCY,
          legend.game.combat.trellis.HdLighting.vertices(source.clone()), adjacency, true, false, null, BufferUsage.DYNAMIC);
        int[] sizes = {4, 3, 2, 1, 1, 4, 1};
        int offset = 0;
        for(int i = 0; i < sizes.length; i++) {
          made.attribute(i, offset, sizes[i], 16);
          offset += sizes[i];
        }
        object = new MeshObj("Albert HD field " + name, new Mesh[]{made}, false);
        texture = loaded;
        mesh = made;
      } catch(Throwable error) {
        if(made != null) made.delete();
        if(loaded != null) loaded.delete();
        throw error;
      }
    }

    void skin(float[] p, int base) {
      float[] output = mesh.vertices();
      for(int v = 0; v < source.length; v += 16) {
        float x = source[v], y = source[v + 1], z = source[v + 2];
        float nx = source[v + 4], ny = source[v + 5], nz = source[v + 6];
        float px = 0, py = 0, pz = 0, sx = 0, sy = 0, sz = 0;
        for(int i = v / 4; i < v / 4 + 4; i++) {
          float w = weights[i];
          if(w == 0) continue;
          int a = base + Byte.toUnsignedInt(joints[i]) * STRIDE;
          px += w * (p[a] * x + p[a + 1] * y + p[a + 2] * z + p[a + 3]);
          py += w * (p[a + 4] * x + p[a + 5] * y + p[a + 6] * z + p[a + 7]);
          pz += w * (p[a + 8] * x + p[a + 9] * y + p[a + 10] * z + p[a + 11]);
          sx += w * (p[a + 12] * nx + p[a + 13] * ny + p[a + 14] * nz);
          sy += w * (p[a + 15] * nx + p[a + 16] * ny + p[a + 17] * nz);
          sz += w * (p[a + 18] * nx + p[a + 19] * ny + p[a + 20] * nz);
        }
        float length = (float)Math.sqrt(sx * sx + sy * sy + sz * sz);
        if(!Float.isFinite(px) || !Float.isFinite(py) || !Float.isFinite(pz) || !Float.isFinite(length) || length < 1e-9f) {
          throw new IllegalArgumentException("Invalid skinned Albert vertex");
        }
        output[v] = px * HEIGHT;
        output[v + 1] = -py * HEIGHT + FOOT;
        output[v + 2] = -pz * HEIGHT;
        output[v + 4] = sx / length;
        output[v + 5] = -sy / length;
        output[v + 6] = -sz / length;
      }
      mesh.update();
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

  private final Map<String, Clip> clips = new HashMap<>();
  private final Part body, sceptre;
  private String previous;
  private int frame = -1;

  /** Checks every payload hash against the manifest; the mod separately checks source and native identity. */
  static com.google.gson.JsonObject verify(Path assets) throws Exception {
    var manifest = JsonParser.parseString(Files.readString(assets.resolve("manifest.json"))).getAsJsonObject();
    var files = manifest.getAsJsonObject("files");
    if(manifest.get("version").getAsInt() != 1 || !"albert".equals(manifest.get("character").getAsString()) ||
      !VERSION_BASELINE.equals(manifest.get("baseline_commit").getAsString()) || !files.keySet().containsAll(FILES) ||
      files.size() != FILES.size() + (files.has(RUN_CLIP + ".bin") ? 1 : 0)) {
      throw new IOException("Unexpected Albert field manifest");
    }
    for(String name : files.keySet()) {
      if(!FeyrbrandFieldModel.hash(assets.resolve(name)).equals(files.get(name).getAsString())) {
        throw new IOException("Modified Albert field payload " + name);
      }
    }
    return manifest;
  }

  AlbertFieldModel(Path assets) throws Exception {
    this(assets, true);
  }

  AlbertFieldModel(Path assets, boolean includeSceptre) throws Exception {
    var manifest = verify(assets);
    int joints = manifest.get("joints").getAsInt();
    for(String name : CLIPS) {
      if(manifest.getAsJsonObject("files").has(name + ".bin")) {
        clips.put(name, load(assets.resolve(name + ".bin"), joints));
      }
    }
    Part made = null;
    try {
      made = new Part("body", assets.resolve("mesh.trls"), assets.resolve("weights.bin"), assets.resolve("basecolor.png"), joints);
      sceptre = includeSceptre ? new Part("sceptre", assets.resolve("sceptre.trls"), assets.resolve("sceptre_weights.bin"), assets.resolve("sceptre.png"), joints) : null;
      body = made;
    } catch(Throwable error) {
      if(made != null) made.delete();
      throw error;
    }
  }

  boolean hasRun() {
    return clips.containsKey(RUN_CLIP);
  }

  private static Clip load(Path path, int joints) throws IOException {
    var data = bytes(path);
    if(data.remaining() < 12 || data.getInt() != RATE || data.getInt() != joints) throw new IOException("Invalid Albert clip header");
    int count = data.getInt();
    if(count <= 0 || data.remaining() != (long)count * joints * STRIDE * Float.BYTES) throw new IOException("Invalid Albert clip length");
    var palettes = new float[count * joints * STRIDE];
    data.asFloatBuffer().get(palettes);
    for(float value : palettes) if(!Float.isFinite(value)) throw new IOException("Nonfinite Albert palette");
    return new Clip(count, palettes);
  }

  private static ByteBuffer bytes(Path path) throws IOException {
    return ByteBuffer.wrap(Files.readAllBytes(path)).order(ByteOrder.LITTLE_ENDIAN);
  }

  /** Advances (or restarts) the named clip. Loops wrap; one-shots hold their final sample. */
  void update(String name, int frameStep, boolean restart) {
    var clip = clips.get(name);
    var old = previous == null ? null : clips.get(previous);
    boolean oneShot = ONE_SHOT.contains(name);
    int next;
    if(restart || old == null) next = 0;
    else if(old != clip) next = 0;
    else next = oneShot ? Math.min(frame + frameStep, clip.count - 1) : (frame + frameStep) % clip.count;
    if(old == clip && next == frame) return;
    int base = next * clip.palettes.length / clip.count;
    skinBoth(clip, base);
    previous = name;
    frame = next;
  }

  private void skinBoth(Clip clip, int base) {
    long t = System.nanoTime();
    body.skin(clip.palettes, base);
    if(sceptre != null) sceptre.skin(clip.palettes, base);
    skinNanos += System.nanoTime() - t;
    skinCalls++;
    bodyVerts = body.source.length / 16;
    spearVerts = sceptre == null ? 0 : sceptre.source.length / 16;
  }

  /** Shows the sample at `progress` (0..1) of a clip; used by turns so the legs follow the native rotation exactly. */
  void updateAt(String name, float progress) {
    var clip = clips.get(name);
    int next = Math.max(0, Math.min(clip.count - 1, Math.round(progress * (clip.count - 1))));
    if(clips.get(previous == null ? name : previous) == clip && next == frame) return;
    int base = next * clip.palettes.length / clip.count;
    skinBoth(clip, base);
    previous = name;
    frame = next;
  }

  int frame() { return frame; }

  void queue(Model124 model) {
    long t = System.nanoTime();
    body.queue(model);
    if(sceptre != null) sceptre.queue(model);
    queueNanos += System.nanoTime() - t;
    queueCalls++;
  }

  void delete() {
    body.delete();
    if(sceptre != null) sceptre.delete();
  }
}
