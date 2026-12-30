package legend.game.android.diagnostics.capture;

import android.content.Context;
import android.util.Log;

import legend.game.android.GameLog;
import legend.game.android.diagnostics.DiagnosticsCategory;
import legend.game.android.diagnostics.DiagnosticsEvent;
import legend.game.android.diagnostics.DiagnosticsManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Best-effort native crash capture (diag_jni.c in libscopus): an
 * async-signal-safe SIGSEGV/SIGABRT/... handler writes a small marker
 * file into private storage, then the JVM unwinds normally. On the next
 * boot {@link #consumePending} turns the marker into a regular
 * crash-<ts>.log so it flows through CrashReporter like a Java crash.
 *
 * The handler does no allocation and no Java calls — a native crash must
 * not cause a second crash while reporting the first.
 */
public final class NativeDiagnostics {
  private static final String TAG = "SC-NativeDiag";
  private static final String MARKER = "native-crash.txt";

  private static boolean installed;

  private NativeDiagnostics() { }

  private static File markerFile(final Context context) {
    return new File(context.getFilesDir(), MARKER);
  }

  /** Installs the native handler. Safe to call early in onCreate. */
  public static void install(final Context context) {
    try {
      System.loadLibrary("scopus");
      nativeInstall(markerFile(context).getAbsolutePath());
      installed = true;
    } catch(final Throwable t) {
      Log.w(TAG, "Native crash handler unavailable", t);
    }
  }

  public static boolean installed() {
    return installed;
  }

  /**
   * If the previous run left a native crash marker, write it into a normal
   * crash-<ts>.log (with the engine-log tail) and remove the marker.
   */
  public static void consumePending() {
    final Context context = legend.game.android.AndroidEnv.context();
    if(context == null) {
      return;
    }
    final File marker = markerFile(context);
    if(!marker.isFile()) {
      return;
    }
    try {
      final String info;
      try(final FileInputStream in = new FileInputStream(marker)) {
        final java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        in.transferTo(buf);
        info = buf.toString(StandardCharsets.UTF_8.name());
      }
      GameLog.writeCrashLog(null, info);
      DiagnosticsManager.event(DiagnosticsEvent.Severity.FATAL, DiagnosticsCategory.JNI,
        TAG, "Previous session ended in a native crash:\n" + info.trim());
      Log.w(TAG, "Recovered native crash marker -> crash log");
    } catch(final IOException | RuntimeException e) {
      Log.w(TAG, "Failed to consume native crash marker", e);
    } finally {
      //noinspection ResultOfMethodCallIgnored
      marker.delete();
    }
  }

  private static native void nativeInstall(String markerPath);
}
