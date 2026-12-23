package legend.game.submap.dartfield;

import legend.core.gte.MV;
import legend.game.types.Model124;
import org.joml.Matrix3f;
import org.joml.Vector3f;

/**
 * Per-frame alignment for the cut 703 chase only. The chase clip stretches the native limbs much further than the forms the V3 rig was
 * calibrated on, so the fixed-length HD body can dip below the native feet and its hand can leave the native sword. The body is lifted back
 * to the native ground contact and the HD sword is moved to the HD hand; native animation and placement are untouched.
 */
final class DartV3ChaseFit {
  /** Native part that carries the hand and sword. */
  private static final int SWORD_PART = 6;
  /** HD right hand joint in native part 6's frame, as measured on the sword form (constant within about one unit over its clip). */
  static final Vector3f HAND_IN_SWORD_PART = new Vector3f(-0.47f, -0.89f, -4.8f);

  private DartV3ChaseFit() { }

  /** Zero or a negative (upward; y grows downwards) shift that stops the HD body reaching below the lowest native body point. */
  static float lift(final Model124 model, final float[] vertices) {
    float nativeLow = -Float.MAX_VALUE;
    final Vector3f point = new Vector3f();
    for(int i = 0; i < model.modelParts_00.length; i++) {
      if(i == SWORD_PART) {
        continue;
      }
      final MV coord = model.modelParts_00[i].coord2_04.coord;
      for(final Vector3f vertex : model.modelParts_00[i].tmd_08.vert_top_00) {
        coord.transform(point.set(vertex)).add(coord.transfer);
        nativeLow = Math.max(nativeLow, point.y);
      }
    }
    float hdLow = -Float.MAX_VALUE;
    for(int i = 0; i < vertices.length; i += 16) {
      hdLow = Math.max(hdLow, vertices[i + 1]);
    }
    final float shift = nativeLow - hdLow;
    return Float.isFinite(shift) && shift < 0f ? shift : 0f;
  }

  static void apply(final float[] vertices, final float shift) {
    for(int i = 0; i < vertices.length; i += 16) {
      vertices[i + 1] += shift;
    }
  }

  /** Model-frame translation taking the native sword to the HD hand. */
  static DartFieldSkin.HandDelta swordDelta(final Model124 model, final Vector3f hdHand, final float shift) {
    final MV part = model.modelParts_00[SWORD_PART].coord2_04.coord;
    final Vector3f expected = part.transform(new Vector3f(HAND_IN_SWORD_PART)).add(part.transfer);
    return new DartFieldSkin.HandDelta(new Matrix3f(), new Vector3f(hdHand).add(0f, shift, 0f).sub(expected));
  }
}
