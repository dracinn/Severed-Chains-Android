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
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static legend.core.GameEngine.RENDERER;
import static legend.game.Graphics.GsGetLw;

/**
 * Battle Lavitz (char 1, 16 native parts) and Albert (char 5, 21 native parts) built from the ACCEPTED field models (source-rig bind v3) and, optionally, their accepted Tripo
 * spears (Claude, 2026-11-23). Body: FieldPartyRigSkin driven by the native battle parts (tools/fieldintake/prepare_rig_battle_bind.py). Spear: rigid prop in the native part-3
 * frame (prepare_spear_battle_prop.py), carried so its shaft passes through the HD right fist; the HD hand is turned (neutral wrist, knuckle line along the shaft) and its
 * fingers curled round the shaft, as for Shana's bow. Native animation, timing and effects are untouched.
 */
final class RigBattleHdModel implements HdBattleBody {
  /** Accepted field sources (Lavitz112 and Albert689 runtime-rig-v3); the battle payload reuses their mesh, weights and texture byte for byte. */
  static final String LAVITZ_SHA = "0cb486f3878d5bc9d2fb3e82912b5728d2a9ca97f2c70162afe49e38a5710044";
  static final String ALBERT_SHA = "59422ba24704459ad0b6e84311a076320d276440e95b25fa6afde545b19c3b8e";
  static final String HASCHEL_SHA = "0709a3c1a575a03ba5112263ddb46e755c82448ebaa26d27270948204467eec6";
  static final String MERU_SHA = "525333fa92fbaa882c59b5f74e88efb731b437c344eed41bfeedc082cd7c355b";
  static final String KONGOL_SHA = "1acf9001115f4c5f6f7121029c29a1771b5e3011e82ceda354a6f75bd5ab9b2f";
  /** Side 0 = the character's right hand (the field prop's hand), side 1 = the left. The native spear part is parented to ONE hand per animation (checked on the native clips: Lavitz clip 39 and
   *  Albert clip 47 hold it in the left hand, every other clip in the right), so the holder is chosen every frame from the native hand parts' distance to the native shaft. */
  private static final String[] SIDES = {"Right", "Left"};
  private static final String[] HOLD_SUFFIX = {"ForeArm", "Hand", "HandIndex1", "HandMiddle1", "HandPinky1"};
  /** Bare-handed fists (Haschel): both hands curled once, no prop. */
  private static final float[] CURL_FIST = {80f, 100f, 70f};
  /** The holder switches only when the other hand is this much closer to the native shaft (native units): the idle stance has both hands near the shaft. */
  private static final float SWITCH_MARGIN = 25f;
  private static final String[] CURL_FINGERS = {"Index", "Middle", "Ring", "Pinky"};
  private static final float[] CURL = {70f, 90f, 60f};
  private final Mesh mesh;
  private final MeshObj object;
  private final Texture texture;
  private final FieldPartyRigSkin skin;
  private final String fingerprint;
  private final HdBattleProp spear;
  private final int nativeParts;
  /** Native part of the prop (spear or axe), or -1 for a bare-handed fighter; native parts of the right and left hand (carry holder decision). */
  private final int propPart;
  private final int[] nativeHandPart;
  private final boolean fists;
  private final int[][] holdJoints = new int[2][HOLD_SUFFIX.length];
  private final Vector3f[][] holdPivots = new Vector3f[2][HOLD_SUFFIX.length];
  private final Vector3f[] palmPoint = new Vector3f[2];
  private final Vector3f[] handCentroid = new Vector3f[2];
  /** Current holder side (0 right, 1 left) and the hand whose fingers are curled (-1 none). */
  private int holder, curled = -1;
  private final MV root = new MV();
  private final Matrix4f world = new Matrix4f();
  private boolean holding;
  /** Mesh telemetry (test aid, -Dhdbattle.telemetry=true), per character id: [frames, max edge stretch vs the first frame, frames with an edge stretched beyond 3x, frames with a non-finite vertex]. */
  static final double[][] MESH = new double[9][4];
  private static final boolean TELEMETRY = Boolean.getBoolean("hdbattle.telemetry");
  private static final float MIN_EDGE = 3f;
  private final int charId;
  private int[] edges;
  private float[] edgeRef;

  static void resetMesh() {
    for(final double[] row : MESH) {
      java.util.Arrays.fill(row, 0.0);
    }
  }

