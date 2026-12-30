package legend.game.android;

import android.content.Context;
import android.content.SharedPreferences;

/** Persistent lower-screen dashboard preferences. Safe to read from both UI and game threads. */
public final class DashboardPrefs {
  public static final int TURN_LOWER = 0;
  public static final int TURN_BOTH = 1;
  public static final int TURN_UPPER = 2;

  private static final String FILE = "sc_dashboard_prefs";
  private static final String KEY_TURN_ROUTE = "turn_route";
  private static final String KEY_ENEMIES = "show_enemies";
  private static final String KEY_EXPLORATION = "show_exploration";
  private static final String KEY_PORTRAITS = "show_portraits";
  private static final String KEY_AUTO_MAP = "auto_world_map";
  private static final String KEY_HIDE_UPPER_HUD = "hide_upper_battle_hud";

  private static volatile int turnRoute = TURN_LOWER;
  private static volatile boolean showEnemies = true;
  private static volatile boolean showExploration = true;
  private static volatile boolean showPortraits = true;
  private static volatile boolean autoWorldMap = true;
  private static volatile boolean hideUpperBattleHud = true;
  private static volatile boolean loaded;

  private DashboardPrefs() {}

  public static void load(final Context context) {
    if(loaded || context == null) return;
    final SharedPreferences prefs = context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    turnRoute = clampRoute(prefs.getInt(KEY_TURN_ROUTE, TURN_LOWER));
    showEnemies = prefs.getBoolean(KEY_ENEMIES, true);
    showExploration = prefs.getBoolean(KEY_EXPLORATION, true);
    showPortraits = prefs.getBoolean(KEY_PORTRAITS, true);
    autoWorldMap = prefs.getBoolean(KEY_AUTO_MAP, true);
    hideUpperBattleHud = prefs.getBoolean(KEY_HIDE_UPPER_HUD, true);
    loaded = true;
  }

  private static int clampRoute(final int value) {
    return value == TURN_BOTH || value == TURN_UPPER ? value : TURN_LOWER;
  }

  public static int turnRoute() {
    return turnRoute;
  }

  public static String turnRouteLabel() {
    return switch(turnRoute) {
      case TURN_BOTH -> "Both Screens";
      case TURN_UPPER -> "Upper Only";
      default -> "Lower Only";
    };
  }

  public static boolean showEnemies() {
    return showEnemies;
  }

  public static boolean showExploration() {
    return showExploration;
  }

  public static boolean showPortraits() {
    return showPortraits;
  }

  public static boolean autoWorldMap() {
    return autoWorldMap;
  }

  public static boolean hideUpperBattleHud() {
    return hideUpperBattleHud;
  }

  public static void cycleTurnRoute(final Context context) {
    turnRoute = (turnRoute + 1) % 3;
    save(context);
  }

  public static void toggleHideUpperBattleHud(final Context context) {
    hideUpperBattleHud = !hideUpperBattleHud;
    save(context);
  }

  public static void toggleEnemies(final Context context) {
    showEnemies = !showEnemies;
    save(context);
  }

  public static void toggleExploration(final Context context) {
    showExploration = !showExploration;
    save(context);
  }

  public static void togglePortraits(final Context context) {
    showPortraits = !showPortraits;
    save(context);
  }

  public static void toggleAutoWorldMap(final Context context) {
    autoWorldMap = !autoWorldMap;
    save(context);
  }

  private static void save(final Context context) {
    if(context == null) return;
    context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
      .putInt(KEY_TURN_ROUTE, turnRoute)
      .putBoolean(KEY_ENEMIES, showEnemies)
      .putBoolean(KEY_EXPLORATION, showExploration)
      .putBoolean(KEY_PORTRAITS, showPortraits)
      .putBoolean(KEY_AUTO_MAP, autoWorldMap)
      .putBoolean(KEY_HIDE_UPPER_HUD, hideUpperBattleHud)
      .apply();
  }
}
