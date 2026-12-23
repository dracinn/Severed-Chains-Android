package legend.game.combat.hd;

import com.google.gson.JsonParser;
import legend.core.gpu.Rect4i;
import legend.core.gte.MV;
import legend.core.renderer.*;
import legend.game.combat.trellis.HdRenderContext;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.submap.dartfield.DartFieldSkin;
import legend.game.submap.fieldparty.BattleAnimationCorrection;
import legend.game.submap.fieldparty.BattleTimingTrace;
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
  private final BattleAnimationCorrection.Replay replay;
  private final legend.game.devbridge.LiveTarget live;
  private Model124 drawing;
  private final MV root = new MV();
  private final Matrix4f world = new Matrix4f();

  private boolean replayWeapon(final Matrix4f weaponWorld) {
    return this.replay.applyWeaponV2(this.drawing, this.skin, this.root, weaponWorld, BattleAnimationCorrection.DART_V2_RIGHT_HAND_ROLE);
  }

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
        madeSword = HdBattleProp.preferred(swordDir, manifest.get("native_sha256").getAsString(), SWORD_PART, bind.get("scale").getAsFloat());
      }
      loaded = Texture.filteredPng("Battle Dart base color", body.resolve("basecolor.png"));
      made = RENDERER.api().makeMesh("Battle Dart HD", VertexOrder.TRIANGLES, legend.game.combat.trellis.HdLighting.vertices(data), data.indices(), true, false, null, BufferUsage.DYNAMIC);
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
    final String nativeSha = manifest.get("native_sha256").getAsString();
    final BattleAnimationCorrection.WeaponIdentity weaponIdentity = this.sword != null && this.sword.isRigidPart()
      ? new BattleAnimationCorrection.WeaponIdentity(this.sword.propName(), this.sword.manifestSha())
      : null;
    BattleAnimationCorrection.Replay installed = BattleAnimationCorrection.installV2Replay(this.skin, "Dart", DartFieldSkin.SOURCE_SHA, nativeSha, weaponIdentity, true);
    if(legend.game.devbridge.DevBridge.ON) {
      installed = (installed == null ? BattleAnimationCorrection.Replay.empty() : installed).enableLiveV2(this.skin);
      this.live = new legend.game.devbridge.LiveTarget(
        "Dart", 0, 2, this.fingerprint, NATIVE_PARTS, DartFieldSkin.SOURCE_SHA, nativeSha,
        this.sword != null, this.sword != null && this.sword.isRigidPart(),
        BattleAnimationCorrection.RigSchema.forV2(this.skin), weaponIdentity, installed,
        () -> BattleAnimationCorrection.captureV2Pose(this.skin)
      );
    } else {
      this.live = null;
    }
    this.replay = installed;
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
    this.drawing = model;
    if(legend.game.devbridge.DevBridge.ON) {
      this.live.beginDraw(model);
    }
    if(BattleTimingTrace.ON) {
      BattleTimingTrace.record(0, model);
    }
    if(legend.game.devbridge.DevBridge.ON) {
      legend.game.devbridge.BattleDrawPublisher.publish(0, "Dart", 2, this.fingerprint, NATIVE_PARTS, model, this.sword != null, this.sword != null && this.sword.isRigidPart(), this.live);
    }
    GsGetLw(model.coord2_14, this.root);
    if(BattleAnimationCorrection.TRACE) {
      BattleAnimationCorrection.recordRoot(this.root);
    }
    this.skin.apply(model, this.mesh.vertices());
    if(legend.game.devbridge.DevBridge.ON) {
      this.live.afterApply();
    }
    this.mesh.update();
    this.world.set(this.root).setTranslation(this.root.transfer);
    final var queued = legend.game.combat.trellis.HdLighting.queueStandard(RENDERER, this.object, this.world, this.root).texture(this.texture, 0).depthOffset(HdRenderContext.depthOffset(model));
    if(useScissor) {
      queued.scissor(scissor);
    }
    if(this.sword != null && propVisible) {
      this.sword.queue(model, useScissor, scissor, this.replay == null ? null : this::replayWeapon);
    }
  }

  @Override
  public void delete() {
    if(this.live != null) {
      this.live.close();
    }
    if(this.sword != null) {
      this.sword.delete();
    }
    this.object.delete();
    this.texture.delete();
  }
}
