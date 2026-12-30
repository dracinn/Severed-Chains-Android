package legend.game.android.diagnostics.ui;

import android.app.Activity;
import android.widget.LinearLayout;

import legend.game.android.AndroidEnv;
import legend.game.android.GameLog;
import legend.game.android.diagnostics.DiagnosticsAccess;
import legend.game.android.diagnostics.DiagnosticsManager;
import legend.game.android.diagnostics.DiagnosticsSession;
import legend.game.android.diagnostics.storage.DiagnosticsStorage;
import legend.game.android.diagnostics.storage.LogRepository;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * The overview card on the diagnostics hub: app/session identity, storage
 * location, per-session issue counts and crash state. Player-visible.
 */
public final class DiagnosticsDashboard {
  private DiagnosticsDashboard() { }

  public static LinearLayout build(final Activity activity) {
    final LinearLayout card = DiagUi.card(activity);
    card.addView(DiagUi.tag(activity, "OVERVIEW"));

    final DiagnosticsSession session = DiagnosticsManager.session();
    final int crashes = LogRepository.crashes().size();
    final int unsent = unsentCrashes();
    final String started = session != null
      ? new SimpleDateFormat("MMM d, HH:mm:ss", Locale.US).format(new Date(session.startMs)) : "—";

    card.addView(DiagUi.text(activity,
      "Severed Chains " + GameLog.appVersion(),
      DiagUi.TEXT, 13f, false));
    card.addView(DiagUi.text(activity,
      "Session " + (session != null ? session.id : "—") + " · started " + started,
      DiagUi.DIM, 11f, false));
    card.addView(DiagUi.text(activity,
      "Logs: " + DiagnosticsStorage.describeRoot(),
      DiagUi.DIM, 11f, false));
    card.addView(DiagUi.text(activity,
      "Shared storage access: " + (AndroidEnv.hasSharedStorageAccess() ? "granted" : "not granted"),
      DiagUi.DIM, 11f, false));

    final String issues;
    if(session != null) {
      issues = "This session: " + DiagnosticsManager.sessionErrorCount() + " errors · "
        + DiagnosticsManager.sessionWarningCount() + " warnings";
    } else {
      issues = "No active session";
    }
    card.addView(DiagUi.text(activity, issues,
      DiagnosticsManager.sessionErrorCount() > 0 ? DiagUi.ERR : DiagUi.DIM, 11.5f, false));

    final String crashText = crashes == 0 ? "No recorded crashes"
      : crashes + " crash log" + (crashes == 1 ? "" : "s")
        + (unsent > 0 ? " · " + unsent + " not yet reported" : "");
    card.addView(DiagUi.text(activity, crashText,
      crashes > 0 ? DiagUi.WARN : DiagUi.GREEN, 11.5f, false));

    if(DiagnosticsManager.droppedCount() > 0) {
      card.addView(DiagUi.text(activity,
        DiagnosticsManager.droppedCount() + " low-priority events dropped (log overflow)",
        DiagUi.FAINT, 10.5f, false));
    }
    return card;
  }

  private static int unsentCrashes() {
    int n = 0;
    for(final var e : LogRepository.crashes()) {
      if(e.name.endsWith(".log")) {
        n++;
      }
    }
    return n;
  }
}
