package legend.game.combat.hd;

import com.google.gson.JsonParser;
import legend.core.gpu.Rect4i;
import legend.core.gte.MV;
import legend.core.renderer.*;
import legend.game.combat.trellis.HdRenderContext;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.types.Model124;
import org.joml.Matrix3d;
import org.joml.Matrix4f;
import org.joml.Vector3d;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static legend.core.GameEngine.RENDERER;
import static legend.game.Graphics.GsGetLw;

/**
 * Built-in HD Urobolus (monster 332, {@code DRGN0/3469/32}, 24 parts): the owner-accepted Kindergarten model, skinned every
 * frame from the native part transforms through {@link UrobolusChainDriver} (Claude, 2026-12-10). Native animation, timing,
 * placement, effects and scripts are untouched; any load, identity or draw failure keeps the native model.
 */
final class UrobolusBattleHdModel implements HdBattleBody {
  static final String SOURCE_SHA = "ada38a1dd442c795e93b60505117b2744bb865883f35d7e24544a623ab2d3886";
  static final String NATIVE_SHA = "26a61726b4fba0c0283dd71664f82051050bff7275e87f73f88e803d6040f33f";
  private static final int WEIGHT_MAGIC = 0x52574754;
  /** Field Urobolus ({@code DRGN21/164/99}, 22 parts): battle part index of each field part (the field model has no tongue parts 2 and 4). */
  static final int[] FIELD_TO_BATTLE = {0, 1, 3, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23};
  /** Field native units, measured from the retail field and battle clips: mean body link 47.722 vs 1434.535, tail stub 14 vs 351. */
  static final double FIELD_TIP_BEHIND = 14, FIELD_NATIVE_PER_BATTLE = 47.722 / 1434.535;

  private final UrobolusChainDriver driver;
  private final float[] source;
  private final int[] influence;
  private final float[] weight;
  private final float[] affine, normal;
  private final Mesh mesh;
  private final int coveIndices;
  private final MeshObj object;
  private final Texture texture;
  private final MV root = new MV();
  private final Matrix4f world = new Matrix4f();
  private final Matrix3d part = new Matrix3d();
  private final Vector3d translation = new Vector3d();
  private final Matrix3d identity = new Matrix3d();
  private final Vector3d zero = new Vector3d();
  private final boolean field;
  /** Drawn frames (diagnostics). */
  long frames;

  UrobolusBattleHdModel(final Path dir) throws Exception {
    this(dir, false);
  }

