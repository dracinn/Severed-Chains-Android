package legend.game.posestudio;

import org.joml.Matrix3f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StudioDualQuaternionSkinTest {
  private static final float EPSILON = 3e-6f;

  @Test
  void rigidJointUsesTheInverseBindPivotAndNormalRotation() {
    final Matrix3f rotation = new Matrix3f().set(0, 1, 0, 0, 0, 1, 1, 0, 0);
    final StudioDualQuaternionSkin skin = new StudioDualQuaternionSkin(new Matrix3f[] {rotation},
      new Vector3f[] {new Vector3f(7, 11, -13)}, new Vector3f[] {new Vector3f(-1, 2, 3)});
    final float[] position = new float[3], normal = new float[3];
    skin.apply(new float[] {4, -1, 5}, new float[] {2, 3, 6}, new int[4], new float[] {1, 0, 0, 0}, position, normal);
    assertArrayEquals(new float[] {9, 16, -16}, position, EPSILON);
    assertArrayEquals(new float[] {6 / 7f, 2 / 7f, 3 / 7f}, normal, EPSILON);
  }

  @Test
  void opposingQuaternionSignsPreserveTheShortestTwistAboutANonzeroPivot() {
    final Vector3f pivot = new Vector3f(2, 3, 4);
    final StudioDualQuaternionSkin skin = new StudioDualQuaternionSkin(new Matrix3f[] {
      new Matrix3f().rotationY((float)Math.toRadians(120)), new Matrix3f().rotationY((float)Math.toRadians(-80))
    }, new Vector3f[] {pivot, pivot}, new Vector3f[] {pivot, pivot});
    final float cos = (float)Math.cos(Math.toRadians(20)), sin = (float)Math.sin(Math.toRadians(20));
    final float[] p = {3, 3, 4, 2, 3, 4}, n = {1, 0, 0, 1, 0, 0};
    final float[] outP = new float[6], outN = new float[6];
    skin.apply(p, n, new int[] {0, 1, 0, 1, 1, 0, 1, 0}, new float[] {.5f, .5f, 0, 0, .5f, .5f, 0, 0}, outP, outN);
    assertArrayEquals(new float[] {2 - cos, 3, 4 + sin, 2, 3, 4}, outP, EPSILON);
    assertArrayEquals(new float[] {-cos, 0, sin, -cos, 0, sin}, outN, EPSILON);
  }

  @Test
  void translatesWithFourInfluencesAndRejectsDegenerateInputs() {
    final Matrix3f identity = new Matrix3f();
    final Vector3f origin = new Vector3f();
    final StudioDualQuaternionSkin skin = new StudioDualQuaternionSkin(new Matrix3f[] {identity, identity, identity, identity},
      new Vector3f[] {new Vector3f(1, 0, 0), new Vector3f(0, 2, 0), new Vector3f(0, 0, 3), new Vector3f(1, 1, 1)},
      new Vector3f[] {origin, origin, origin, origin});
    final int[] influences = {0, 1, 2, 3};
    final float[] weights = {.1f, .2f, .3f, .4f}, position = {4, 5, 6}, normal = {0, 4, 0};
    final float[] outP = new float[3], outN = new float[3];
    skin.apply(position, normal, influences, weights, outP, outN);
    assertArrayEquals(new float[] {4.5f, 5.8f, 7.3f}, outP, EPSILON);
    assertArrayEquals(new float[] {0, 1, 0}, outN, EPSILON);
    skin.apply(position, normal, new int[] {3, 2, 1, 0}, new float[] {.4f, .3f, .2f, .1f}, outP, null);
    assertArrayEquals(new float[] {4.5f, 5.8f, 7.3f}, outP, EPSILON);
    assertThrows(IllegalArgumentException.class, () -> skin.apply(position, normal, influences, new float[4], outP, outN));
    assertThrows(IllegalArgumentException.class, () -> skin.apply(position, new float[3], influences, weights, outP, outN));
  }
}
