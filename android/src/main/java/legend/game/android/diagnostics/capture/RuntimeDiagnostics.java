package legend.game.android.diagnostics.capture;

import legend.game.android.diagnostics.DiagnosticsCategory;
import legend.game.android.diagnostics.DiagnosticsEvent;
import legend.game.android.diagnostics.DiagnosticsManager;

import java.util.Locale;

/**
 * One-shot runtime snapshot at session start: JVM, heap ceiling, ABIs and
 * thread count — the baseline a later "it got slow" report compares against.
 */
public final class RuntimeDiagnostics {
  private RuntimeDiagnostics() { }

  public static void capture() {
    final Runtime rt = Runtime.getRuntime();
    DiagnosticsManager.event(DiagnosticsEvent.Severity.INFO, DiagnosticsCategory.RUNTIME,
      "RuntimeDiagnostics",
      String.format(Locale.US,
        "Runtime: %s %s · heap max %d MB · cores %d · threads %d",
        System.getProperty("java.vm.name"), System.getProperty("java.vm.version"),
        rt.maxMemory() / (1024 * 1024), rt.availableProcessors(), Thread.activeCount()));
  }
}
