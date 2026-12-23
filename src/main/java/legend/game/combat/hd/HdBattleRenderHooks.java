package legend.game.combat.hd;

import legend.core.gte.MV;
import legend.game.combat.effects.EffectManagerData6c;
import org.joml.Vector3f;

import java.util.Map;

import static legend.game.Graphics.GsMulCoord2;
import static legend.game.Graphics.worldToScreenMatrix_800c3548;

public final class HdBattleRenderHooks {
  private HdBattleRenderHooks() { }

  public static void offsetNativePart(final Map<Integer, Vector3f> offsets, final int partIndex, final MV world, final MV screen) {
    final Vector3f offset = offsets == null ? null : offsets.get(partIndex);
    if(offset != null) {
      world.transfer.add(offset);
      screen.set(world);
      GsMulCoord2(worldToScreenMatrix_800c3548, screen);
    }
  }

  public static void offsetEffectOrigin(final EffectManagerData6c<?> manager, final Vector3f origin) {
    addOriginOffset(origin, HdBattleCorrections.effectOriginOffset(manager, origin));
  }

  public static Vector3f effectProjectionOrigin(final EffectManagerData6c<?> manager) {
    final Vector3f origin = manager.params_10.trans_04;
    final Vector3f offset = HdBattleCorrections.effectOriginOffset(manager, origin);
    return offset != null ? new Vector3f(origin).add(offset) : origin;
  }

  public static void addOriginOffset(final Vector3f origin, final Vector3f offset) {
    if(offset != null) {
      origin.add(offset);
    }
  }
}
