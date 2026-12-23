package legend.game.submap.dartfield;

import com.google.gson.JsonParser;
import legend.core.gte.MV;
import legend.core.renderer.*;
import legend.game.combat.trellis.HdRenderContext;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.types.Model124;
import org.joml.Matrix3f;
import org.joml.Vector3f;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static legend.core.GameEngine.*;
import static legend.game.Graphics.GsGetLw;

/**
 * HD replacement for the native sword subset of Dart's sword form (part 6 of DRGN21 model bc8f23c5): a rigid prop baked with its blade on the local Z
 * axis and drawn as partWorld * T(centre_native) * Rz(roll) with the part's own transform, so the native animation moves it exactly like the sword it replaces.
 * Payload from tools/fieldintake/prepare_dart_sword.py (hash and identity checked). Opt-in: -Ddartfield.swordProp=&lt;payload dir&gt;; review override
 * -Ddartfield.swordPropRoll=&lt;degrees about the blade axis&gt;.
 */
public final class DartFieldSwordProp {
  private final MeshObj object;
  private final Texture texture;
  private final MV world = new MV();
  private final float centreX, centreY, roll;
  public long queuedFrames;

  public DartFieldSwordProp(final Path dir, final String nativeSha) throws Exception {
    final var m = JsonParser.parseString(Files.readString(dir.resolve("manifest.json"))).getAsJsonObject();
    if(m.get("version").getAsInt() != 1 || !nativeSha.equals(m.get("native_sha256").getAsString()) || !"affcef0cba71819515fdf05521c1fedb1d7a92f0".equals(m.get("baseline_commit").getAsString()) || m.get("native_part").getAsInt() != 6) {
      throw new IllegalArgumentException("Sword prop identity mismatch");
    }
    final var files = m.getAsJsonObject("files");
    if(!files.keySet().equals(Set.of("mesh.trls", "basecolor.png", "attach.json"))) {
      throw new IllegalArgumentException("Sword prop file contract");
    }
    for(final var name : files.keySet()) {
      if(!DartFieldModel.hash(dir.resolve(name)).equals(files.get(name).getAsString())) {
        throw new IllegalArgumentException("Sword prop hash mismatch: " + name);
      }
    }
    final var attach = JsonParser.parseString(Files.readString(dir.resolve("attach.json"))).getAsJsonObject();
    final var centre = attach.getAsJsonArray("centre_native");
    this.centreX = centre.get(0).getAsFloat();
    this.centreY = centre.get(1).getAsFloat();
    final String rollOverride = System.getProperty("dartfield.swordPropRoll");
    this.roll = rollOverride != null ? Float.parseFloat(rollOverride) : attach.get("roll_degrees").getAsFloat();
    final var data = TrellisMeshData.read(dir.resolve("mesh.trls"));
    if(data.vertices().length != m.get("vertices").getAsInt() * 16 || data.indices().length != m.get("triangles").getAsInt() * 3) {
      throw new IllegalArgumentException("Sword prop density mismatch");
    }
    Texture loaded = null;
    Mesh made = null;
    try {
      loaded = Texture.filteredPng("Dart sword prop", dir.resolve("basecolor.png"));
      final int[] adjacency = new int[data.indices().length * 2];
      for(int i = 0; i < data.indices().length; i++) {
        adjacency[i * 2] = adjacency[i * 2 + 1] = data.indices()[i];
      }
      made = RENDERER.api().makeMesh("Dart sword prop", VertexOrder.TRIANGLES_ADJACENCY, legend.game.combat.trellis.HdLighting.vertices(data), adjacency, true, false, null, BufferUsage.STATIC);
      int offset = 0;
      final int[] sizes = {4, 3, 2, 1, 1, 4, 1};
      for(int i = 0; i < sizes.length; i++) {
        made.attribute(i, offset, sizes[i], 16);
        offset += sizes[i];
      }
      this.object = new MeshObj("Dart sword prop", new Mesh[] {made}, false);
      this.texture = loaded;
    } catch(final Throwable e) {
      if(made != null) {
        made.delete();
      }
      if(loaded != null) {
        loaded.delete();
      }
      throw e;
    }
  }

  /** The handle's centre line in native part 6. */
  org.joml.Vector2f centre() {
    return new org.joml.Vector2f(this.centreX, this.centreY);
  }

  public void queue(final Model124 model) {
    this.queue(model, null);
  }

  /** delta: the HD Pose Editor's rigid correction of the holding hand (model frame); the prop follows the corrected hand. */
  public void queue(final Model124 model, final DartFieldSkin.HandDelta delta) {
    DartFieldMod.invalidateNativeCoordinates(model);
    GsGetLw(model.modelParts_00[6].coord2_04, this.world);
    final Matrix3f part = new Matrix3f(this.world);
    final Vector3f origin = new Vector3f(this.world.transfer);
    final Vector3f offset = new Vector3f(this.centreX, this.centreY, 0);
    part.transform(offset);
    final Matrix3f local = new Matrix3f(part).mul(new Matrix3f().rotationZ((float)Math.toRadians(this.roll)));
    this.world.set(local);
    this.world.transfer.set(origin).add(offset);
    if(delta != null) {
      final MV rootWorld = new MV();
      GsGetLw(model.coord2_14, rootWorld);
      final Matrix3f rr = new Matrix3f(rootWorld);
      final Matrix3f rrInv = new Matrix3f(rr).invert();
      final Vector3f rt = new Vector3f(rootWorld.transfer);
      final Matrix3f rotated = new Matrix3f(rr).mul(delta.rot()).mul(rrInv).mul(new Matrix3f(this.world));
      final Vector3f p = new Vector3f(this.world.transfer).sub(rt);
      rrInv.transform(p);
      delta.rot().transform(p).add(delta.shift());
      rr.transform(p).add(rt);
      this.world.set(rotated);
      this.world.transfer.set(p);
    }
    HdRenderContext.applyLegacyTmd(RENDERER.queueModel(this.object, this.world, QueuedModelTmd.class).texture(this.texture, 0), model);
    this.queuedFrames++;
  }

  public void delete() {
    this.object.delete();
    this.texture.delete();
  }
}
