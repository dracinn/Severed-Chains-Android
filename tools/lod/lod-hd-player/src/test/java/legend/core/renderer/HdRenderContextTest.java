package legend.core.renderer;

import legend.game.combat.trellis.HdRenderContext;
import legend.game.types.Model124;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

import static legend.core.GameEngine.GPU;
import static legend.core.GameEngine.GTE;
import static legend.game.Graphics.lightColourMatrix_800c3508;
import static legend.game.Graphics.lightDirectionMatrix_800c34e8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HdRenderContextTest {
  @Test
  void legacyQueueUsesLiveProjectionDepthAndLighting() {
    final int gpuX = GPU.getOffsetX(), gpuY = GPU.getOffsetY();
    final float gteX = GTE.getScreenOffsetX(), gteY = GTE.getScreenOffsetY();
    final Matrix3f direction = new Matrix3f(lightDirectionMatrix_800c34e8);
    final Matrix3f colour = new Matrix3f(lightColourMatrix_800c3508);
    final Vector3f background = new Vector3f(GTE.backgroundColour);
    try {
      GPU.drawingOffset(170, -16);
      GTE.setScreenOffset(11.25f, 138.5f);
      lightDirectionMatrix_800c34e8.rotationZ(0.5f);
      lightColourMatrix_800c3508.scaling(2.0f, 3.0f, 4.0f);
      GTE.backgroundColour.set(0.125f, 0.25f, 0.5f);

      final Model124 model = new Model124("legacy context");
      model.zOffset_a0 = -7;
      model.usePs1Depth = true;
      final var queue = new QueuedModelTmd(null, null, null, null);
      queue.lightTransforms.rotationY(0.25f).setTranslation(1.0f, 2.0f, 3.0f);
      assertSame(queue, HdRenderContext.applyLegacyTmd(queue, model));
      assertEquals(new Vector3f(-2.75f, 2.5f, -28.0f), queue.screenspaceOffset);
      assertTrue(queue.usePs1Depth);
      assertTrue(queue.lightUsed);
      assertEquals(new Matrix4f().set(lightDirectionMatrix_800c34e8).mul(queue.lightTransforms).setTranslation(0.0f, 0.0f, 0.0f),
        queue.lightDirection);
      assertEquals(lightColourMatrix_800c3508, queue.lightColour);
      assertEquals(new Vector4f(0.125f, 0.25f, 0.5f, 0.0f), queue.backgroundColour);

      GPU.drawingOffset(172, -18);
      model.zOffset_a0 = 2;
      model.usePs1Depth = false;
      HdRenderContext.applyLegacyTmd(queue, model);
      assertEquals(new Vector3f(-0.75f, 0.5f, 8.0f), queue.screenspaceOffset);
      assertFalse(queue.usePs1Depth);
    } finally {
      GPU.drawingOffset(gpuX, gpuY);
      GTE.setScreenOffset(gteX, gteY);
      lightDirectionMatrix_800c34e8.set(direction);
      lightColourMatrix_800c3508.set(colour);
      GTE.backgroundColour.set(background);
    }
  }
}
