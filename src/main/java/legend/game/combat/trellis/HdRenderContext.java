package legend.game.combat.trellis;

import legend.core.renderer.QueuedModelTmd;
import legend.game.types.Model124;

import static legend.core.GameEngine.GPU;
import static legend.core.GameEngine.GTE;

/** Adapts HD draws to the pinned engine's projection, depth and scene lighting. */
public final class HdRenderContext {
  private HdRenderContext() { }

  public static QueuedModelTmd applyLegacyTmd(final QueuedModelTmd queued, final Model124 model) {
    return HdLighting.apply(queued
      .screenspaceOffset(GPU.getOffsetX() + GTE.getScreenOffsetX() - 184, GPU.getOffsetY() + GTE.getScreenOffsetY() - 120)
      .depthOffset(depthOffset(model))
      .usePs1Depth(model.usePs1Depth));
  }

  public static float depthOffset(final Model124 model) {
    return model.zOffset_a0 * 4;
  }
}