  /** {@code field}: drive the same payload from the 22-part field model and draw through the field TMD path. */
  UrobolusBattleHdModel(final Path dir, final boolean field) throws Exception {
    this.field = field;
    final var manifest = JsonParser.parseString(Files.readString(dir.resolve("manifest.json"))).getAsJsonObject();
    HdBattleFiles.verify(dir, manifest, Set.of("mesh.trls", "basecolor.png", "weights.bin", "rig.json"));
    if(!SOURCE_SHA.equals(manifest.get("source_sha256").getAsString()) || !NATIVE_SHA.equals(manifest.get("native_sha256").getAsString())) {
      throw new IOException("Battle HD body is not the accepted Kindergarten Urobolus for the retail model");
    }
    this.driver = UrobolusChainDriver.load(Files.readAllBytes(dir.resolve("rig.json")));
    if(!SOURCE_SHA.equals(this.driver.sourceSha) || !NATIVE_SHA.equals(this.driver.nativeSha)) {
      throw new IOException("Urobolus rig identity mismatch");
    }
    if(field) {
      this.driver.nativeLayout(FIELD_TIP_BEHIND, FIELD_NATIVE_PER_BATTLE);
    }
    final var data = TrellisMeshData.decode(Files.readAllBytes(dir.resolve("mesh.trls")));
    final int count = data.vertices().length / 16;
    if(count != manifest.get("vertices").getAsInt() || data.indices().length / 3 != manifest.get("triangles").getAsInt()) {
      throw new IOException("Urobolus density mismatch");
    }
    final int joints = this.driver.bones.size();
    final var w = ByteBuffer.wrap(Files.readAllBytes(dir.resolve("weights.bin"))).order(ByteOrder.LITTLE_ENDIAN);
    if(w.remaining() != 20L + count * 32L || w.getInt() != WEIGHT_MAGIC || w.getInt() != 1 || w.getInt() != count || w.getInt() != 4 || w.getInt() != joints) {
      throw new IOException("Invalid Urobolus weights");
    }
    this.influence = new int[count * 4];
    this.weight = new float[count * 4];
    for(int i = 0; i < this.influence.length; i++) {
      this.influence[i] = w.getInt();
      if(this.influence[i] < 0 || this.influence[i] >= joints) {
        throw new IOException("Urobolus joint index outside the rig");
      }
    }
    for(int v = 0; v < count; v++) {
      float sum = 0;
      for(int k = 0; k < 4; k++) {
        final float value = w.getFloat();
        if(!Float.isFinite(value) || value < 0) {
          throw new IOException("Invalid Urobolus weight");
        }
        this.weight[v * 4 + k] = value;
        sum += value;
      }
      if(Math.abs(sum - 1) > 1e-5) {
        throw new IOException("Unnormalized Urobolus weights");
      }
    }
    this.source = data.vertices().clone();
    this.coveIndices = field ? 0 : this.driver.partitionCove(data.indices(), this.influence, this.weight);
    this.affine = new float[joints * 12];
    this.normal = new float[joints * 9];
    Texture loaded = null;
    Mesh made = null;
    try {
      final String name = field ? "Field Urobolus HD" : "Battle Urobolus HD";
      loaded = Texture.filteredPng(name + " base color", dir.resolve("basecolor.png"));
      if(field) {
        // The field TMD path draws triangles with adjacency, as the Feyrbrand field body does.
        final int[] indices = data.indices();
        final int[] adjacency = new int[indices.length * 2];
        for(int i = 0; i < indices.length; i++) {
          adjacency[i * 2] = indices[i];
          adjacency[i * 2 + 1] = indices[i];
        }
        made = RENDERER.api().makeMesh(name, VertexOrder.TRIANGLES_ADJACENCY, legend.game.combat.trellis.HdLighting.vertices(data), adjacency, true, false, null, BufferUsage.DYNAMIC);
      } else {
        made = RENDERER.api().makeMesh(name, VertexOrder.TRIANGLES, legend.game.combat.trellis.HdLighting.vertices(data), data.indices(), true, false, null, BufferUsage.DYNAMIC);
      }
      int offset = 0;
      final int[] sizes = {4, 3, 2, 1, 1, 4, 1};
      for(int i = 0; i < sizes.length; i++) {
        made.attribute(i, offset, sizes[i], 16);
        offset += sizes[i];
      }
      this.object = new MeshObj(name, new Mesh[] {made}, false);
      this.mesh = made;
      this.texture = loaded;
    } catch(final Throwable t) {
      if(made != null) {
        made.delete();
      }
      if(loaded != null) {
        loaded.delete();
      }
      throw t;
    }
  }

  @Override
  public boolean matches(final Model124 model) throws Exception {
    return model.modelParts_00.length == UrobolusChainDriver.PARTS && HdBattleFiles.fingerprint(model).equals(this.driver.fingerprint);
  }

  @Override
  public long propMask() {
    return 0L;
  }

  boolean supportsCove(final long mask) {
    return this.coveIndices > 0 && UrobolusChainDriver.isCove(mask);
  }

  @Override
  public boolean hasProp() {
    return false;
  }

  @Override
  public void queue(final Model124 model, final boolean useScissor, final Rect4i scissor, final boolean propVisible) {
    this.pose(model, this.mesh.vertices());
    this.mesh.update();
    GsGetLw(model.coord2_14, this.root);
    this.world.set(this.root).setTranslation(this.root.transfer);
    final var queued = legend.game.combat.trellis.HdLighting.queueStandard(RENDERER, this.object, this.world, this.root).texture(this.texture, 0).depthOffset(HdRenderContext.depthOffset(model));
    if(this.supportsCove(model.partInvisible_f4)) {
      queued.vertices(0, this.coveIndices);
    }
    if(useScissor) {
      queued.scissor(scissor);
    }
    this.frames++;
  }

