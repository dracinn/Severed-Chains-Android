package legend.game.combat.trellis;

import legend.core.gte.MV;
import legend.core.renderer.Mesh;
import legend.core.renderer.MeshObj;
import legend.core.renderer.QueuedModelStandard;
import legend.core.renderer.RenderEngine;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static legend.game.Graphics.lightDirectionMatrix_800c34e8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HdLightingTest {
  @Test
  void standardQueueAppliesRootRotationInsteadOfDrawTransform() throws Exception {
    final RenderEngine renderer = new RenderEngine();
    final MeshObj object = new MeshObj("HD lighting test", new Mesh[0]);
    final Matrix4f draw = new Matrix4f().translation(10.0f, 20.0f, 30.0f).rotateZ(0.5f);
    final MV root = new MV();
    root.rotationY((float)Math.PI / 2.0f);
    root.transfer.set(4.0f, 5.0f, 6.0f);
    final Matrix3f previousDirection = new Matrix3f(lightDirectionMatrix_800c34e8);
    final var directionField = QueuedModelStandard.class.getDeclaredField("lightDirection");
    directionField.setAccessible(true);
    try {
      lightDirectionMatrix_800c34e8.identity();
      final var queued = HdLighting.queueStandard(renderer, object, draw, root);
      final Matrix4f direction = (Matrix4f)directionField.get(queued);
      final Vector3f normal = direction.transformDirection(new Vector3f(0.0f, 0.0f, 1.0f));
      assertTrue(normal.equals(new Vector3f(1.0f, 0.0f, 0.0f), 1e-6f));
      assertTrue(direction.getTranslation(new Vector3f()).equals(new Vector3f(), 1e-6f));
    } finally {
      lightDirectionMatrix_800c34e8.set(previousDirection);
      object.delete();
    }
  }

  @Test
  void rigidPropUsesRootLightingWhenExplicitlyDisabled() throws Exception {
    final Matrix4f draw = propDraw();
    final MV root = propRoot();
    final Matrix4f expected = queuedDirection(draw, root, false);
    System.setProperty("hd.lighting.propPartRotation", "false");
    assertEquals(expected, queuedDirection(draw, root, true));
    System.setProperty("hd.lighting.propPartRotation", "  FaLsE  ");
    assertEquals(expected, queuedDirection(draw, root, true));
  }

  @Test
  void rigidPropQueuesItsOwnRotationWithoutScaleOrTranslationByDefault() throws Exception {
    final Matrix4f draw = propDraw();
    final Matrix4f original = new Matrix4f(draw);
    final Matrix4f expected = new Matrix4f().rotationX(0.6f);
    assertTrue(expected.equals(queuedDirection(draw, propRoot(), true), 1e-6f));
    assertEquals(original, draw);
    System.setProperty("hd.lighting.propPartRotation", "true");
    assertTrue(expected.equals(queuedDirection(draw, propRoot(), true), 1e-6f));
    assertEquals(original, draw);
  }

  @Test
  void invalidRigidPropBasesFallBackToRootLighting() throws Exception {
    final Matrix4f degenerate = propDraw().scale(0.0f, 1.0f, 1.0f);
    final Matrix4f reflected = propDraw().scale(-1.0f, 1.0f, 1.0f);
    final Matrix4f nonFinite = propDraw().m00(Float.POSITIVE_INFINITY);
    final MV root = propRoot();
    final Matrix4f expected = queuedDirection(propDraw(), root, false);
    assertEquals(expected, queuedDirection(degenerate, root, true), "degenerate basis");
    assertEquals(expected, queuedDirection(reflected, root, true), "reflected basis");
    assertEquals(expected, queuedDirection(nonFinite, root, true), "non-finite basis");
  }

  @Test
  void unlitPropPreservesLegacyLightingWithDefaultPartRotation() throws Exception {
    System.setProperty("hd.lighting", "unlit");
    final Matrix4f draw = propDraw();
    final MV root = propRoot();
    assertEquals(queuedDirection(draw, root, false), queuedDirection(draw, root, true));
    assertEquals(2.0f, HdLighting.vertices(TrellisMeshData.decode(minimalTrls()))[15]);
  }

  @Test
  void defaultPartRotationDoesNotChangeStandardBodyLighting() throws Exception {
    final Matrix4f expected = new Matrix4f().rotationY(1.2f);
    assertTrue(expected.equals(queuedDirection(propDraw(), propRoot(), false), 1e-6f));
  }

  private static Matrix4f propDraw() {
    return new Matrix4f().translation(10.0f, 20.0f, 30.0f).rotateX(0.6f).scale(2.0f, 3.0f, 4.0f);
  }

  private static MV propRoot() {
    final MV root = new MV();
    root.rotationY(1.2f);
    root.transfer.set(1.0f, 2.0f, 3.0f);
    return root;
  }

  private static Matrix4f queuedDirection(final Matrix4f draw, final MV root, final boolean rigidProp) throws Exception {
    final var renderer = new RenderEngine();
    final var object = new MeshObj("HD lighting test", new Mesh[0]);
    final var previous = new Matrix3f(lightDirectionMatrix_800c34e8);
    final var field = QueuedModelStandard.class.getDeclaredField("lightDirection");
    field.setAccessible(true);
    try {
      lightDirectionMatrix_800c34e8.identity();
      final var queued = rigidProp
        ? HdLighting.queueStandardRigidProp(renderer, object, draw, root, new MV())
        : HdLighting.queueStandard(renderer, object, draw, root);
      return new Matrix4f((Matrix4f)field.get(queued));
    } finally {
      lightDirectionMatrix_800c34e8.set(previous);
      object.delete();
    }
  }

  @AfterEach
  void clearProperties() {
    System.clearProperty("hd.lighting");
    System.clearProperty("hd.lighting.scale");
    System.clearProperty("hd.lighting.propPartRotation");
  }

  private static byte[] minimalTrls() {
    final ByteBuffer b = ByteBuffer.allocate(16 + 3 * 32 + 3 * 4).order(ByteOrder.LITTLE_ENDIAN);
    b.putInt(0x534c5254);
    b.putInt(1);
    b.putInt(3);
    b.putInt(3);
    // 3 positions (non-zero height)
    b.putFloat(0f).putFloat(0f).putFloat(0f);
    b.putFloat(1f).putFloat(0f).putFloat(0f);
    b.putFloat(0f).putFloat(1f).putFloat(0f);
    // 3 normals
    for(int i = 0; i < 3; i++) {
      b.putFloat(0f).putFloat(0f).putFloat(1f);
    }
    // 3 UVs
    for(int i = 0; i < 3; i++) {
      b.putFloat(0.5f).putFloat(0.5f);
    }
    // 3 indices
    b.putInt(0).putInt(1).putInt(2);
    return b.array();
  }

  @Test
  void defaultDecodeUsesLitFlag3AndFullVertexColour() throws Exception {
    assertTrue(HdLighting.isLit());
    assertEquals(1.0f, HdLighting.litColourScale(), 1e-6f);
    final float[] v = HdLighting.vertices(TrellisMeshData.decode(minimalTrls()));
    for(int i = 0; i < 3; i++) {
      final int o = i * 16;
      assertEquals(1.0f, v[o + 11], 1e-6f);
      assertEquals(1.0f, v[o + 12], 1e-6f);
      assertEquals(1.0f, v[o + 13], 1e-6f);
      assertEquals(1.0f, v[o + 14], 1e-6f);
      assertEquals(3.0f, v[o + 15], 1e-6f);
    }
  }

  @Test
  void unlitPropertyRestoresLegacyFlag2AndFullVertexColour() throws Exception {
    System.setProperty("hd.lighting", "unlit");
    assertFalse(HdLighting.isLit());
    final float[] v = HdLighting.vertices(TrellisMeshData.decode(minimalTrls()));
    for(int i = 0; i < 3; i++) {
      final int o = i * 16;
      assertEquals(1.0f, v[o + 11], 1e-6f);
      assertEquals(1.0f, v[o + 12], 1e-6f);
      assertEquals(1.0f, v[o + 13], 1e-6f);
      assertEquals(1.0f, v[o + 14], 1e-6f);
      assertEquals(2.0f, v[o + 15], 1e-6f);
    }
  }

  @Test
  void customScalePropertyAdjustsLitRgbAndRejectsInvalidValues() throws Exception {
    System.setProperty("hd.lighting.scale", "0.75");
    final TrellisMeshData mesh = TrellisMeshData.decode(minimalTrls());
    mesh.vertices()[11] = 0.5f;
    mesh.vertices()[14] = 0.25f;
    final float[] vertices = HdLighting.vertices(mesh);
    assertEquals(0.375f, vertices[11], 1e-6f);
    assertEquals(0.75f, vertices[12], 1e-6f);
    assertEquals(0.25f, vertices[14], 1e-6f);
    assertEquals(3.0f, vertices[15], 1e-6f);

    System.setProperty("hd.lighting.scale", "-1");
    assertEquals(1.0f, HdLighting.litColourScale(), 1e-6f);
    System.setProperty("hd.lighting.scale", "not-a-number");
    assertEquals(1.0f, HdLighting.litColourScale(), 1e-6f);
  }
}
