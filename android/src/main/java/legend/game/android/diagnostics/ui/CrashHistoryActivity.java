package legend.game.android.diagnostics.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import legend.game.android.diagnostics.ShareProvider;
import legend.game.android.diagnostics.storage.DiagnosticsStorage;
import legend.game.android.diagnostics.storage.LogRepository;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Crash log history: every crash-<ts>.log (and .log.sent) with its
 * upload status. Tap for the full text; share hands the file to the
 * system share sheet.
 */
public class CrashHistoryActivity extends Activity {
  private LinearLayout column;

  @Override
  protected void onCreate(final Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    this.column = DiagUi.scaffold(this, "Crash history",
      "Newest first · .sent = uploaded to the crash relay");
    this.rebuild();
  }

  private void rebuild() {
    final List<DiagnosticsStorage.Entry> crashes = LogRepository.crashes();
    if(crashes.isEmpty()) {
      this.column.addView(DiagUi.text(this, "No crashes recorded.", DiagUi.GREEN, 13, false));
      return;
    }

    for(int i = crashes.size() - 1; i >= 0; i--) {
      final DiagnosticsStorage.Entry e = crashes.get(i);
      final boolean sent = e.name.endsWith(".sent");
      final String date = new SimpleDateFormat("MMM d yyyy, HH:mm", Locale.US)
        .format(new Date(e.lastModified));
      final String sub = date + " · " + (e.size / 1024) + " KB" + (sent ? " · sent" : " · not reported");
      final View row = DiagUi.row(this, e.name.replace(".sent", ""), sub, true);
      row.setOnClickListener(v -> this.showCrash(e));
      this.column.addView(row);
    }
  }

  private void showCrash(final DiagnosticsStorage.Entry e) {
    final String body;
    try {
      body = DiagnosticsStorage.readText(e);
    } catch(final IOException ex) {
      Toast.makeText(this, "Can't read " + e.name, Toast.LENGTH_SHORT).show();
      return;
    }

    // Cap the preview at the head — the full file is in the report ZIP anyway
    final String preview = body.length() > 60_000 ? body.substring(0, 60_000) + "\n…(truncated)" : body;
    new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
      .setTitle(e.name)
      .setMessage(preview)
      .setPositiveButton("Close", null)
      .setNeutralButton("Share", (d, w) -> this.share(e))
      .show();
  }

  private void share(final DiagnosticsStorage.Entry e) {
    // Same ShareProvider strategy as ReportExporter: stage into the private
    // share dir so receivers get a content:// URI with the real filename.
    final Uri uri;
    try {
      uri = ShareProvider.stagedUri(this, e);
    } catch(final IOException | RuntimeException ex) {
      Toast.makeText(this, "Saved at " + DiagnosticsStorage.describeRoot() + "/" + e.relName(),
        Toast.LENGTH_LONG).show();
      return;
    }
    final Intent send = new Intent(Intent.ACTION_SEND)
      .setType("text/plain")
      .putExtra(Intent.EXTRA_STREAM, uri)
      .putExtra(Intent.EXTRA_SUBJECT, "Severed Chains crash log " + e.name)
      .putExtra(Intent.EXTRA_TITLE, e.name)
      .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    send.setClipData(android.content.ClipData.newUri(this.getContentResolver(), e.name, uri));
    this.startActivity(Intent.createChooser(send, "Share crash log"));
  }
}
