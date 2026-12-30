package legend.game.android.diagnostics.capture;

import android.os.Handler;
import android.os.Looper;

import legend.game.android.diagnostics.DiagnosticsCategory;
import legend.game.android.diagnostics.DiagnosticsEvent;
import legend.game.android.diagnostics.DiagnosticsManager;

/**
 * Main-thread responsiveness probe: posts a heartbeat to the UI looper
 * every TICK_MS; if it goes unprocessed for TIMEOUT_MS the main thread is
 * (at least) very busy, and an event with its stack trace is recorded.
 * Re-arms each round — a permanently wedged UI thread reports once per
 * timeout window, never crashes the game.
 */
public final class AnrWatchdog {
  private static final long TICK_MS = 5_000;
  private static final long TIMEOUT_MS = 10_000;

  private static final Object lock = new Object();
  private static int beat;
  private static int processed;
  private static Thread thread;
  private static Handler mainHandler;

  private AnrWatchdog() { }

  public static void start() {
    if(thread != null) {
      return;
    }
    mainHandler = new Handler(Looper.getMainLooper());
    thread = new Thread(AnrWatchdog::loop, "sc-anr-watchdog");
    thread.setDaemon(true);
    thread.start();
  }

  private static void loop() {
    while(true) {
      synchronized(lock) {
        beat++;
        final int mine = beat;
        mainHandler.post(() -> {
          synchronized(lock) {
            processed = Math.max(processed, mine);
          }
        });
      }

      try {
        Thread.sleep(TIMEOUT_MS);
      } catch(final InterruptedException e) {
        return;
      }

      synchronized(lock) {
        if(processed < beat) {
          DiagnosticsManager.event(DiagnosticsEvent.Severity.ERROR,
            DiagnosticsCategory.LIFECYCLE, "AnrWatchdog",
            "UI thread unresponsive for at least " + TIMEOUT_MS + " ms",
            new AnrTimeout());
        }
      }
    }
  }

  /** Carrier whose stack trace is the *main* thread's, captured at report time. */
  private static final class AnrTimeout extends Throwable {
    AnrTimeout() {
      super("main thread stack at detection time");
    }
    @Override
    public StackTraceElement[] getStackTrace() {
      final Thread main = Looper.getMainLooper().getThread();
      return main != null ? main.getStackTrace() : new StackTraceElement[0];
    }
    @Override
    public synchronized Throwable fillInStackTrace() {
      return this;
    }
  }
}
