package legend.game.combat.trellis;

import com.google.gson.JsonParser;
import legend.core.gpu.Rect4i;
import legend.core.gte.MV;
import legend.core.renderer.*;
import legend.game.types.Model124;
import org.joml.Matrix4f;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static legend.core.GameEngine.RENDERER;
import static legend.game.Graphics.GsGetLw;

/** Opt-in combat probe with an optional provisional CPU skinning derivative. */
public final class TrellisBattleModel {
  public static final String MASTER_SHA = "2765383fde2034b49cd7182e9c9047370bcab6c4fb9d0e6e638849e784f089df";
  private final MeshObj object;
  private final Texture texture;
  private final Matrix4f alignment;
  private final Matrix4f world = new Matrix4f();
  private final MV root = new MV();
  private final Mesh mesh;
  private final TrellisSkin skin;
  public static volatile float skinMotion;
  public static volatile long queuedFrames;
  /** Opt-in benchmark telemetry. Timings are CPU wall time, not GPU completion. */
  private static final boolean PROFILE = Boolean.getBoolean("dart.trellis.profile");
  public static volatile long lastSkinNanos, lastUploadNanos, vertexBytes, indexBytes;
  public static volatile long modelsCreated, modelsDeleted;
  /** Immutable telemetry snapshot for the opt-in real-battle test. */
  public record Pose(float x, float y, float z, int keyframe) { }
  public static volatile Pose lastPose;

  public TrellisBattleModel(final Path folder) throws Exception {
    final var manifest = JsonParser.parseString(Files.readString(folder.resolve("manifest.json"))).getAsJsonObject();
    if(!MASTER_SHA.equals(manifest.get("master_sha256").getAsString())
      || !"affcef0cba71819515fdf05521c1fedb1d7a92f0".equals(manifest.get("baseline_commit").getAsString())) {
      throw new IOException("Unapproved master or incompatible baseline");
    }
    final Path master=Path.of(System.getProperty("dart.trellis.master", "../../AI_Models/Dart_TRELLIS_Master.glb"));
    if(!HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(master))).equals(MASTER_SHA)) {
      throw new IOException("Approved GLB hash mismatch");
    }
    final TrellisMeshData data;
    if(manifest.has("geometry_derivative")) {
      final var derivative = manifest.getAsJsonObject("geometry_derivative");
      if(!MASTER_SHA.equals(derivative.get("parent_master_sha256").getAsString())) throw new IOException("Wrong derivative parent");
      final Path geometry = folder.resolve(derivative.get("file").getAsString()).toAbsolutePath().normalize();
      if(!geometry.getParent().equals(folder.toAbsolutePath().normalize())) throw new IOException("Derivative must be inside its asset folder");
      if(!HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(geometry)))
        .equals(derivative.get("sha256").getAsString())) throw new IOException("Derivative geometry hash mismatch");
      if(derivative.get("triangles").getAsInt() != 75000) throw new IOException("Unexpected derivative triangle target");
      data = TrellisMeshData.importGlb(geometry, derivative.get("vertices").getAsInt(), 75000);
    } else data = TrellisMeshData.importApprovedGlb(master);
    if(!HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(folder.resolve("basecolor_opaque.png"))))
      .equals(manifest.get("opaque_basecolor_sha256").getAsString())) {
      throw new IOException("Prepared base color hash mismatch");
    }
    final float height = Float.parseFloat(System.getProperty("dart.trellis.height", "1300"));
    final float yaw = Float.parseFloat(System.getProperty("dart.trellis.yawDegrees", "0"));
    if(!Float.isFinite(height) || height <= 0 || !Float.isFinite(yaw)) throw new IOException("Invalid alignment");
    // glTF +Y up/+Z forward -> battle -Y up/-Z forward; determinant stays positive.
    this.alignment = new Matrix4f().rotateY((float)Math.toRadians(yaw)).rotateX((float)Math.PI)
      .scale(height / (data.maxY() - data.minY())).translate(0, -data.minY(), 0);
    // glTF OPAQUE ignores image alpha. The untouched decoded PNG is also retained.
    this.texture = Texture.filteredPng("Approved TRELLIS base color", folder.resolve("basecolor_opaque.png"));
    // A reduced derivative uses the accepted rig's original scale, not its
    // slightly changed extremal vertices. The default master path is unchanged.
    final float bindMinY = manifest.has("geometry_derivative") ? manifest.getAsJsonArray("bounds_min").get(1).getAsFloat() : data.minY();
    final float bindMaxY = manifest.has("geometry_derivative") ? manifest.getAsJsonArray("bounds_max").get(1).getAsFloat() : data.maxY();
    this.skin=Boolean.getBoolean("dart.trellis.skin")?new TrellisSkin(data.vertices(),folder.resolve("rig/bind.json"),bindMinY,bindMaxY):null;
    this.mesh = RENDERER.api().makeMesh("Approved TRELLIS Dart", VertexOrder.TRIANGLES,
      HdLighting.vertices(data), data.indices(), true, false, null, skin==null?BufferUsage.STATIC:BufferUsage.DYNAMIC);
    final int[] sizes = {4, 3, 2, 1, 1, 4, 1};
    int offset = 0;
    for(int i = 0; i < sizes.length; i++) { mesh.attribute(i, offset, sizes[i], 16); offset += sizes[i]; }
    this.object = new MeshObj("Approved TRELLIS Dart", new Mesh[] {mesh}, true);
    if(PROFILE) {
      vertexBytes = (long)data.vertices().length * Float.BYTES;
      indexBytes = (long)data.indices().length * Integer.BYTES;
      modelsCreated++;
    }
  }

  public void queue(final Model124 model, final boolean useScissor, final Rect4i scissor) {
    GsGetLw(model.coord2_14, this.root);
    this.world.set(this.root).setTranslation(this.root.transfer);
    if(skin==null)this.world.mul(this.alignment);
    else {
      final long start = PROFILE ? System.nanoTime() : 0;
      skin.apply(model,mesh.vertices());
      final long skinned = PROFILE ? System.nanoTime() : 0;
      mesh.update();
      if(PROFILE) {
        lastSkinNanos = skinned - start;
        lastUploadNanos = System.nanoTime() - skinned;
      }
      skinMotion=Math.max(skinMotion,skin.maxDisplacement);
    }
    lastPose = new Pose(this.root.transfer.x, this.root.transfer.y, this.root.transfer.z, model.currentKeyframe_94);
    final var queued = HdLighting.queueStandard(RENDERER, this.object, this.world, this.root)
      .texture(this.texture, 0).depthOffset(HdRenderContext.depthOffset(model));
    if(useScissor) queued.scissor(scissor);
    queuedFrames++;
  }

  public void delete() {
    this.object.delete(); this.texture.delete();
    if(PROFILE) modelsDeleted++;
  }
}
