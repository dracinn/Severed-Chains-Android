package legend.game.combat.hd;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import legend.core.gpu.Rect4i;
import legend.core.gte.MV;
import legend.core.renderer.*;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.types.Model124;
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
 * Rigid HD weapon for battle models (Claude, 2026-11-23). Two attach modes, chosen by the payload's attach.json:
 * <ul>
 * <li>{@code rigid_part}: mesh baked in the local frame of one native part (Dart's sword, part 14); drawn with that part's world matrix.</li>
 * <li>{@code two_part}: mesh baked in a bow frame built every frame from two native limb parts (Shana's bow, parts 2 and 4), as FieldPartyProp.twoPartFrame:
 * origin = midpoint of the part origins, Y = limb B tip to limb A tip, X = mean belly direction made orthogonal to Y, Z = X x Y.</li>
 * </ul>
 */
final class HdBattleProp {
  private final MeshObj object;
  private final Texture texture;
  private final int partA, partB;
  private final boolean twoPart;
  private final Vector3f tipA = new Vector3f(), tipB = new Vector3f(), bellyA = new Vector3f(), bellyB = new Vector3f();
  private final MV mvA = new MV(), mvB = new MV();
  private final Matrix4f world = new Matrix4f();
  /** rigid_part props with a shaft (spears): a point on the shaft axis in the part frame (the axis is local Z). */
  private final Vector3f shaftPoint = new Vector3f();
  /** Shaft axis in the part frame (unit; local Z for the spears and the axe, local X for Meru's hammer). */
  private final Vector3f shaftAxis = new Vector3f(0f, 0f, 1f);
  private float shaftZHead, shaftZButt = 1f;
  long frames;

  /** Carry telemetry (spears; test aid): frames carried, sum/max of the perpendicular shift that put the shaft through the HD fist, and the fist position along the shaft (0 butt .. 1 head). */
  static final double[] CARRY = new double[9];

  /** Frames (index 6) in which the left hand was the holder, and total holder-evaluated frames (index 7). */
  static void noteHolder(final int side) {
    synchronized(CARRY) {
      CARRY[7]++;
      CARRY[6] += side == 1 ? 1 : 0;
    }
  }

  /** The fist is kept between these fractions of the shaft length (0 butt .. 1 head). */
  private static final double FIST_MIN = 0.02, FIST_MAX = 0.98;

  static void resetCarry() {
    java.util.Arrays.fill(CARRY, 0.0);
    CARRY[3] = Double.MAX_VALUE;
    CARRY[4] = -Double.MAX_VALUE;
  }

  static {
    resetCarry();
  }

  // Bowstring (optional, two_part bow): vertices with weight > 0 follow the drawing hand. Native Shana has no drawn string; the HD bow does.
  private Mesh stringMesh;
  private float[] stringWeights, stringSource;
  private float restX, restZ, anchorLo, anchorHi;
  private boolean stringMoved;
  private static final float DRAW_MAX = Float.parseFloat(System.getProperty("hdbattle.drawMax", "420"));
  private static final float LATERAL_NEAR = Float.parseFloat(System.getProperty("hdbattle.lateralNear", "220"));
  private static final float LATERAL_FAR = Float.parseFloat(System.getProperty("hdbattle.lateralFar", "340"));
  private static final float FLEX = Float.parseFloat(System.getProperty("hdbattle.flex", "0.2"));
  /** Latest bow frame (columns belly, axis, third; translation = grip), for review cameras. */
  public static volatile Matrix4f lastFrame;
  /** Telemetry: latest and maximum string displacement (native units) and the gate weight. */
  public static volatile float lastPull, maxPull, lastGate, lastDist;
  /** Latest string displacement in the bow frame (x belly, y along the bow, z third axis). */
  public static volatile float lastDx, lastDy, lastDz, lastHx, lastHy, lastHz;

  HdBattleProp(final Path dir, final String nativeSha, final int expectedPart) throws Exception {
    final var manifest = JsonParser.parseString(Files.readString(dir.resolve("manifest.json"))).getAsJsonObject();
    HdBattleFiles.verify(dir, manifest, Set.of("mesh.trls", "basecolor.png", "attach.json"));
    if(!nativeSha.equals(manifest.get("native_sha256").getAsString())) {
      throw new IOException("Battle prop belongs to a different native model");
    }
    final var attach = JsonParser.parseString(Files.readString(dir.resolve("attach.json"))).getAsJsonObject();
    this.twoPart = attach.has("mode") && "two_part".equals(attach.get("mode").getAsString());
    if(this.twoPart) {
      final var parts = attach.getAsJsonArray("parts");
      this.partA = parts.get(0).getAsInt();
      this.partB = parts.get(1).getAsInt();
      HdBattleFiles.vector(attach.getAsJsonArray("tip_local").get(0).getAsJsonArray(), this.tipA);
      HdBattleFiles.vector(attach.getAsJsonArray("tip_local").get(1).getAsJsonArray(), this.tipB);
      HdBattleFiles.vector(attach.getAsJsonArray("belly_local").get(0).getAsJsonArray(), this.bellyA);
      HdBattleFiles.vector(attach.getAsJsonArray("belly_local").get(1).getAsJsonArray(), this.bellyB);
    } else {
      this.partA = this.partB = manifest.get("native_part").getAsInt();
      if(attach.has("shaft_point_local")) {
        HdBattleFiles.vector(attach.getAsJsonArray("shaft_point_local"), this.shaftPoint);
      }
      if(attach.has("shaft_axis_local")) {
        HdBattleFiles.vector(attach.getAsJsonArray("shaft_axis_local"), this.shaftAxis);
        this.shaftAxis.normalize();
      }
      if(attach.has("native_shaft_z")) {
        this.shaftZHead = attach.getAsJsonArray("native_shaft_z").get(0).getAsFloat();
        this.shaftZButt = attach.getAsJsonArray("native_shaft_z").get(1).getAsFloat();
      }
    }
    if(!this.twoPart && this.partA != expectedPart) {
      throw new IOException("Battle prop part mismatch");
    }
    final var data = TrellisMeshData.read(dir.resolve("mesh.trls"));
    if(data.vertices().length / 16 != manifest.get("vertices").getAsInt() || data.indices().length / 3 != manifest.get("triangles").getAsInt()) {
      throw new IOException("Battle prop density mismatch");
    }
    Texture loaded = null;
    Mesh made = null;
    try {
      loaded = Texture.filteredPng("Battle prop", dir.resolve("basecolor.png"));
      final boolean hasString = this.twoPart && attach.has("string");
      if(hasString) {
        final var s = attach.getAsJsonObject("string");
        final var raw = java.nio.ByteBuffer.wrap(Files.readAllBytes(dir.resolve(s.get("file").getAsString()))).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        final int count = data.vertices().length / 16;
        if(raw.remaining() != 16 + count * 4 || raw.getInt() != 0x57525453 || raw.getInt() != 1 || raw.getInt() != count) {
          throw new IOException("Battle prop string weights do not match the mesh");
        }
        raw.getInt();
        this.stringWeights = new float[count];
        for(int i = 0; i < count; i++) {
          this.stringWeights[i] = raw.getFloat();
        }
        this.stringSource = new float[count * 3];
        for(int i = 0; i < count; i++) {
          System.arraycopy(data.vertices(), i * 16, this.stringSource, i * 3, 3);
        }
        this.restX = s.get("rest_x").getAsFloat();
        this.restZ = s.get("rest_z").getAsFloat();
        this.anchorLo = s.getAsJsonArray("anchor_y").get(0).getAsFloat();
        this.anchorHi = s.getAsJsonArray("anchor_y").get(1).getAsFloat();
      }
      made = RENDERER.api().makeMesh("Battle prop", VertexOrder.TRIANGLES, data.vertices(), data.indices(), true, false, null, hasString ? BufferUsage.DYNAMIC : BufferUsage.STATIC);
      this.stringMesh = hasString ? made : null;
      int offset = 0;
      final int[] sizes = {4, 3, 2, 1, 1, 4, 1};
      for(int i = 0; i < sizes.length; i++) {
        made.attribute(i, offset, sizes[i], 16);
        offset += sizes[i];
      }
      this.object = new MeshObj("Battle prop", new Mesh[] {made}, false);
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

  void queue(final Model124 model, final boolean useScissor, final Rect4i scissor) {
    this.queue(model, useScissor, scissor, null);
  }

  /** {@code drawPointWorld}: where the drawing hand holds the string (world space), or null; the bowstring is pulled toward it while the hand is near the string. */
  void queue(final Model124 model, final boolean useScissor, final Rect4i scissor, final Vector3f drawPointWorld) {
    this.queue(model, useScissor, scissor, drawPointWorld, null);
  }

  /** The two-part frame from the native limb parts of this frame (orientation and native grip position), or null. Does not queue anything. */
  Matrix4f nativeFrame(final Model124 model) {
    return this.twoPart && this.twoPartFrame(model) ? new Matrix4f(this.world) : null;
  }

  /** The rigid part's world matrix this frame (spears), or null for two-part props. Does not queue anything. */
  Matrix4f partWorld(final Model124 model) {
    if(this.twoPart) {
      return null;
    }
    GsGetLw(model.modelParts_00[this.partA].coord2_04, this.mvA);
    return new Matrix4f().set(this.mvA).setTranslation(this.mvA.transfer);
  }

  /** A point on the shaft axis in world space for the given part world matrix. */
  Vector3f shaftPointWorld(final Matrix4f part) {
    return part.transformPosition(new Vector3f(this.shaftPoint));
  }

  /** The shaft axis (local Z of the part) in world space, normalised, or null. */
  Vector3f shaftAxisWorld(final Model124 model) {
    final Matrix4f part = this.partWorld(model);
    return part == null ? null : part.transformDirection(new Vector3f(this.shaftAxis)).normalize();
  }

  /**
   * Spear carry: draws the rigid part, shifted PERPENDICULAR to the shaft so the shaft passes through {@code gripWorld} (the HD fist). The position along the shaft stays
   * the native one, so thrusts and swings keep their native timing and reach.
   */
  void queueCarried(final Model124 model, final boolean useScissor, final Rect4i scissor, final Vector3f gripWorld) {
    final Matrix4f part = this.partWorld(model);
    this.world.set(part);
    if(gripWorld != null) {
      final Vector3f axis = part.transformDirection(new Vector3f(this.shaftAxis)).normalize();
      final Vector3f onShaft = part.transformPosition(new Vector3f(this.shaftPoint));
      final Vector3f d = new Vector3f(gripWorld).sub(onShaft);
      d.fma(-d.dot(axis), axis);
      this.world.setTranslation(new Vector3f(part.m30(), part.m31(), part.m32()).add(d));
      final Vector3f local = new Matrix4f(part).invert().transformPosition(new Vector3f(gripWorld));
      final float u = local.dot(this.shaftAxis);
      final double fraction = (this.shaftZButt - u) / (this.shaftZButt - this.shaftZHead);
      // The HD fist can sit beyond the end of the native shaft (HD proportions differ from the native hands): then the prop slides along its own axis just far enough that the fist
      // stays on the shaft (fraction FIST_MIN..FIST_MAX from the butt). Inside that range the native position along the shaft is kept.
      final double clamped = Math.max(FIST_MIN, Math.min(FIST_MAX, fraction));
      if(clamped != fraction) {
        final float uClamped = (float)(this.shaftZButt - clamped * (this.shaftZButt - this.shaftZHead));
        d.fma(u - uClamped, axis);
        this.world.setTranslation(new Vector3f(part.m30(), part.m31(), part.m32()).add(d));
      }
      synchronized(CARRY) {
        CARRY[0]++;
        CARRY[1] += d.length();
        CARRY[2] = Math.max(CARRY[2], d.length());
        CARRY[3] = Math.min(CARRY[3], fraction);
        CARRY[4] = Math.max(CARRY[4], fraction);
        CARRY[5] += fraction < 0 || fraction > 1 ? 1 : 0;
        CARRY[8] += clamped != fraction ? 1 : 0;
      }
    }
    final var queued = RENDERER.queueModel(this.object, this.world, QueuedModelStandard.class).texture(this.texture, 0).depthOffset(model.zOffset_a0 * 4);
    if(useScissor) {
      queued.scissor(scissor);
    }
    this.frames++;
  }

  /**
   * {@code gripWorld}: where the holding hand's palm is (world space) or null. When set the bow is carried by that hand: the frame keeps its native orientation and the grip
   * (frame origin) moves to the palm, so the HD hand really holds the HD handle instead of wherever the native bow parts are.
   */
  void queue(final Model124 model, final boolean useScissor, final Rect4i scissor, final Vector3f drawPointWorld, final Vector3f gripWorld) {
    if(this.twoPart) {
      if(!this.twoPartFrame(model)) {
        return;
      }
      if(gripWorld != null) {
        this.world.setTranslation(gripWorld);
      }
      lastFrame = new Matrix4f(this.world);
      if(this.stringMesh != null) {
        this.updateString(drawPointWorld);
      }
    } else {
      GsGetLw(model.modelParts_00[this.partA].coord2_04, this.mvA);
      this.world.set(this.mvA).setTranslation(this.mvA.transfer);
    }
    final var queued = RENDERER.queueModel(this.object, this.world, QueuedModelStandard.class).texture(this.texture, 0).depthOffset(model.zOffset_a0 * 4);
    if(useScissor) {
      queued.scissor(scissor);
    }
    this.frames++;
  }

  private static float smooth(final float v, final float a, final float b) {
    final float t = Math.max(0f, Math.min(1f, (v - a) / (b - a)));
    return t * t * (3 - 2 * t);
  }

  /**
   * Draws the bowstring. The native Shana has no string; her native animation does place the right hand behind the bow (string side) during the draw, so the string follows
   * that hand: hand point in the bow frame, nock Q = resting string at the hand's height; gate = smoothstep of how far the hand is behind the string (x &lt; rest_x), so a hand
   * on the belly side (at the grip) never pushes the string through the bow. Apex = Q + direction-to-hand * min(distance, DRAW_MAX) * gate. Vertices move by
   * weight * V profile (1 at the nock, 0 at the tips); the limbs flex back with the draw (FLEX * draw length, strongest at the tips) and the string ends follow them.
   */
  private void updateString(final Vector3f handWorld) {
    float gate = 0f;
    final Vector3f draw = new Vector3f();
    float nockY = 0f;
    if(handWorld != null) {
      final Vector3f h = new Matrix4f(this.world).invert().transformPosition(new Vector3f(handWorld));
      lastHx = h.x;
      lastHy = h.y;
      lastHz = h.z;
      final float hi0 = this.anchorHi;
      // The bow must be held upright (limbs vertical in the world, -Y is up): no draw while it hangs at her side or swings up.
      final Vector3f axisWorld = new Vector3f(this.world.m10(), this.world.m11(), this.world.m12()).normalize();
      final float upright = smooth(Math.abs(axisWorld.y), 0.75f, 0.92f);
      nockY = Math.max(this.anchorLo + 60f, Math.min(this.anchorHi - 60f, h.y));
      final Vector3f q = new Vector3f(this.restX, nockY, this.restZ);
      final Vector3f toHand = new Vector3f(h).sub(q);
      lastDist = toHand.length();
      // Behind the string, close to the bow's own axis (the idle hand hangs ~450 units to the side), and within the bow's length.
      gate = smooth(this.restX - h.x, 30f, 140f) * (1f - smooth(Math.abs(h.z - this.restZ), LATERAL_NEAR, LATERAL_FAR)) * (1f - smooth(Math.abs(h.y), hi0 - 60f, hi0 + 60f)) * upright;
      if(gate > 0f && toHand.lengthSquared() > 1e-6f) {
        draw.set(toHand).normalize(Math.min(toHand.length(), DRAW_MAX) * gate);
      } else {
        gate = 0f;
      }
    }
    lastGate = gate;
    lastDx = draw.x;
    lastDy = draw.y;
    lastDz = draw.z;
    lastPull = draw.length();
    maxPull = Math.max(maxPull, lastPull);
    if(gate <= 0f && !this.stringMoved) {
      return;
    }
    final float[] out = this.stringMesh.vertices();
    final float lo = this.anchorLo, hi = this.anchorHi;
    final float flex = FLEX * draw.length();
    final float baseTip = -flex; // limb(|y| >= hi) == 1
    // A drawn string is taut: straight from each (flexed) limb tip to the nock apex. String vertices keep their tube cross-section and slide along those two straight
    // segments (parameter = their rest height along the bow); the limbs bend with the draw and carry the string ends.
    final float apexX = this.restX + draw.x, apexY = nockY + draw.y, apexZ = this.restZ + draw.z;
    for(int i = 0; i < this.stringWeights.length; i++) {
      final float sx = this.stringSource[i * 3], y = this.stringSource[i * 3 + 1], sz = this.stringSource[i * 3 + 2];
      final float base = -flex * limb(y, hi);
      float dx = base, dy = 0f, dz = 0f;
      final float w = this.stringWeights[i];
      if(w > 0f) {
        float tx = baseTip, ty = 0f, tz = 0f; // beyond the anchors the string follows the tip
        if(y > lo && y < hi) {
          final boolean below = y <= nockY;
          final float t = below ? (y - lo) / (nockY - lo) : (y - hi) / (nockY - hi);
          final float endY = below ? lo : hi;
          // point on the straight segment from the tip to the apex, minus the vertex's rest centre-line point
          tx = (this.restX + baseTip) + (apexX - this.restX - baseTip) * t - this.restX;
          ty = endY + (apexY - endY) * t - y;
          tz = (this.restZ - this.restZ) + (apexZ - this.restZ) * t;
        }
        dx = base * (1f - w) + tx * w;
        dy = ty * w;
        dz = tz * w;
      }
      out[i * 16] = sx + dx;
      out[i * 16 + 1] = y + dy;
      out[i * 16 + 2] = sz + dz;
    }
    this.stringMesh.update();
    this.stringMoved = gate > 0f;
  }

  /** Limb flex profile: 0 through the riser, 1 at the tips. */
  private static float limb(final float y, final float tip) {
    final float f = smooth(Math.abs(y), 90f, tip);
    return f * f;
  }

  private boolean twoPartFrame(final Model124 model) {
    GsGetLw(model.modelParts_00[this.partA].coord2_04, this.mvA);
    GsGetLw(model.modelParts_00[this.partB].coord2_04, this.mvB);
    final Vector3f a = new Vector3f(this.mvA.transform(new Vector3f(this.tipA))).add(this.mvA.transfer);
    final Vector3f b = new Vector3f(this.mvB.transform(new Vector3f(this.tipB))).add(this.mvB.transfer);
    final Vector3f axis = new Vector3f(a).sub(b);
    if(axis.lengthSquared() < 1e-6f) {
      return false;
    }
    axis.normalize();
    final Vector3f belly = new Vector3f(this.mvA.transform(new Vector3f(this.bellyA))).add(new Vector3f(this.mvB.transform(new Vector3f(this.bellyB))));
    belly.fma(-belly.dot(axis), axis);
    if(belly.lengthSquared() < 1e-6f) {
      return false;
    }
    belly.normalize();
    final Vector3f third = new Vector3f(belly).cross(axis);
    final Matrix3f basis = new Matrix3f(belly.x, belly.y, belly.z, axis.x, axis.y, axis.z, third.x, third.y, third.z);
    this.world.set(basis).setTranslation(new Vector3f(this.mvA.transfer).add(this.mvB.transfer).mul(0.5f));
    return true;
  }

  void delete() {
    this.object.delete();
    this.texture.delete();
  }
}
