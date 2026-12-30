package legend.game.android.diagnostics.capture;

import legend.game.android.AndroidEnv;
import legend.game.android.GameLog;
import legend.game.android.GlesCompat;
import legend.game.android.diagnostics.DiagnosticsCategory;
import legend.game.android.diagnostics.DiagnosticsEvent;
import legend.game.android.diagnostics.DiagnosticsManager;

/**
 * Renderer/GPU diagnostic state. GL queries themselves only ever run on the
 * GL thread (AndroidWindow.dumpGlInfo → GameLog.logGlInfo); this class just
 * records the results plus backend/context events the UI and reports read.
 */
public final class GraphicsDiagnostics {
  private static String backend = "(not created)";
  private static int contextLosses;
  private static int surfaceRebinds;

  private GraphicsDiagnostics() { }

  /** Called from AndroidWindow once a context exists (GL thread). */
  public static void onContextCreated(final boolean angle) {
    backend = angle ? "ANGLE (GLES-over-Vulkan)" : "system GLES";
    DiagnosticsManager.event(DiagnosticsEvent.Severity.INFO, DiagnosticsCategory.GRAPHICS, "GL",
      "Renderer context created: " + backend
        + " · ES fallback level " + GlesCompat.fallbackLevel
        + " · geometry shaders " + (GlesCompat.geometryShaders ? "yes" : "no"));
  }

  /** Window EGL surface destroyed (context parked on the pbuffer). */
  public static void onSurfaceReleased() {
    contextLosses++;
    DiagnosticsManager.event(DiagnosticsEvent.Severity.WARN, DiagnosticsCategory.GRAPHICS, "GL",
      "Window surface released (context preserved on pbuffer)");
  }

  public static void onSurfaceBound(final int width, final int height) {
    surfaceRebinds++;
    DiagnosticsManager.event(DiagnosticsEvent.Severity.INFO, DiagnosticsCategory.GRAPHICS, "GL",
      "Window surface bound " + width + "x" + height);
  }

  public static String backend() {
    return backend;
  }

  public static int contextLosses() {
    return contextLosses;
  }

  public static int surfaceRebinds() {
    return surfaceRebinds;
  }

  /** Rendered text block for the developer screen. */
  public static String describe() {
    final String gl = GameLog.glInfo();
    return "Backend: " + backend + "\n"
      + "Selected driver: " + AndroidEnv.vulkanDriver() + "\n"
      + "GL fallback level: " + GlesCompat.fallbackLevel + "\n"
      + "Surface releases: " + contextLosses + " · rebinds: " + surfaceRebinds + "\n"
      + (gl.isEmpty() ? "(no GL context this session)" : gl);
  }
}
