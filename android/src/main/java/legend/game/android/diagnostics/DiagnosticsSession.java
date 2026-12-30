package legend.game.android.diagnostics;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;

/** One app boot's diagnostic identity and file names. */
public final class DiagnosticsSession {
  public final String id;
  public final long startMs;
  /** "sessions/session-20261230-160000" — basename without extension. */
  public final String baseName;

  DiagnosticsSession() {
    this.startMs = System.currentTimeMillis();
    this.id = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date(this.startMs))
      + "-" + UUID.randomUUID().toString().substring(0, 8);
    this.baseName = "sessions/session-" + this.id;
  }

  public String logName() {
    return this.baseName + ".log";
  }

  public String jsonlName() {
    return this.baseName + ".jsonl";
  }
}
