package legend.game.combat.hd;

import legend.core.gte.MV;
import legend.game.combat.effects.AdditionSparksEffect08;
import legend.game.combat.effects.EffectManagerData6c;
import legend.game.combat.effects.EffectManagerParams;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static legend.game.Graphics.GsMulCoord2;
import static legend.game.Graphics.worldToScreenMatrix_800c3548;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

class HdBattleRenderHooksTest {
  @Test
  void onlyMatchingNativePartRecomputesScreenTransformFromCorrectedWorld() {
    final MV camera = worldToScreenMatrix_800c3548;
    final MV originalCamera = new MV(camera);
    try {
      camera.rotationY(0.5f);
      camera.transfer.set(10, 20, 30);
      final MV world = new MV();
      world.rotationX(0.25f);
      world.transfer.set(1, 2, 3);
      final MV screen = new MV(world);
      GsMulCoord2(camera, screen);
      final MV nativeScreen = new MV(screen);
      final Vector3f delta = new Vector3f(4, -6, 8);

      HdBattleRenderHooks.offsetNativePart(null, 2, world, screen);
      HdBattleRenderHooks.offsetNativePart(Map.of(3, delta), 2, world, screen);
      assertEquals(new Vector3f(1, 2, 3), world.transfer);
      assertEquals(nativeScreen, screen);
      assertEquals(nativeScreen.transfer, screen.transfer);

      final MV expectedWorld = new MV(world);
      expectedWorld.transfer.set(5, -4, 11);
      final MV expectedScreen = new MV(expectedWorld);
      GsMulCoord2(camera, expectedScreen);
      HdBattleRenderHooks.offsetNativePart(Map.of(2, delta), 2, world, screen);
      assertEquals(expectedWorld, world);
      assertEquals(expectedWorld.transfer, world.transfer);
      assertEquals(expectedScreen, screen);
      assertEquals(expectedScreen.transfer, screen.transfer);
      assertEquals(new Vector3f(4, -6, 8), delta);
    } finally {
      camera.set(originalCamera);
    }
  }

  @Test
  void effectProjectionCopiesOnlyMatchingOriginsAndKeepsLatchedOffset() throws ReflectiveOperationException {
    final var manager = new EffectManagerData6c<>(null, "effect fixture", new EffectManagerParams.VoidType());
    final Vector3f origin = manager.params_10.trans_04.set(10, 20, 30);
    final Vector3f delta = new Vector3f(2, -3, 5);
    // Seed the existing correction policy without loading a rig or changing its production API.
    final var target = HdBattleCorrections.class.getDeclaredField("activeEffectTarget");
    target.setAccessible(true);
    final var constructor = target.getType().getDeclaredConstructor(Vector3f.class, Vector3f.class, float.class);
    constructor.setAccessible(true);
    final Object previous = target.get(null);
    final var latches = HdBattleCorrections.class.getDeclaredField("LATCHED_EFFECT_OFFSETS");
    latches.setAccessible(true);
    try {
      target.set(null, constructor.newInstance(new Vector3f(origin), delta, 5.0f));
      assertSame(origin, HdBattleRenderHooks.effectProjectionOrigin(manager));

      manager.effect_44 = new AdditionSparksEffect08(0, 1, 1, 0, 0, 0);
      final Vector3f distant = new Vector3f(20, 20, 30);
      HdBattleRenderHooks.offsetEffectOrigin(manager, distant);
      assertEquals(new Vector3f(20, 20, 30), distant);

      final Vector3f projected = HdBattleRenderHooks.effectProjectionOrigin(manager);
      assertNotSame(origin, projected);
      assertEquals(new Vector3f(12, 17, 35), projected);
      assertEquals(new Vector3f(10, 20, 30), origin);

      target.set(null, null);
      final Vector3f world = new Vector3f(20, 30, 40);
      HdBattleRenderHooks.offsetEffectOrigin(manager, world);
      assertEquals(new Vector3f(22, 27, 45), world);
      assertEquals(new Vector3f(10, 20, 30), origin);
    } finally {
      ((Map<?, ?>)latches.get(null)).remove(manager);
      target.set(null, previous);
    }
  }
}
