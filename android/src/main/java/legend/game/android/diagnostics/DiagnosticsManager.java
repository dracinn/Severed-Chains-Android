package legend.game.android.diagnostics;

import android.content.Context;
import android.util.Log;

import legend.game.android.AndroidEnv;
import legend.game.android.GameLog;
import legend.game.android.diagnostics.capture.AnrWatchdog;
import legend.game.android.diagnostics.capture.NativeDiagnostics;
import legend.game.android.diagnostics.storage.DiagnosticsStorage;
import legend.game.android.diagnostics.storage.LogRotation;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Appender;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.NullConfiguration;
import org.apache.logging.log4j.core.config.Property;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Central coordinator for the in-app diagnostics subsystem: owns the
 * session, the bounded async event queue and its drain thread, and the
 * log4j appender that feeds engine events into the session log.
 *
 * Every engine event lands in
 * Documents/Severed Chains/logs/sessions/session-<id>.log (text) plus a
 * .jsonl sidecar the viewer parses. Writing happens only on the drain
 * thread — logging on the render thread never touches disk, and logging
 * failures can never crash the game.
 */
public final class DiagnosticsManager {
  private static final String TAG = "SC-Diagnostics";
  /** Pending-event cap; overflow drops sub-WARN events first. */
  private static final int QUEUE_CAP = 2000;

  private static DiagnosticsSession session;
  private static final ArrayBlockingQueue<DiagnosticsEvent> queue = new ArrayBlockingQueue<>(QUEUE_CAP);
  private static final AtomicInteger dropped = new AtomicInteger();
  private static final AtomicInteger sessionErrors = new AtomicInteger();
  private static final AtomicInteger sessionWarnings = new AtomicInteger();

  private static OutputStream logStream;
  private static OutputStream jsonlStream;
  private static Thread drainThread;
  private static volatile boolean running;
  private static boolean watchingReconfigure;

  private DiagnosticsManager() { }

  /** Call once from MainActivity after {@link GameLog#init}. */
  public static void init(final Context context) {
    if(session != null) {
      return;
    }
    session = new DiagnosticsSession();

    if(DiagnosticsStorage.ready()) {
      try {
        logStream = DiagnosticsStorage.create(session.logName());
        jsonlStream = DiagnosticsStorage.create(session.jsonlName());
      } catch(final IOException e) {
        Log.w(TAG, "Session log unavailable", e);
      }
      emitHeader();
    }

    startDrain();
    attachAppender();

    // Convert a previous run's native crash marker into a proper crash log.
    NativeDiagnostics.consumePending();
    // Best-effort tombstone writer for SIGSEGV/SIGABRT inside native code.
    NativeDiagnostics.install(context);

    AnrWatchdog.start();
    legend.game.android.diagnostics.capture.PerformanceDiagnostics.startSampler();
    legend.game.android.diagnostics.capture.RuntimeDiagnostics.capture();
    LogRotation.prune();
    event(DiagnosticsEvent.Severity.INFO, DiagnosticsCategory.LIFECYCLE, TAG,
      "Diagnostics session " + session.id + " -> " + DiagnosticsStorage.describeRoot());
  }

  private static void emitHeader() {
    final String header = "=== Severed Chains " + GameLog.appVersion() + " — session " + session.id + " ===\n"
      + "=== Device ===\n" + GameLog.deviceBlock();
    try {
      if(logStream != null) {
        logStream.write(header.getBytes(StandardCharsets.UTF_8));
        logStream.flush();
      }
    } catch(final IOException e) {
      Log.w(TAG, "Session header write failed", e);
    }
  }

  // -------------------------------------------------------------------
  // Public event API for platform glue
  // -------------------------------------------------------------------

  public static void event(final DiagnosticsEvent.Severity severity, final DiagnosticsCategory category,
                           final String source, final String message) {
    enqueue(DiagnosticsEvent.of(severity, category, source, message));
  }

  public static void event(final DiagnosticsEvent.Severity severity, final DiagnosticsCategory category,
                           final String source, final String message, final Throwable t) {
    enqueue(DiagnosticsEvent.of(severity, category, source, message, t));
  }

  private static void enqueue(final DiagnosticsEvent ev) {
    if(ev.severity.atLeast(DiagnosticsEvent.Severity.ERROR)) {
      sessionErrors.incrementAndGet();
    } else if(ev.severity == DiagnosticsEvent.Severity.WARN) {
      sessionWarnings.incrementAndGet();
    }

    if(queue.offer(ev)) {
      return;
    }
    // Full: sub-WARN newcomers are dropped outright; for WARN+ evict the
    // oldest pending event (chronologically likeliest to be low-priority).
    if(!ev.severity.atLeast(DiagnosticsEvent.Severity.WARN)) {
      dropped.incrementAndGet();
      return;
    }
    queue.poll();
    dropped.incrementAndGet();
    queue.offer(ev);
  }

