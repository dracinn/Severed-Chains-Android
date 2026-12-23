package legend.game.combat.hd;

import com.google.gson.JsonParser;
import legend.core.gpu.Rect4i;
import legend.core.gte.MV;
import legend.core.renderer.*;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.submap.fieldparty.FieldPartyRigSkin;
import legend.game.types.Model124;
import org.joml.AxisAngle4f;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static legend.core.GameEngine.RENDERER;
import static legend.game.Graphics.GsGetLw;

/**
 * Battle Shana built from the ACCEPTED field model (Shana - v2.glb, source-rig bind v3) and, optionally, the accepted Tripo bow (Claude, 2026-11-23).
 * Body: FieldPartyRigSkin (65-joint source skeleton, source weights and proportions) driven by the native 20-part battle Shana (tools/fieldintake/prepare_shana_battle_bind.py).
 * Bow: rigid two-part prop from native limb parts 2 and 4 (prepare_shana_battle_bow.py). Native animation, timing and effects are untouched.
 */
final class RigBowBattleHdModel implements HdBattleBody {
  /** Accepted field sources (rig-v3): Shana v2 (battle 20 parts) and Miranda (battle 19 parts); the battle payloads reuse their mesh, weights and texture byte for byte. */
  static final String SHANA_SHA = "b5e794025dfd6fe98ef5e04849d4c66d516499b7fb6701b1c7d62cb1a498b5a3";
  static final String MIRANDA_SHA = "048b2883e9181a0b5419ef5d76b8374a41747e40f8f6c7a6ecb6e1633b7da225";
  private final String sourceSha;
  private final int nativeParts;
  /** Native bow parts: limb A, grip, limb B. */
  static final long BOW_MASK = (1L << 2) | (1L << 3) | (1L << 4);
  private final Mesh mesh;
  private final MeshObj object;
  private final Texture texture;
  private final FieldPartyRigSkin skin;
  private final String fingerprint;
  private final HdBattleProp bow;
  private final int[] drawJoints;
  private final Vector3f[] drawPivots;
  private final MV root = new MV();
  private final Matrix4f world = new Matrix4f();
  // Bow hand (the character's left): wrist neutral, knuckle line along the bow handle, fingers curled round it, bow carried at the palm.
  private static final String[] HOLD_NAMES = {"LeftForeArm", "LeftHand", "LeftHandIndex1", "LeftHandMiddle1", "LeftHandPinky1"};
  private static final String[] CURL_FINGERS = {"Index", "Middle", "Ring", "Pinky"};
  private static final float[] CURL = {70f, 90f, 60f};
  private final int[] holdJoints = new int[HOLD_NAMES.length];
  private final Vector3f[] holdPivots = new Vector3f[HOLD_NAMES.length];
  private Vector3f palmPoint;
  private boolean holding, gripCurled;

