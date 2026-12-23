package legend.game.combat.hd;

import legend.core.gpu.Rect4i;
import legend.game.combat.bent.BattleEntity27c;
import legend.game.types.Model124;

/** One HD replacement body for a native battle model (Claude, 2026-11-23). */
interface HdBattleBody {
  /** The native model in the scene must be the exact part set the payload was fitted to. */
  boolean matches(Model124 model) throws Exception;

  /** Native part bits of the weapon this body replaces with an HD prop (Dart sword, Shana bow limbs and grip). */
  long propMask();

  /** True when an HD prop is loaded; without one the native weapon parts stay drawn while the native weapon is visible. */
  boolean hasProp();

  /** Configures temporary render offsets for native props carried by HD hands. */
  default void prepareNativeParts(final BattleEntity27c owner) { }

  default void clearNativeParts(final BattleEntity27c owner) { }

  /** Skins and queues the HD body, and the prop when {@code propVisible} (the native weapon was visible this frame), from the native part transforms of this frame. */
  void queue(Model124 model, boolean useScissor, Rect4i scissor, boolean propVisible);

  void delete();
}
