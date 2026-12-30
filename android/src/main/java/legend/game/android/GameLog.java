package legend.game.android;

import android.Manifest;
import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.Log;

import legend.game.android.diagnostics.storage.DiagnosticsStorage;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.OutputStreamAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.NullConfiguration;
import org.apache.logging.log4j.core.layout.PatternLayout;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Shared logs in Documents/Severed Chains/logs/.
 *
 * API 29+ writes via MediaStore (no permission). API 26-28 falls back to direct
 * file IO under WRITE_EXTERNAL_STORAGE (declared in the manifest with
 * maxSdkVersion=28 and requested at startup). Both backends live in
 * {@link DiagnosticsStorage} — this class keeps the log-writing policy.
 *
 * Both builds write crash-<ts>.log on engine crashes and uncaught exceptions
 * (with the tail of the engine's private debug.log appended) and prune files
 * older than 14 days at startup. Debug builds additionally attach a verbose
 * log4j appender writing debug-<date>.log.
 */
public final class GameLog {
  private static final String TAG = "SC-GameLog";
  private static final int MAX_LOGS = 10;
  /** Lines of the engine's debug.log appended to each crash log. */
  private static final int LOG_TAIL_LINES = 300;
  /** How far back from the end of debug.log to read when looking for them. */
  private static final int LOG_TAIL_BYTES = 256 * 1024;

  private static Context appContext;
  private static boolean debuggable;

  private GameLog() { }

  /** Call once from MainActivity.onCreate. Returns false if shared storage isn't writable. */
  public static boolean init(final Context context) {
    appContext = context.getApplicationContext();
    debuggable = (context.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
    if(!DiagnosticsStorage.init(context)) {
      Log.w(TAG, "Log storage unavailable (permission not granted)");
      return false;
    }
    prune();
    pruneCrashes();
    Log.i(TAG, "Logs ready -> " + DiagnosticsStorage.describeRoot() + (debuggable ? " (verbose)" : ""));
    return true;
  }

  public static boolean isDebuggable() {
    return debuggable;
  }

  public static boolean needsPermission(final Context context) {
    return Build.VERSION.SDK_INT < 29
      && context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED;
  }

  private static boolean writable() {
    return DiagnosticsStorage.writable();
  }

  /** Keeps only the newest {@link #MAX_LOGS} non-crash files in the shared
   *  logs dir. crash-* logs are exempt — they're capped separately by {@link
   *  #pruneCrashes} so pending uploads aren't lost to routine pruning. */
  private static void prune() {
    pruneMatching(name -> !name.startsWith("crash-"));
  }

  /** Keeps only the newest {@link #MAX_LOGS} crash logs (pending + .sent).
   *  Runs at init and after each successful upload via {@link #markSent}. */
  private static void pruneCrashes() {
    pruneMatching(name -> name.startsWith("crash-"));
  }

  private static void pruneMatching(final java.util.function.Predicate<String> nameFilter) {
    final List<DiagnosticsStorage.Entry> files = new ArrayList<>();
    for(final DiagnosticsStorage.Entry e : DiagnosticsStorage.list("")) {
      if(nameFilter.test(e.name)) {
        files.add(e);
      }
    }
    // list() is oldest-first; drop everything past the newest MAX_LOGS
    for(int i = 0; i < files.size() - MAX_LOGS; i++) {
      DiagnosticsStorage.delete(files.get(i));
    }
  }

  /** Opens an OutputStream for a new file in the shared logs dir. Caller closes it. */
  public static OutputStream newLog(final String name) throws IOException {
    return DiagnosticsStorage.create(name);
  }

  /** A crash-<ts>.log that hasn't been uploaded; sent ones carry a .sent suffix. */
  public static final class PendingCrash {
    public final String name;
    final DiagnosticsStorage.Entry entry;

    private PendingCrash(final DiagnosticsStorage.Entry entry) {
      this.name = entry.name;
      this.entry = entry;
    }
  }

  /** Unsent crash-<ts>.log files in the shared logs dir, oldest first. */
  public static List<PendingCrash> pendingCrashes() {
    final List<PendingCrash> out = new ArrayList<>();
    for(final DiagnosticsStorage.Entry e : DiagnosticsStorage.list("")) {
      if(e.name.startsWith("crash-") && e.name.endsWith(".log")) {
        out.add(new PendingCrash(e));
      }
    }
    return out;
  }

  /** Reads a pending crash log's text (bounded by the log size cap). */
  public static String readPending(final PendingCrash crash) throws IOException {
    return DiagnosticsStorage.readText(crash.entry);
  }

  /** Renames a crash log to <name>.sent so it isn't re-uploaded. */
  public static void markSent(final PendingCrash crash) {
    DiagnosticsStorage.rename(crash.entry, crash.name + ".sent");
    pruneCrashes();
  }

  private static String timestamp() {
    return new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
  }

  /** Timestamped filename helper shared with the diagnostics session logs. */
  public static String timestampedName(final String prefix, final String ext) {
    return prefix + "-" + timestamp() + ext;
  }

  /** versionName (versionCode), e.g. "0.1.34 (134)" - used in log headers and crash reports. */
  public static String appVersion() {
    return versionName();
  }

  private static String versionName() {
    if(appContext == null) {
      return "?";
    }
    try {
      final PackageInfo pi = appContext.getPackageManager().getPackageInfo(appContext.getPackageName(), 0);
      final long code = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
      return pi.versionName + " (" + code + ")";
    } catch(final PackageManager.NameNotFoundException e) {
      return "?";
    }
  }

  /** Device/SoC/OS snapshot for bug reports; also dumped into the verbose log header. */
  public static String deviceBlock() {
    if(appContext == null) {
      return "";
    }

    long ramMb = -1;
    try {
      final ActivityManager am = (ActivityManager)appContext.getSystemService(Context.ACTIVITY_SERVICE);
      final ActivityManager.MemoryInfo mem = new ActivityManager.MemoryInfo();
      am.getMemoryInfo(mem);
      ramMb = mem.totalMem / (1024 * 1024);
    } catch(final RuntimeException e) {
      Log.w(TAG, "Failed to read memory info", e);
    }

    final DisplayMetrics dm = appContext.getResources().getDisplayMetrics();

    return "App: " + versionName() + (debuggable ? " debug" : " release") + "\n"
      + "Device: " + Build.MANUFACTURER + " " + Build.MODEL + " (" + Build.DEVICE + ")\n"
      + "Product/board/hardware: " + Build.PRODUCT + " / " + Build.BOARD + " / " + Build.HARDWARE + "\n"
      + "Fingerprint: " + Build.FINGERPRINT + "\n"
      + "Android: " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ", patch " + Build.VERSION.SECURITY_PATCH + ")\n"
      + "ABIs: " + String.join(", ", Build.SUPPORTED_ABIS) + "\n"
      + "RAM: " + ramMb + " MB\n"
      + "Display: " + dm.widthPixels + "x" + dm.heightPixels + " @" + dm.densityDpi + "dpi\n"
      + "Runtime: " + System.getProperty("java.vm.name") + " " + System.getProperty("java.vm.version") + "\n"
      + "GL fallback level: " + GlesCompat.fallbackLevel + "\n";
  }

  /** GL/EGL caps recorded once the context exists; goes into crash reports. */
  private static String glBlock = "";

  /** The last GL/EGL caps block passed to {@link #logGlInfo}, or "" before init. */
  public static String glInfo() {
    return glBlock;
  }

  /**
   * Records GL/EGL capabilities for support triage of unsupported GPUs.
   * Called from AndroidWindow after the EGL context is current so all
   * queries are valid; also mirrored to logcat and the verbose log.
   */
  public static void logGlInfo(final String glVendor, final String glRenderer, final String glVersion,
                               final String glsl, final String glExtensions,
                               final String eglVendor, final String eglVersion,
                               final String eglClientApis, final String eglExtensions) {
    glBlock = "GL_VENDOR: " + glVendor + "\n"
      + "GL_RENDERER: " + glRenderer + "\n"
      + "GL_VERSION: " + glVersion + "\n"
      + "GLSL version: " + glsl + "\n"
      + "Geometry shaders (ES 3.2 path): " + GlesCompat.geometryShaders + "\n"
      + "EGL_VENDOR: " + eglVendor + "\n"
      + "EGL_VERSION: " + eglVersion + "\n"
      + "EGL_CLIENT_APIS: " + eglClientApis + "\n"
      + "GL_EXTENSIONS: " + glExtensions + "\n"
      + "EGL_EXTENSIONS: " + eglExtensions + "\n";
    Log.i(TAG, "Graphics caps:\n" + glBlock);
    writeVerbose("=== Graphics ===\n" + glBlock);
  }

  /** Writes a crash-<ts>.log with the given throwable + device/GL info. Safe to call during a crash. */
  public static void writeCrashLog(final Throwable throwable) {
    writeCrashLog(throwable, "");
  }

  /** As {@link #writeCrashLog(Throwable)} with an extra info section (e.g. native crash details). */
  public static void writeCrashLog(final Throwable throwable, final String extraInfo) {
    if(!writable()) {
      return;
    }
    try(final OutputStream out = newLog(timestampedName("crash", ".log"))) {
      final PrintWriter w = new PrintWriter(out);
      w.println("Severed Chains crash log");
      w.print(deviceBlock());
      if(!glBlock.isEmpty()) {
        w.println("=== Graphics ===");
        w.print(glBlock);
      }
      w.println("Time: " + new Date());
      if(!extraInfo.isEmpty()) {
        w.println();
        w.println("=== Native crash ===");
        w.println(extraInfo);
      }
      w.println();
      if(throwable != null) {
        throwable.printStackTrace(w);
      }
      final String tail = debugLogTail();
      if(!tail.isEmpty()) {
        w.println();
        w.println("=== End of debug.log ===");
        w.print(tail);
      }
      w.flush();
    } catch(final Throwable e) {
      Log.e(TAG, "Failed to write crash log", e);
    }
  }

  /**
   * The last {@link #LOG_TAIL_LINES} lines of the engine's debug.log, or "" if
   * it can't be read. debug.log lives in private app storage and is
   * overwritten on every launch, so the crash log is the only place players
   * can get at it.
   */
  public static String debugLogTail() {
    final String baseDir = System.getProperty("legend.baseDir");
    if(baseDir == null) {
      return "";
    }
    try(final RandomAccessFile file = new RandomAccessFile(new File(baseDir, "debug.log"), "r")) {
      final long start = Math.max(0, file.length() - LOG_TAIL_BYTES);
      final byte[] bytes = new byte[(int)(file.length() - start)];
      file.seek(start);
      file.readFully(bytes);
      final String[] lines = new String(bytes, StandardCharsets.UTF_8).split("\n", -1);
      // Reading from mid-file, the first line is probably partial
      final int first = Math.max(start > 0 ? 1 : 0, lines.length - LOG_TAIL_LINES);
      return String.join("\n", Arrays.asList(lines).subList(first, lines.length));
    } catch(final IOException | RuntimeException e) {
      Log.w(TAG, "Failed to read debug.log", e);
      return "";
    }
  }

  /** Installs the uncaught-exception crash writer. Call once at startup; chains to the previous handler. */
  public static void installCrashHandler() {
    final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
    Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
      writeCrashLog(throwable);
      if(previous != null) {
        previous.uncaughtException(thread, throwable);
      }
    });
  }

  private static OutputStream verboseStream;
  /** Filename of the open verbose log — clear operations must not delete it. */
  private static String verboseLogName;

  /** Name of the currently-open debug-*.log, or null when verbose logging is off. */
  public static synchronized String currentVerboseLog() {
    return verboseLogName;
  }

  /** Writes directly into the verbose debug log if it's open (no-op on release). */
  private static synchronized void writeVerbose(final String text) {
    if(verboseStream == null) {
      return;
    }
    try {
      verboseStream.write(text.getBytes(StandardCharsets.UTF_8));
      verboseStream.flush();
    } catch(final IOException e) {
      Log.w(TAG, "Verbose log write failed", e);
    }
  }

  private static boolean watchingReconfigure;

  /** Debug builds, or release builds with the debug_logging option enabled. */
  private static boolean verboseEnabled() {
    return debuggable || AndroidEnv.debugLogging();
  }

  /**
   * Debug builds only: attaches a log4j appender mirroring all log output at
   * DEBUG level to the shared logs dir, and bumps the root logger to DEBUG.
   * Called from SdlPlatformManager's constructor. On device that runs before
   * the engine's log4j2.xml is loaded (log4j is still on its
   * DefaultConfiguration), and loading the XML swaps in a new Configuration
   * without our appender, so re-attach whenever the configuration changes.
   */
  public static synchronized void attachVerboseAppender() {
    if(!verboseEnabled() || appContext == null || !writable()) {
      return;
    }

    final LoggerContext ctx = (LoggerContext)LogManager.getContext(false);
    if(verboseStream == null) {
      try {
        verboseLogName = timestampedName("debug", ".log");
        verboseStream = newLog(verboseLogName);
        writeVerbose("=== Severed Chains Android " + timestamp() + " ===\n=== Device ===\n" + deviceBlock());
      } catch(final IOException e) {
        Log.e(TAG, "Failed to open verbose log", e);
        return;
      }
    }

    if(!watchingReconfigure) {
      watchingReconfigure = true;
      ctx.addPropertyChangeListener(event -> {
        if(LoggerContext.PROPERTY_CONFIG.equals(event.getPropertyName())) {
          attachTo(ctx);
        }
      });
    }

    attachTo(ctx);
    Log.i(TAG, "Verbose engine logging enabled -> " + DiagnosticsStorage.describeRoot());
  }

  private static synchronized void attachTo(final LoggerContext ctx) {
    final Configuration config = ctx.getConfiguration();
    // NullConfiguration is what LogManager.shutdown() leaves behind
    if(config instanceof NullConfiguration || config.getAppender("gameLog") != null) {
      return;
    }

    final PatternLayout layout = PatternLayout.newBuilder()
      .withConfiguration(config)
      .withPattern("%d{yyy-MM-dd HH:mm:ss.SSS} [%t %c:%L] %-5level: %msg%n%throwable")
      .build();
    final OutputStreamAppender appender = OutputStreamAppender.newBuilder()
      .setName("gameLog")
      .setConfiguration(config)
      .setLayout(layout)
      .setTarget(verboseStream)
      .setImmediateFlush(true)
      .build();
    appender.start();
    config.addAppender(appender);
    config.getRootLogger().addAppender(appender, Level.DEBUG, null);
    // Set the level on this config directly; Configurator.setRootLevel would
    // look the context up again from inside the reconfigure callback
    config.getRootLogger().setLevel(Level.DEBUG);
    ctx.updateLoggers();
  }
}
