package legend.game.combat.hd;

import com.google.gson.JsonParser;
import legend.core.gpu.Rect4i;
import legend.core.gte.MV;
import legend.core.renderer.*;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.submap.dartfield.DartFieldSkin;
import legend.game.types.Model124;
import org.joml.Matrix4f;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static legend.core.GameEngine.RENDERER;
import static legend.game.Graphics.GsGetLw;

/**
 * Battle Dart built from the ACCEPTED field model (Dart_Overworld_Master.glb) and, optionally, the accepted Tripo sword (Claude, 2026-11-23).
 * Body: the field role skin (DartFieldSkin, 15 roles) driven by the native 17-part battle Dart through native_drivers, from tools/fieldintake/prepare_dart_battle_bind.py.
 * Sword: rigid prop in the native part-14 frame (prepare_dart_battle_sword.py). Native animation, timing and effects are untouched.
 */
final class DartBattleHdModel implements HdBattleBody {
  static final int NATIVE_PARTS = 17;
  static final int SWORD_PART = 14;
  private final Mesh mesh;
  private final MeshObj object;
  private final Texture texture;
  private final DartFieldSkin skin;
  private final String fingerprint;
  private final HdBattleProp sword;
  private final MV root = new MV();
  private final Matrix4f world = new Matrix4f();

  DartBattleHdModel(final Path body, final Path swordDir) throws Exception {
    final var manifest = JsonParser.parseString(Files.readString(body.resolve("manifest.json"))).getAsJsonObject();
    HdBattleFiles.verify(body, manifest, Set.of("mesh.trls", "native-weights.bin", "bind.json"));
    if(!DartFieldSkin.SOURCE_SHA.equals(manifest.get("source_sha256").getAsString())) {
      throw new IOException("Battle HD body is not the accepted field Dart");
    }
    for(final var t : manifest.getAsJsonArray("textures")) {
      final var item = t.getAsJsonObject();
      if(!HdBattleFiles.hash(body.resolve(item.get("file").getAsString())).equals(item.get("sha256").getAsString())) {
        throw new IOException("Battle HD texture hash mismatch");
      }
    }
    final var bind = JsonParser.parseString(Files.readString(body.resolve("bind.json"))).getAsJsonObject();
    if(bind.get("native_parts").getAsInt() != NATIVE_PARTS || !bind.get("native_sha256").getAsString().equals(manifest.get("native_sha256").getAsString())) {
      throw new IOException("Battle HD bind is not for the 17-part battle Dart");
    }
    this.fingerprint = bind.get("native_fingerprint").getAsString();
    final var data = TrellisMeshData.read(body.resolve("mesh.trls"));
    if(data.vertices().length / 16 != manifest.get("indexed_vertices").getAsInt() || data.indices().length / 3 != manifest.get("triangles").getAsInt()) {
      throw new IOException("Battle HD density mismatch");
    }
    this.skin = new DartFieldSkin(data.vertices(), body);
    this.skin.setPoseIdentity("dartbattle", manifest.get("native_sha256").getAsString());
    Texture loaded = null;
    Mesh made = null;
    HdBattleProp madeSword = null;
    try {
      if(swordDir != null) {
        madeSword = new HdBattleProp(swordDir, manifest.get("native_sha256").getAsString(), SWORD_PART);
      }
      loaded = Texture.filteredPng("Battle Dart base color", body.resolve("basecolor.png"));
      made = RENDERER.api().makeMesh("Battle Dart HD", VertexOrder.TRIANGLES, data.vertices(), data.indices(), true, false, null, BufferUsage.DYNAMIC);
      int offset = 0;
      final int[] sizes = {4, 3, 2, 1, 1, 4, 1};
      for(int i = 0; i < sizes.length; i++) {
        made.attribute(i, offset, sizes[i], 16);
        offset += sizes[i];
      }
      this.object = new MeshObj("Battle Dart HD", new Mesh[] {made}, false);
      this.mesh = made;
      this.texture = loaded;
      this.sword = madeSword;
    } catch(final Throwable t) {
      if(madeSword != null) {
        madeSword.delete();
      }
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
    return model.modelParts_00.length == NATIVE_PARTS && HdBattleFiles.fingerprint(model).equals(this.fingerprint);
  }

  @Override
  public long propMask() {
    return 1L << SWORD_PART;
  }

  @Override
  public boolean hasProp() {
    return this.sword != null;
  }

  @Override
  public void queue(final Model124 model, final boolean useScissor, final Rect4i scissor, final boolean propVisible) {
    this.skin.apply(model, this.mesh.vertices());
    this.mesh.update();
    GsGetLw(model.coord2_14, this.root);
    this.world.set(this.root).setTranslation(this.root.transfer);
    final var queued = RENDERER.queueModel(this.object, this.world, QueuedModelStandard.class).texture(this.texture, 0).depthOffset(model.zOffset_a0 * 4);
    if(useScissor) {
      queued.scissor(scissor);
    }
    if(this.sword != null && propVisible) {
      this.sword.queue(model, useScissor, scissor);
    }
  }

  @Override
  public void delete() {
    if(this.sword != null) {
      this.sword.delete();
    }
    this.object.delete();
    this.texture.delete();
  }
}