  RigBattleHdModel(final Path body, final Path spearDir, final String label, final String sourceSha, final int nativeParts, final int charId, final int propPart, final int rightHandPart, final int leftHandPart,
    final boolean fists) throws Exception {
    this.nativeParts = nativeParts;
    this.propPart = propPart;
    this.nativeHandPart = new int[] {rightHandPart, leftHandPart};
    this.fists = fists;
    this.charId = charId;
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
    if(TELEMETRY) {
      final int[] idx = data.indices();
      final int step = Math.max(1, idx.length / 3 / 30000);
      final java.util.ArrayList<Integer> list = new java.util.ArrayList<>();
      for(int t = 0; t < idx.length / 3; t += step) {
        list.add(idx[t * 3]);
        list.add(idx[t * 3 + 1]);
      }
      this.edges = list.stream().mapToInt(Integer::intValue).toArray();
    }
    for(int side = 0; side < 2; side++) {
      for(int i = 0; i < HOLD_SUFFIX.length; i++) {
        final String name = SIDES[side] + HOLD_SUFFIX[i];
        this.holdJoints[side][i] = this.skin.jointIndex(name);
        if(this.holdJoints[side][i] < 0) {
          throw new IOException("Battle " + label + " rig lacks joint " + name);
        }
        final var pv = bind.getAsJsonArray("source_pivots").get(this.holdJoints[side][i]).getAsJsonArray();
        this.holdPivots[side][i] = new Vector3f(pv.get(0).getAsFloat(), pv.get(1).getAsFloat(), pv.get(2).getAsFloat());
      }
    }
    if(spearDir != null) {
      final var attach = JsonParser.parseString(Files.readString(spearDir.resolve("attach.json"))).getAsJsonObject();
      if(attach.has("hand_joint_point") && "RightHand".equals(attach.get("hand_joint").getAsString())) {
        final var pt = attach.getAsJsonArray("hand_joint_point");
        this.palmPoint[0] = new Vector3f(pt.get(0).getAsFloat(), pt.get(1).getAsFloat(), pt.get(2).getAsFloat());
        // The left palm point is the right one mirrored through the rig's mid plane (normal = left hand pivot - right hand pivot, through their midpoint): Lavitz mirrors X, Albert Z.
        final Vector3f pr = this.holdPivots[0][1], pl = this.holdPivots[1][1];
        final Vector3f n = new Vector3f(pl).sub(pr).normalize();
        final Vector3f mid = new Vector3f(pl).add(pr).mul(0.5f);
        this.palmPoint[1] = new Vector3f(this.palmPoint[0]).sub(new Vector3f(n).mul(2f * new Vector3f(this.palmPoint[0]).sub(mid).dot(n)));
      }
    }
    this.skin.setReach((rig, model) -> this.reach(model));
    if(fists) {
      this.skin.setGrips(new String[] {"RightHand", "LeftHand"}, CURL_FINGERS, CURL_FIST);
    }
    Texture loaded = null;
    Mesh made = null;
    HdBattleProp madeSpear = null;
    try {
      if(spearDir != null) {
        madeSpear = new HdBattleProp(spearDir, manifest.get("native_sha256").getAsString(), propPart);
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
      this.spear = madeSpear;
    } catch(final Throwable t) {
      if(madeSpear != null) {
        madeSpear.delete();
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
    return this.propPart >= 0 ? 1L << this.propPart : 0L;
  }

  @Override
  public boolean hasProp() {
    return this.spear != null;
  }

  @Override
  public void queue(final Model124 model, final boolean useScissor, final Rect4i scissor, final boolean propVisible) {
    GsGetLw(model.coord2_14, this.root);
    this.holding = this.spear != null && propVisible && this.palmPoint[0] != null;
    if(this.holding) {
      this.chooseHolder(model);
    }
    final int wanted = this.holding ? this.holder : -1;
    if(!this.fists && wanted != this.curled) {
      if(wanted >= 0) {
        this.skin.setGrip(SIDES[wanted] + "Hand", CURL_FINGERS, CURL);
      } else {
        this.skin.setGrip(SIDES[this.curled] + "Hand", CURL_FINGERS, new float[] {0f, 0f, 0f});
      }
      this.curled = wanted;
    }
    this.skin.apply(model, this.mesh.vertices());
    if(TELEMETRY) {
      this.measure(this.mesh.vertices());
    }
    this.mesh.update();
    this.world.set(this.root).setTranslation(this.root.transfer);
    final var queued = RENDERER.queueModel(this.object, this.world, QueuedModelStandard.class).texture(this.texture, 0).depthOffset(model.zOffset_a0 * 4);
    if(useScissor) {
      queued.scissor(scissor);
    }
    if(this.spear != null && propVisible) {
      this.spear.queueCarried(model, useScissor, scissor, this.holding ? this.palm() : null);
    }
  }

  private void measure(final float[] v) {
    final int n = this.edges.length / 2;
    final boolean first = this.edgeRef == null;
    if(first) {
      this.edgeRef = new float[n];
    }
    float worst = 0f;
    int beyond = 0;
    boolean bad = false;
    for(int e = 0; e < n; e++) {
      final int a = this.edges[e * 2] * 16, b = this.edges[e * 2 + 1] * 16;
      final float dx = v[a] - v[b], dy = v[a + 1] - v[b + 1], dz = v[a + 2] - v[b + 2];
      final float len = (float)Math.sqrt(dx * dx + dy * dy + dz * dz);
      if(!Float.isFinite(len)) {
        bad = true;
        continue;
      }
      if(first) {
        this.edgeRef[e] = len;
      } else if(this.edgeRef[e] >= MIN_EDGE) {
        // Only edges that were at least MIN_EDGE units long in the first (idle) frame: a ratio on near-zero seam edges says nothing.
        final float ratio = len / this.edgeRef[e];
        worst = Math.max(worst, ratio);
        beyond += ratio > 3f ? 1 : 0;
      }
    }
    final double[] row = MESH[this.charId];
    row[0]++;
    row[1] = Math.max(row[1], worst);
    row[2] += beyond > 0 ? 1 : 0;
    row[3] += bad ? 1 : 0;
  }

  /** Per frame: the hand whose native part is closer to the native shaft holds the spear (with hysteresis). Hand centroids come from the native hand parts' own vertices (the part origins are not the palms). */
  private void chooseHolder(final Model124 model) {
    final Matrix4f part = this.spear.partWorld(model);
    final Vector3f axis = this.spear.shaftAxisWorld(model);
    final Vector3f onShaft = this.spear.shaftPointWorld(part);
    final float[] distance = new float[2];
    final MV mv = new MV();
    for(int side = 0; side < 2; side++) {
      if(this.handCentroid[side] == null) {
        final var v = model.modelParts_00[this.nativeHandPart[side]].tmd_08.vert_top_00;
        final Vector3f sum = new Vector3f();
        for(int i = 0; i < v.length; i++) {
          sum.add(v[i].get(0), v[i].get(1), v[i].get(2));
        }
        this.handCentroid[side] = sum.div(Math.max(1, v.length));
      }
      GsGetLw(model.modelParts_00[this.nativeHandPart[side]].coord2_04, mv);
      final Vector3f d = mv.transform(new Vector3f(this.handCentroid[side])).add(mv.transfer).sub(onShaft);
      distance[side] = d.fma(-d.dot(axis), axis).length();
    }
    final int other = 1 - this.holder;
    if(distance[other] + SWITCH_MARGIN < distance[this.holder]) {
      this.holder = other;
    }
    HdBattleProp.noteHolder(this.holder);
  }

  private Vector3f jointPoint(final int slot) {
    final MV joint = new MV();
    this.skin.jointWorld(this.holdJoints[this.holder][slot], this.root, joint);
    return joint.transform(new Vector3f(this.holdPivots[this.holder][slot])).add(joint.transfer);
  }

  /** The HD fist centre in world space after the latest skin pass. */
  private Vector3f palm() {
    final MV joint = new MV();
    this.skin.jointWorld(this.holdJoints[this.holder][1], this.root, joint);
    return joint.transform(new Vector3f(this.palmPoint[this.holder])).add(joint.transfer);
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
   * First-pass hook of the rig (native part rotations already applied). Same hand rule as Shana's bow: the HD hand continues the forearm (neutral wrist) with its knuckle
   * line along the spear shaft so the fist wraps it; blended out when the forearm points along the shaft (no defined roll). Everything else is native.
   */
  private Matrix3f[] reach(final Model124 model) {
    if(!this.holding || this.spear == null) {
      return null;
    }
    final Vector3f axis = this.spear.shaftAxisWorld(model);
    if(axis == null) {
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
    out[this.holdJoints[this.holder][1]] = new Matrix3f(inverse).mul(blended).mul(root3);
    return out;
  }

  @Override
  public void delete() {
    if(this.spear != null) {
      this.spear.delete();
    }
    this.object.delete();
    this.texture.delete();
  }
}
