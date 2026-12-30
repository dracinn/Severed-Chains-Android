package legend.game.characters;

/** Android-only package access. FractionalStat.getCurrent() writes back when over max. */
public final class DashboardVitals {
  private DashboardVitals() {}

  public static int turns(final UnaryStatMod mod) {
    return mod.turns;
  }

  public static int current(final VitalsStat stat, final int maximum) {
    return Math.min(stat.value, maximum);
  }
}