  /** Field pose and upload, before the native draw is suppressed (a failure here leaves the native model drawn). */
  void updateField(final Model124 model) {
    if(!this.field) {
      throw new IllegalStateException("Battle Urobolus body drawn as a field body");
    }
    this.pose(model, this.mesh.vertices());
    this.mesh.update();
  }

  /** Field draw: the field TMD path, offsets and depth as {@code FeyrbrandFieldModel.queue}. */
  void queueField(final Model124 model) {
    GsGetLw(model.coord2_14, this.root);
    HdRenderContext.applyLegacyTmd(RENDERER.queueModel(this.object, this.root, QueuedModelTmd.class).texture(this.texture, 0), model);
    this.frames++;
  }

  /** Skins the rest mesh into {@code output} (model space, before the model's root transform) from the current native part transforms. */
  void pose(final Model124 model, final float[] output) {
    final int parts = this.field ? FIELD_TO_BATTLE.length : UrobolusChainDriver.PARTS;
    if(model.modelParts_00.length != parts || output.length != this.source.length) {
      throw new IllegalArgumentException("Wrong Urobolus layout");
    }
    if(this.field) {
      // Battle parts 2 and 4 (tongue) have no field counterpart and no HD bone; the driver never reads them.
      this.driver.part(2, this.identity, this.zero);
      this.driver.part(4, this.identity, this.zero);
    }
    for(int p = 0; p < parts; p++) {
      final var coord = model.modelParts_00[p].coord2_04.coord;
      this.part.set(coord);
      this.translation.set(coord.transfer);
      this.driver.part(this.field ? FIELD_TO_BATTLE[p] : p, this.part, this.translation);
    }
    this.driver.solve();
    this.skin(output);
  }

  void skin(final float[] output) {
    final int joints = this.driver.bones.size();
    for(int b = 0; b < joints; b++) {
      this.driver.nativeAffine(b, this.affine, b * 12);
      this.driver.nativeNormal(b, this.normal, b * 9);
    }
    final float[] s = this.source, a = this.affine, n = this.normal;
    for(int v = 0, o = 0; o < s.length; v++, o += 16) {
      final float x = s[o], y = s[o + 1], z = s[o + 2], nx = s[o + 4], ny = s[o + 5], nz = s[o + 6];
      float px = 0, py = 0, pz = 0, vx = 0, vy = 0, vz = 0;
      for(int k = 0; k < 4; k++) {
        final float w = this.weight[v * 4 + k];
        if(w == 0) {
          continue;
        }
        final int b = this.influence[v * 4 + k];
        final int ai = b * 12, ni = b * 9;
        px += w * (a[ai] * x + a[ai + 1] * y + a[ai + 2] * z + a[ai + 3]);
        py += w * (a[ai + 4] * x + a[ai + 5] * y + a[ai + 6] * z + a[ai + 7]);
        pz += w * (a[ai + 8] * x + a[ai + 9] * y + a[ai + 10] * z + a[ai + 11]);
        vx += w * (n[ni] * nx + n[ni + 1] * ny + n[ni + 2] * nz);
        vy += w * (n[ni + 3] * nx + n[ni + 4] * ny + n[ni + 5] * nz);
        vz += w * (n[ni + 6] * nx + n[ni + 7] * ny + n[ni + 8] * nz);
      }
      final float length = (float)Math.sqrt(vx * vx + vy * vy + vz * vz);
      if(!Float.isFinite(px) || !Float.isFinite(py) || !Float.isFinite(pz) || !Float.isFinite(length) || length < 1e-9f) {
        throw new IllegalArgumentException("Invalid skinned Urobolus vertex");
      }
      output[o] = px;
      output[o + 1] = py;
      output[o + 2] = pz;
      output[o + 4] = vx / length;
      output[o + 5] = vy / length;
      output[o + 6] = vz / length;
    }
  }

  @Override
  public void delete() {
    this.object.delete();
    this.texture.delete();
  }
}
