package legend.game.android.diagnostics.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import legend.game.android.AndroidEnv;
import legend.game.android.GameLog;
import legend.game.android.diagnostics.DiagnosticsAccess;
import legend.game.android.diagnostics.DiagnosticsManager;
import legend.game.android.diagnostics.capture.GraphicsDiagnostics;
import legend.game.android.diagnostics.capture.NativeDiagnostics;
import legend.game.android.diagnostics.storage.DiagnosticsStorage;
import legend.game.android.diagnostics.storage.LogRepository;
import legend.game.android.diagnostics.storage.LogRotation;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Developer-only diagnostics hub: renderer block, live performance,
 * per-session viewers, verbose logging control and log management.
 * Reachable only while {@link DiagnosticsManager#access()} is DEVELOPER.
 */
public class DeveloperDiagnosticsActivity extends Activity {
  private LinearLayout column;

  @Override
  protected void onCreate(final Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    if(DiagnosticsManager.access() != DiagnosticsAccess.DEVELOPER) {
      this.finish();
      return;
    }
    this.column = DiagUi.scaffold(this, "Developer diagnostics", null);
    this.rebuild();
  }

  @Override
  protected void onResume() {
    super.onResume();
    if(this.column != null) {
      this.rebuild();
    }
  }

  private void rebuild() {
    this.column.removeAllViews();

    // --- Renderer --------------------------------------------------------
    final LinearLayout gfxCard = DiagUi.card(this);
    gfxCard.addView(DiagUi.tag(this, "RENDERER"));
    gfxCard.addView(DiagUi.text(this, GraphicsDiagnostics.describe(), DiagUi.TEXT, 11f, false));
    this.column.addView(gfxCard);
    this.column.addView(spacer(14));

    // --- Tools -------------------------------------------------------------
    final LinearLayout toolsCard = DiagUi.card(this);
    toolsCard.addView(DiagUi.tag(this, "TOOLS"));
    toolsCard.addView(this.row("Performance", "Frame times · heap · GC",
      () -> this.startActivity(new Intent(this, PerformanceActivity.class))));
    toolsCard.addView(this.row("Live log viewer", "All severities · categories · regex search",
      () -> this.startActivity(new Intent(this, LogViewerActivity.class))));

    final String verboseState = AndroidEnv.debugLogging() || GameLog.isDebuggable()
      ? "verbose engine log on" : "verbose engine log off";
    toolsCard.addView(this.row("Verbose engine logging", verboseState, this::toggleVerbose));

    toolsCard.addView(this.row("Native crash handler",
      NativeDiagnostics.installed() ? "installed (signal trap → marker file)" : "not installed",
      () -> Toast.makeText(this,
        NativeDiagnostics.installed() ? "Handler armed" : "libscopus failed to load",
        Toast.LENGTH_SHORT).show()));

    toolsCard.addView(this.row("Clear diagnostic logs",
      "Sessions + reports + verbose logs (crash logs kept)",
      this::confirmClear));
    this.column.addView(toolsCard);
    this.column.addView(spacer(14));

    // --- Sessions --------------------------------------------------------
    final LinearLayout sessCard = DiagUi.card(this);
    sessCard.addView(DiagUi.tag(this, "SESSIONS"));
    final List<DiagnosticsStorage.Entry> sessions = LogRepository.sessions();
    if(sessions.isEmpty()) {
      sessCard.addView(DiagUi.text(this, "No sessions recorded.", DiagUi.DIM, 12, false));
    } else {
      for(int i = sessions.size() - 1; i >= 0; i--) {
        final DiagnosticsStorage.Entry e = sessions.get(i);
        final String date = new SimpleDateFormat("MMM d, HH:mm:ss", Locale.US)
          .format(new Date(e.lastModified));
        sessCard.addView(this.row(e.name.replace(".jsonl", ""),
          date + " · " + (e.size / 1024) + " KB", () -> {
            final Intent intent = new Intent(this, LogViewerActivity.class);
            intent.putExtra(LogViewerActivity.EXTRA_SESSION_FILE, e.name);
            intent.putExtra(LogViewerActivity.EXTRA_MIN_SEVERITY, "TRACE");
            this.startActivity(intent);
          }));
      }
    }
    this.column.addView(sessCard);
    this.column.addView(spacer(14));

    final TextView storage = DiagUi.text(this,
      "Storage: " + DiagnosticsStorage.describeRoot(), DiagUi.FAINT, 10, false);
    storage.setPadding(0, DiagUi.dp(this, 6), 0, 0);
    this.column.addView(storage);
  }

  private void toggleVerbose() {
    final boolean enable = !AndroidEnv.debugLogging();
    AndroidEnv.setDebugLogging(enable);
    if(enable) {
      GameLog.attachVerboseAppender();
    }
    Toast.makeText(this,
      enable ? "Verbose logging on — full boot logs need a restart"
             : "Verbose logging off from next launch",
      Toast.LENGTH_LONG).show();
    this.rebuild();
  }

  private void confirmClear() {
    new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
      .setTitle("Clear diagnostic logs?")
      .setMessage("Deletes session logs, exported reports and verbose logs. Crash logs are kept.")
      .setPositiveButton("Clear", (d, w) -> {
        final int n = LogRotation.clearDiagnostics();
        Toast.makeText(this, n + " files deleted", Toast.LENGTH_SHORT).show();
        this.rebuild();
      })
      .setNegativeButton("Cancel", null)
      .show();
  }

  private View row(final String title, final String sub, final Runnable action) {
    final View row = DiagUi.row(this, title, sub, true);
    row.setOnClickListener(v -> action.run());
    return row;
  }

  private View spacer(final int dp) {
    final View v = new View(this);
    v.setLayoutParams(new LinearLayout.LayoutParams(1, DiagUi.dp(this, dp)));
    return v;
  }
}
