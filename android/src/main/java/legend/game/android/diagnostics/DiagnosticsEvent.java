package legend.game.android.diagnostics;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * One structured diagnostic event. Persisted two ways by the drain thread:
 * a human-readable line in the session .log and a JSON line in the .jsonl
 * sidecar the viewer parses.
 */
public final class DiagnosticsEvent {
  public enum Severity {
    TRACE, DEBUG, INFO, WARN, ERROR, FATAL;

    public static Severity fromLog4j(final org.apache.logging.log4j.Level level) {
      if(level == null) {
        return INFO;
      }
      return switch(level.getStandardLevel()) {
        case TRACE -> TRACE;
        case DEBUG -> DEBUG;
        case WARN -> WARN;
        case ERROR -> ERROR;
        case FATAL -> FATAL;
        default -> INFO;
      };
    }

    public boolean atLeast(final Severity other) {
      return this.ordinal() >= other.ordinal();
    }
  }

  public final long timestampMs;
  public final Severity severity;
  public final DiagnosticsCategory category;
  /** Logger name for engine events, short tag for platform events. */
  public final String source;
  public final String thread;
  public final String message;
  /** Full stack trace text, or null. */
  public final String exception;

  public DiagnosticsEvent(final long timestampMs, final Severity severity, final DiagnosticsCategory category,
                          final String source, final String thread, final String message, final String exception) {
    this.timestampMs = timestampMs;
    this.severity = severity;
    this.category = category;
    this.source = source;
    this.thread = thread;
    this.message = message;
    this.exception = exception;
  }

  public static DiagnosticsEvent of(final Severity severity, final DiagnosticsCategory category,
                                    final String source, final String message) {
    return new DiagnosticsEvent(System.currentTimeMillis(), severity, category, source,
      Thread.currentThread().getName(), message, null);
  }

  public static DiagnosticsEvent of(final Severity severity, final DiagnosticsCategory category,
                                    final String source, final String message, final Throwable t) {
    return new DiagnosticsEvent(System.currentTimeMillis(), severity, category, source,
      Thread.currentThread().getName(), message, stackTrace(t));
  }

  public static String stackTrace(final Throwable t) {
    final StringWriter sw = new StringWriter();
    t.printStackTrace(new PrintWriter(sw));
    return sw.toString();
  }

  private static final SimpleDateFormat TIME_FMT =
    new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US);

  /** Same layout as the verbose appender's PatternLayout. */
  public String toTextLine() {
    final StringBuilder sb = new StringBuilder(160);
    sb.append(TIME_FMT.format(new Date(this.timestampMs)))
      .append(" [").append(this.thread).append(' ').append(this.source).append("] ")
      .append(padRight(this.severity.name(), 5)).append(": ").append(this.message).append('\n');
    if(this.exception != null) {
      sb.append(this.exception);
      if(!this.exception.endsWith("\n")) {
        sb.append('\n');
      }
    }
    return sb.toString();
  }

  private static String padRight(final String s, final int w) {
    // String.repeat is API 33+ — pad manually for minSdk 26
    final StringBuilder sb = new StringBuilder(s);
    while(sb.length() < w) {
      sb.append(' ');
    }
    return sb.toString();
  }

  public JSONObject toJson() {
    final JSONObject o = new JSONObject();
    try {
      o.put("ts", this.timestampMs);
      o.put("sev", this.severity.name());
      o.put("cat", this.category.name());
      o.put("src", this.source);
      o.put("thr", this.thread);
      o.put("msg", this.message);
      if(this.exception != null) {
        o.put("exc", this.exception);
      }
    } catch(final JSONException ignored) { }
    return o;
  }

  public static DiagnosticsEvent fromJson(final String line) {
    try {
      final JSONObject o = new JSONObject(line);
      return new DiagnosticsEvent(
        o.optLong("ts"),
        severityOr(Severity.INFO, o.optString("sev")),
        categoryOr(DiagnosticsCategory.ENGINE, o.optString("cat")),
        o.optString("src"),
        o.optString("thr"),
        o.optString("msg"),
        o.has("exc") ? o.optString("exc") : null);
    } catch(final JSONException e) {
      return null;
    }
  }

  private static Severity severityOr(final Severity fallback, final String name) {
    try {
      return Severity.valueOf(name);
    } catch(final IllegalArgumentException e) {
      return fallback;
    }
  }

  private static DiagnosticsCategory categoryOr(final DiagnosticsCategory fallback, final String name) {
    try {
      return DiagnosticsCategory.valueOf(name);
    } catch(final IllegalArgumentException e) {
      return fallback;
    }
  }
}