  RigBowBattleHdModel(final Path body, final Path bowDir, final String label, final String sourceSha, final int nativeParts) throws Exception {
    this.sourceSha = sourceSha;
    this.nativeParts = nativeParts;
    final var manifest = JsonParser.parseString(Files.readString(body.resolve("manifest.json"))).getAsJsonObject();
    HdBattleFiles.verify(body, manifest, Set.of("mesh.trls", "basecolor.png", "native-weights.bin", "bind.json"));
    if(!sourceSha.equals(manifest.get("source_sha256").getAsString())) {
      throw new IOException("Battle HD body is not the accepted field " + label);
    }
    final var bind = JsonParser.parseString(Files.readString(body.resolve("bind.json"))).getAsJsonObject();
    if(bind.get("native_parts").getAsInt() != nativeParts || !bind.get("native_sha256").getAsString().equals(manifest.get("native_sha256").getAsString())) {
      throw new IOException("Battle HD bind is not for the " + nativeParts + "-part battle " + label);
    }
    this.fingerprint = bind.get("native_fingerprint").getAsString();
    final var data = TrellisMeshData.read(body.resolve("mesh.trls"));
    if(data.vertices().length / 16 != manifest.get("vertices").getAsInt() || data.indices().length / 3 != manifest.get("triangles").getAsInt()) {
      throw new IOException("Battle HD density mismatch");
    }
    this.skin = new FieldPartyRigSkin(data.vertices(), body, sourceSha);
    final String[] drawNames = {"RightHandIndex2", "RightHandMiddle2", "RightHandRing2"};
    this.drawJoints = new int[drawNames.length];
    this.drawPivots = new Vector3f[drawNames.length];
    final var jointNames = bind.getAsJsonArray("joint_names");
    for(int i = 0; i < drawNames.length; i++) {
      this.drawJoints[i] = this.skin.jointIndex(drawNames[i]);
      if(this.drawJoints[i] < 0) {
        throw new IOException("Battle " + label + " rig lacks joint " + drawNames[i]);
      }
      final var pv = bind.getAsJsonArray("source_pivots").get(this.drawJoints[i]).getAsJsonArray();
      this.drawPivots[i] = new Vector3f(pv.get(0).getAsFloat(), pv.get(1).getAsFloat(), pv.get(2).getAsFloat());
      if(!jointNames.get(this.drawJoints[i]).getAsString().equals(drawNames[i])) {
        throw new IOException("Battle " + label + " rig joint order mismatch");
      }
    }
    for(int i = 0; i < HOLD_NAMES.length; i++) {
      this.holdJoints[i] = this.skin.jointIndex(HOLD_NAMES[i]);
      if(this.holdJoints[i] < 0) {
        throw new IOException("Battle " + label + " rig lacks joint " + HOLD_NAMES[i]);
      }
      final var pv = bind.getAsJsonArray("source_pivots").get(this.holdJoints[i]).getAsJsonArray();
      this.holdPivots[i] = new Vector3f(pv.get(0).getAsFloat(), pv.get(1).getAsFloat(), pv.get(2).getAsFloat());
    }
    if(bowDir != null) {
      final var attach = JsonParser.parseString(Files.readString(bowDir.resolve("attach.json"))).getAsJsonObject();
      if(attach.has("hand_joint_point") && "LeftHand".equals(attach.get("hand_joint").getAsString())) {
        final var pt = attach.getAsJsonArray("hand_joint_point");
        this.palmPoint = new Vector3f(pt.get(0).getAsFloat(), pt.get(1).getAsFloat(), pt.get(2).getAsFloat());
      }
    }
    this.skin.setReach((rig, model) -> this.reach(model));
    Texture loaded = null;
    Mesh made = null;
    HdBattleProp madeBow = null;
    try {
      if(bowDir != null) {
        madeBow = new HdBattleProp(bowDir, manifest.get("native_sha256").getAsString(), -1);
      }
      loaded = Texture.filteredPng("Battle " + label + " base color", body.resolve("basecolor.png"));
      made = RENDERER.api().makeMesh("Battle " + label + " HD", VertexOrder.TRIANGLES, data.vertices(), data.indices(), true, false, null, BufferUsage.DYNAMIC);
      int offset = 0;
      final int[] sizes = {4, 3, 2, 1, 1, 4, 1};
      for(int i = 0; i < sizes.length; i++) {
        made.attribute(i, offset, sizes[i], 16);
        offset += sizes[i];
      }
      this.object = new MeshObj("Battle " + label + " HD", new Mesh[] {made}, false);
      this.mesh = made;
      this.texture = loaded;
      this.bow = madeBow;
    } catch(final Throwable t) {
      if(madeBow != null) {
        madeBow.delete();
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
    return model.modelParts_00.length == this.nativeParts && HdBattleFiles.fingerprint(model).equals(this.fingerprint);
  }

  @Override
  public long propMask() {
    return BOW_MASK;
  }

  @Override
  public boolean hasProp() {
    return this.bow != null;
  }

  @Override
  public void queue(final Model124 model, final boolean useScissor, final Rect4i scissor, final boolean propVisible) {
    GsGetLw(model.coord2_14, this.root);
    this.holding = this.bow != null && propVisible && this.palmPoint != null;
    if(this.holding != this.gripCurled) {
      this.skin.setGrip("LeftHand", CURL_FINGERS, this.holding ? CURL : new float[] {0f, 0f, 0f});
      this.gripCurled = this.holding;
    }
    this.skin.apply(model, this.mesh.vertices());
    this.mesh.update();
    this.world.set(this.root).setTranslation(this.root.transfer);
    final var queued = RENDERER.queueModel(this.object, this.world, QueuedModelStandard.class).texture(this.texture, 0).depthOffset(model.zOffset_a0 * 4);
    if(useScissor) {
      queued.scissor(scissor);
    }
    if(this.bow != null && propVisible) {
      this.bow.queue(model, useScissor, scissor, this.drawPoint(), this.holding ? this.palm() : null);
    }
  }

  private Vector3f jointPoint(final int slot) {
    final MV joint = new MV();
    this.skin.jointWorld(this.holdJoints[slot], this.root, joint);
    return joint.transform(new Vector3f(this.holdPivots[slot])).add(joint.transfer);
  }

  /** The palm (HD fist centre) in world space after the latest skin pass. */
  private Vector3f palm() {
    final MV joint = new MV();
    this.skin.jointWorld(this.holdJoints[1], this.root, joint);
    return joint.transform(new Vector3f(this.palmPoint)).add(joint.transfer);
  }

  private static float smooth(final float v, final float a, final float b) {
    final float t = Math.max(0f, Math.min(1f, (v - a) / (b - a)));
    return t * t * (3 - 2 * t);
  }

  private static Matrix3f frame(final Vector3f f, final Vector3f k) {
    final Vector3f c = new Vector3f(f).cross(k);
    return new Matrix3f(f.x, f.y, f.z, k.x, k.y, k.z, c.x, c.y, c.z);
  }

  /**
   * First-pass hook of the rig (native part rotations already applied). The native hand block is flexed and rolled for a PS1 mesh; the HD hand must instead continue the
   * forearm (neutral wrist) with its knuckle line along the bow handle, so the fist wraps the grip. Rotates the hand joint (and its fingers) about the wrist; blended
   * out when the forearm points along the handle (no defined roll). Native animation of everything else is untouched.
   */
  private Matrix3f[] reach(final Model124 model) {
    if(!this.holding || this.bow == null) {
      return null;
    }
    final Matrix4f frame = this.bow.nativeFrame(model);
    if(frame == null) {
      return null;
    }
    final Vector3f fore = this.jointPoint(0), hand = this.jointPoint(1), index = this.jointPoint(2), middle = this.jointPoint(3), pinky = this.jointPoint(4);
    final Vector3f dir = new Vector3f(hand).sub(fore);
    final Vector3f fingers = new Vector3f(middle).sub(hand);
    final Vector3f knuckles = new Vector3f(pinky).sub(index);
    if(dir.lengthSquared() < 1e-6f || fingers.lengthSquared() < 1e-6f) {
      return null;
    }
    dir.normalize();
    fingers.normalize();
    knuckles.fma(-knuckles.dot(fingers), fingers);
    if(knuckles.lengthSquared() < 1e-8f) {
      return null;
    }
    knuckles.normalize();
    final Vector4f col = frame.getColumn(1, new Vector4f());
    final Vector3f axis = new Vector3f(col.x, col.y, col.z).normalize();
    if(axis.dot(knuckles) < 0f) {
      axis.negate();
    }
    final Vector3f target = new Vector3f(axis).fma(-axis.dot(dir), dir);
    final float weight = smooth(target.length(), 0.35f, 0.7f);
    if(weight <= 0f) {
      return null;
    }
    target.normalize();
    final Matrix3f rotation = new Matrix3f(frame(dir, target)).mul(new Matrix3f(frame(fingers, knuckles)).transpose());
    final AxisAngle4f aa = new AxisAngle4f().set(rotation);
    aa.angle *= weight;
    final Matrix3f blended = new Matrix3f().rotation(aa);
    final Matrix3f root3 = new Matrix3f(this.root);
    final Matrix3f inverse = new Matrix3f(root3).invert();
    final Matrix3f[] out = new Matrix3f[this.skin.joints()];
    out[this.holdJoints[1]] = new Matrix3f(inverse).mul(blended).mul(root3);
    return out;
  }

  /** Where the right (drawing) hand holds the string, in world space: mean of the second finger joints of index, middle and ring after the latest skin pass. */
  private Vector3f drawPoint() {
    final Vector3f sum = new Vector3f();
    final MV joint = new MV();
    for(int i = 0; i < this.drawJoints.length; i++) {
      this.skin.jointWorld(this.drawJoints[i], this.root, joint);
      // jointWorld maps source coordinates to world; the joint itself sits at its rest pivot.
      sum.add(joint.transform(new Vector3f(this.drawPivots[i])).add(joint.transfer));
    }
    return sum.div(this.drawJoints.length);
  }

  @Override
  public void delete() {
    if(this.bow != null) {
      this.bow.delete();
    }
    this.object.delete();
    this.texture.delete();
  }
}
