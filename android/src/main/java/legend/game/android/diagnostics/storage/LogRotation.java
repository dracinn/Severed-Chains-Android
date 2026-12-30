package legend.game.android.diagnostics.storage;

import java.util.ArrayList;
import java.util.List;

/**
 * Retention policy for the diagnostics subdirs: session pairs
 * (.log + .jsonl share the session-<id> base name), reports and legacy
 * debug-*.log files. Crashes are pruned separately by GameLog so pending
 * uploads are never rotated away.
 */
public final class LogRotation {
  /** Sessions kept (each = .log + .jsonl pair). */
  private static final int MAX_SESSIONS = 10;
  private static final int MAX_REPORTS = 5;

  private LogRotation() { }

  /** Call at startup (after DiagnosticsManager opens the current session). */
  public static void prune() {
    pruneSessions();
    pruneReports();
  }

  private static void pruneSessions() {
    final List<DiagnosticsStorage.Entry> files = DiagnosticsStorage.list("sessions");
    // Group by session base name so the .log/.jsonl pair dies together.
    final List<String> baseNames = new ArrayList<>();
    for(final DiagnosticsStorage.Entry e : files) {
      final String base = e.name.replaceFirst("\\.(log|jsonl)$", "");
      if(!baseNames.contains(base)) {
        baseNames.add(base);
      }
    }
    // list() is oldest-first — everything beyond the newest N sessions goes.
    final int excess = baseNames.size() - MAX_SESSIONS;
    if(excess <= 0) {
      return;
    }
    final List<String> drop = baseNames.subList(0, excess);
    for(final DiagnosticsStorage.Entry e : files) {
      if(drop.contains(e.name.replaceFirst("\\.(log|jsonl)$", ""))) {
        DiagnosticsStorage.delete(e);
      }
    }
  }

  private static void pruneReports() {
    final List<DiagnosticsStorage.Entry> files = DiagnosticsStorage.list("reports");
    for(int i = 0; i < files.size() - MAX_REPORTS; i++) {
      DiagnosticsStorage.delete(files.get(i));
    }
  }

  /**
   * Player-initiated wipe: sessions + reports + verbose logs. Crash logs and
   * the live session's open files stay — deleting files a writer still holds
   * would silently swallow the rest of the session's events.
   */
  public static int clearDiagnostics() {
    final legend.game.android.diagnostics.DiagnosticsSession live =
      legend.game.android.diagnostics.DiagnosticsManager.session();
    final String liveBase = live == null ? null : "session-" + live.id + ".";
    int deleted = 0;
    for(final String subdir : new String[] {"sessions", "reports"}) {
      for(final DiagnosticsStorage.Entry e : DiagnosticsStorage.list(subdir)) {
        if(liveBase != null && e.name.startsWith(liveBase)) {
          continue;
        }
        DiagnosticsStorage.delete(e);
        deleted++;
      }
    }
    final String liveVerbose = legend.game.android.GameLog.currentVerboseLog();
    for(final DiagnosticsStorage.Entry e : DiagnosticsStorage.list("")) {
      if(e.name.startsWith("debug-") && !e.name.equals(liveVerbose)) {
        DiagnosticsStorage.delete(e);
        deleted++;
      }
    }
    return deleted;
  }
}
