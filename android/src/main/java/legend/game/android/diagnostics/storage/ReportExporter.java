package legend.game.android.diagnostics.storage;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;

import legend.game.android.GameLog;
import legend.game.android.diagnostics.DiagnosticsManager;
import legend.game.android.diagnostics.ShareProvider;
import legend.game.android.diagnostics.DiagnosticsSession;
import legend.game.android.diagnostics.capture.PerformanceDiagnostics;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Builds the shareable diagnostics ZIP under logs/reports/. Only files this
 * subsystem produced are included — never saves, disc images or config —
 * so a report can't leak personal data by construction.
 */
public final class ReportExporter {
  private static final String TAG = "SC-ReportExport";

  private ReportExporter() { }

  /**
   * Writes reports/report-<ts>.zip into the logs dir. Returns the storage
   * entry so the caller can share or open it. Runs compression on the
   * caller's thread — invoke off the UI/render thread.
   */
  public static DiagnosticsStorage.Entry export(final Context context) throws IOException {
    final String name = "report-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".zip";

    try(final OutputStream raw = DiagnosticsStorage.create("reports/" + name);
        final ZipOutputStream zip = new ZipOutputStream(raw)) {

      final DiagnosticsSession session = DiagnosticsManager.session();

      // manifest.json — what the report is and what it contains
      final JSONObject manifest = new JSONObject();
      try {
        manifest.put("format", 1);
        manifest.put("generated", new Date().toString());
        manifest.put("app", GameLog.appVersion());
        manifest.put("session", session != null ? session.id : JSONObject.NULL);
      } catch(final JSONException ignored) { }
      put(zip, "manifest.json", manifest.toString().getBytes());

      // report.json — issue summary
      final JSONObject report = new JSONObject();
      try {
        report.put("errors", DiagnosticsManager.sessionErrorCount());
        report.put("warnings", DiagnosticsManager.sessionWarningCount());
        report.put("dropped_events", DiagnosticsManager.droppedCount());
        report.put("access", DiagnosticsManager.access().name());
      } catch(final JSONException ignored) { }
      put(zip, "report.json", report.toString().getBytes());

      put(zip, "device/device-info.json", GameLog.deviceBlock().getBytes());
      final String gl = GameLog.glInfo();
      put(zip, "device/graphics-info.json",
        (gl.isEmpty() ? "(no GL context was created this session)\n" : gl).getBytes());

      // Recent sessions (text + structured), capped so the zip stays sane
      addFiles(zip, LogRepository.sessionLogs(), "sessions/", 3);
      addFiles(zip, LogRepository.sessions(), "sessions/", 3);

      // Unsent + recently-sent crashes
      addFiles(zip, LogRepository.crashes(), "crashes/", 5);

      // Perf sampling from this boot
      final String perf = PerformanceDiagnostics.csv();
      if(!perf.isEmpty()) {
        put(zip, "performance/samples.csv", perf.getBytes());
      }
    }

    for(final DiagnosticsStorage.Entry e : LogRepository.reports()) {
      if(e.name.equals(name)) {
        return e;
      }
    }
    throw new IOException("report written but not found: " + name);
  }

  private static void addFiles(final ZipOutputStream zip, final List<DiagnosticsStorage.Entry> files,
                               final String prefix, final int max) throws IOException {
    final int from = Math.max(0, files.size() - max);
    for(int i = from; i < files.size(); i++) {
      final DiagnosticsStorage.Entry e = files.get(i);
      zip.putNextEntry(new ZipEntry(prefix + e.name));
      try(final InputStream in = DiagnosticsStorage.open(e)) {
        in.transferTo(zip);
      } catch(final IOException ignored) {
        // A vanished log shouldn't sink the whole report
      }
      zip.closeEntry();
    }
  }

  private static void put(final ZipOutputStream zip, final String name, final byte[] data) throws IOException {
    zip.putNextEntry(new ZipEntry(name));
    zip.write(data);
    zip.closeEntry();
  }

  /**
   * Shares a report entry via ACTION_SEND. The report is staged into the
   * app-private share dir and handed out as a ShareProvider content URI so
   * receivers always see the real filename — MediaStore URIs surface as a
   * numeric row id to targets that don't resolve DISPLAY_NAME.
   */
  public static void share(final Context context, final DiagnosticsStorage.Entry report) {
    final Uri uri;
    try {
      uri = ShareProvider.stagedUri(context, report);
    } catch(final IOException e) {
      Log.w(TAG, "Share staging failed", e);
      return;
    }

    final Intent send = new Intent(Intent.ACTION_SEND)
      .setType("application/zip")
      .putExtra(Intent.EXTRA_STREAM, uri)
      .putExtra(Intent.EXTRA_SUBJECT, "Severed Chains diagnostics " + report.name)
      .putExtra(Intent.EXTRA_TITLE, report.name)
      .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    // ClipData is what actually grants the URI to the sharesheet/preview —
    // EXTRA_STREAM alone leaves the resolver unable to read the provider.
    send.setClipData(android.content.ClipData.newUri(context.getContentResolver(), report.name, uri));
    context.startActivity(Intent.createChooser(send, "Share diagnostics report"));
  }
}