  // -------------------------------------------------------------------
  // Drain thread — the only place session files are written
  // -------------------------------------------------------------------

  private static void startDrain() {
    if(drainThread != null) {
      return;
    }
    running = true;
    drainThread = new Thread(DiagnosticsManager::drain, "sc-diag-drain");
    drainThread.setDaemon(true);
    drainThread.start();
  }

  private static void drain() {
    int sinceFlush = 0;
    while(running) {
      final DiagnosticsEvent ev;
      try {
        ev = queue.take();
      } catch(final InterruptedException e) {
        return;
      }
      write(ev);
      // Bounded flush cadence keeps crash-adjacent lines durable without
      // fsync-per-line costs.
      if(++sinceFlush >= 25) {
        sinceFlush = 0;
        flush();
      }
    }
  }

  private static synchronized void write(final DiagnosticsEvent ev) {
    try {
      if(logStream != null) {
        logStream.write(ev.toTextLine().getBytes(StandardCharsets.UTF_8));
      }
      if(jsonlStream != null) {
        jsonlStream.write(ev.toJson().toString().getBytes(StandardCharsets.UTF_8));
        jsonlStream.write('\n');
      }
    } catch(final IOException e) {
      // Logging must never take the game down
      Log.w(TAG, "Session write failed", e);
    }
  }

  /** Forces buffered session output to storage. Call on pause/crash paths. */
  public static synchronized void flush() {
    try {
      if(logStream != null) {
        logStream.flush();
      }
      if(jsonlStream != null) {
        jsonlStream.flush();
      }
    } catch(final IOException e) {
      Log.w(TAG, "Session flush failed", e);
    }
  }

  public static void shutdown() {
    running = false;
    if(drainThread != null) {
      drainThread.interrupt();
    }
    flush();
  }

  // -------------------------------------------------------------------
  // Log4j integration — re-attaches across engine reconfiguration
  // -------------------------------------------------------------------

  /**
   * Attaches the diagnostics appender to the root logger. Accepts every
   * level: the root logger's own level is the gate (INFO in release, DEBUG
   * once the verbose appender bumps it), which matches the player/dev
   * severity split for free.
   */
  public static synchronized void attachAppender() {
    final LoggerContext ctx = (LoggerContext)LogManager.getContext(false);
    if(!watchingReconfigure) {
      watchingReconfigure = true;
      ctx.addPropertyChangeListener(evt -> {
        if(LoggerContext.PROPERTY_CONFIG.equals(evt.getPropertyName())) {
          attachTo(ctx);
        }
      });
    }
    attachTo(ctx);
  }

  private static synchronized void attachTo(final LoggerContext ctx) {
    final Configuration config = ctx.getConfiguration();
    if(config instanceof NullConfiguration || config.getAppender("scDiagnostics") != null) {
      return;
    }
    final Appender appender = new SessionAppender();
    appender.start();
    config.addAppender(appender);
    config.getRootLogger().addAppender(appender, Level.ALL, null);
    ctx.updateLoggers();
  }

  private static final class SessionAppender extends AbstractAppender {
    SessionAppender() {
      super("scDiagnostics", (Filter)null, null, true, Property.EMPTY_ARRAY);
    }

    @Override
    public void append(final LogEvent event) {
      final String logger = event.getLoggerName() != null ? event.getLoggerName() : "?";
      String message = event.getMessage() != null ? event.getMessage().getFormattedMessage() : "";
      // Keep location info (Class:line) in the source field when present
      String source = logger;
      final StackTraceElement loc = event.getSource();
      if(loc != null) {
        source = logger + ":" + loc.getLineNumber();
      }
      final DiagnosticsEvent ev = new DiagnosticsEvent(
        event.getTimeMillis(),
        DiagnosticsEvent.Severity.fromLog4j(event.getLevel()),
        DiagnosticsCategory.forLogger(logger),
        source,
        event.getThreadName(),
        message,
        event.getThrown() != null ? DiagnosticsEvent.stackTrace(event.getThrown()) : null);
      enqueue(ev);
    }
  }

  // -------------------------------------------------------------------
  // State for the UI
  // -------------------------------------------------------------------

  public static DiagnosticsSession session() {
    return session;
  }

  public static int sessionErrorCount() {
    return sessionErrors.get();
  }

  public static int sessionWarningCount() {
    return sessionWarnings.get();
  }

  public static int droppedCount() {
    return dropped.get();
  }

  /** Player vs developer feature gating (not a security boundary). */
  public static DiagnosticsAccess access() {
    return GameLog.isDebuggable() || AndroidEnv.devDiagnostics()
      ? DiagnosticsAccess.DEVELOPER : DiagnosticsAccess.PLAYER;
  }
}
