package legend.game.android.diagnostics.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import legend.game.android.AndroidEnv;
import legend.game.android.GameLog;
import legend.game.android.diagnostics.DiagnosticsAccess;
import legend.game.android.diagnostics.DiagnosticsManager;
import legend.game.android.diagnostics.storage.DiagnosticsStorage;
import legend.game.android.diagnostics.storage.LogRepository;
import legend.game.android.diagnostics.storage.ReportExporter;

/**
 * Diagnostics hub — launchable without the game engine, which is the point:
 * when renderer or engine init dies, this screen is still reachable from
 * the launcher.
 *
 * Player access always; tapping the version line 7× unlocks developer
 * diagnostics on release builds (debug builds have it from the start).
 */
public class DiagnosticsActivity extends Activity {
  private static final int UNLOCK_TAPS = 7;

  private LinearLayout column;
  private int versionTaps;
  private long lastTapMs;

  @Override
  protected void onCreate(final Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    if(AndroidEnv.context() == null) {
      AndroidEnv.init(this);
    }
    if(DiagnosticsManager.session() == null) {
      GameLog.init(this);
      DiagnosticsManager.init(this);
    }
    this.column = DiagUi.scaffold(this, "Diagnostics", "Logs and crash reports — no root or ADB needed");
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

    this.column.addView(DiagnosticsDashboard.build(this));
    this.column.addView(spacer(14));

    // Issues — warnings + errors across recent sessions
    final LinearLayout issuesCard = DiagUi.card(this);
    issuesCard.addView(DiagUi.tag(this, "LOGS"));
    issuesCard.addView(row("Issues",
      "Warnings and errors from recent sessions",
      () -> open(LogViewerActivity.class, LogViewerActivity.EXTRA_MIN_SEVERITY, "WARN")));
    if(DiagnosticsManager.access() == DiagnosticsAccess.DEVELOPER) {
      issuesCard.addView(row("Live log viewer",
        "Full stream · filters · search",
        () -> startActivity(new Intent(this, LogViewerActivity.class))));
    }
    this.column.addView(issuesCard);
    this.column.addView(spacer(14));

    // Crashes
    final LinearLayout crashCard = DiagUi.card(this);
    crashCard.addView(DiagUi.tag(this, "CRASH HISTORY"));
    crashCard.addView(row("Crash logs",
      LogRepository.crashes().size() + " recorded",
      () -> startActivity(new Intent(this, CrashHistoryActivity.class))));
    this.column.addView(crashCard);
    this.column.addView(spacer(14));

    // Export
    final LinearLayout exportCard = DiagUi.card(this);
    exportCard.addView(DiagUi.tag(this, "REPORT"));
    exportCard.addView(DiagUi.text(this,
      "Bundles device, graphics and session logs into a ZIP you can share. "
        + "Never includes saves, disc images or personal files.",
      DiagUi.DIM, 11f, false));
    final android.widget.Button export = DiagUi.button(this, "Export diagnostics ZIP", true);
    final LinearLayout.LayoutParams exportLp = new LinearLayout.LayoutParams(
      android.view.ViewGroup.LayoutParams.MATCH_PARENT, DiagUi.dp(this, 44));
    exportLp.topMargin = DiagUi.dp(this, 10);
    exportCard.addView(export, exportLp);
    export.setOnClickListener(v -> this.exportReport());
    this.column.addView(exportCard);
    this.column.addView(spacer(14));

    if(DiagnosticsManager.access() == DiagnosticsAccess.DEVELOPER) {
      final LinearLayout devCard = DiagUi.card(this);
      devCard.addView(DiagUi.tag(this, "DEVELOPER"));
      devCard.addView(row("Developer diagnostics",
        "Renderer · performance · sessions · tools",
        () -> startActivity(new Intent(this, DeveloperDiagnosticsActivity.class))));
      this.column.addView(devCard);
      this.column.addView(spacer(14));
    }

    // Footer: version — the hidden dev-mode unlock (7 taps, ≤2s apart)
    final TextView version = DiagUi.text(this,
      "v" + GameLog.appVersion()
        + (DiagnosticsManager.access() == DiagnosticsAccess.DEVELOPER ? " · developer mode" : ""),
      DiagUi.FAINT, 10, false);
    version.setGravity(Gravity.CENTER);
    version.setPadding(0, DiagUi.dp(this, 8), 0, 0);
    version.setOnClickListener(v -> this.onVersionTap());
    this.column.addView(version);
  }

  private void onVersionTap() {
    if(DiagnosticsManager.access() == DiagnosticsAccess.DEVELOPER) {
      return;
    }
    final long now = System.currentTimeMillis();
    if(now - this.lastTapMs > 2000) {
      this.versionTaps = 0;
    }
    this.lastTapMs = now;
    if(++this.versionTaps >= UNLOCK_TAPS) {
      this.versionTaps = 0;
      AndroidEnv.setDevDiagnostics(true);
      Toast.makeText(this, "Developer diagnostics enabled", Toast.LENGTH_LONG).show();
      DiagnosticsManager.event(legend.game.android.diagnostics.DiagnosticsEvent.Severity.INFO,
        legend.game.android.diagnostics.DiagnosticsCategory.LIFECYCLE, "Diagnostics",
        "Developer diagnostics unlocked");
      this.rebuild();
    } else if(this.versionTaps >= 3) {
      Toast.makeText(this, (UNLOCK_TAPS - this.versionTaps) + " taps to developer mode",
        Toast.LENGTH_SHORT).show();
    }
  }

  private boolean exporting;

  private void exportReport() {
    if(this.exporting) {
      return;
    }
    this.exporting = true;
    Toast.makeText(this, "Building report…", Toast.LENGTH_SHORT).show();
    new Thread(() -> {
      try {
        final legend.game.android.diagnostics.storage.DiagnosticsStorage.Entry report =
          ReportExporter.export(this);
        DiagnosticsManager.event(legend.game.android.diagnostics.DiagnosticsEvent.Severity.INFO,
          legend.game.android.diagnostics.DiagnosticsCategory.STORAGE, "Diagnostics",
          "Exported diagnostics report " + report.relName());
        this.runOnUiThread(() -> {
          this.exporting = false;
          try {
            ReportExporter.share(this, report);
          } catch(final RuntimeException e) {
            Toast.makeText(this, "Saved: " + DiagnosticsStorage.describeRoot() + "/" + report.relName(),
              Toast.LENGTH_LONG).show();
          }
        });
      } catch(final Exception e) {
        this.runOnUiThread(() -> {
          this.exporting = false;
          Toast.makeText(this, "Export failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        });
      }
    }, "sc-diag-export").start();
  }

  private View row(final String title, final String sub, final Runnable action) {
    final android.view.View row = DiagUi.row(this, title, sub, true);
    row.setOnClickListener(v -> action.run());
    return row;
  }

  private View spacer(final int dp) {
    final View v = new View(this);
    v.setLayoutParams(new LinearLayout.LayoutParams(1, DiagUi.dp(this, dp)));
    return v;
  }

  private <T extends Activity> void open(final Class<T> cls, final String extra, final String value) {
    final Intent intent = new Intent(this, cls);
    intent.putExtra(extra, value);
    this.startActivity(intent);
  }
}
