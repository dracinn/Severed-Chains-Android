package legend.game.posestudio;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;

/**
 * M5-F.1: one place that turns a failed Studio operation into (a) a line the user can act on and (b) a diagnostic log entry that names the
 * failing operation, the assets involved and the full stack trace. Linkage errors (a program file missing from this Studio install) are
 * reported too: they are {@link Error}s, so the {@code catch(Exception)} blocks around UI operations used to let them vanish.
 */
final class StudioFailure {
  private StudioFailure() { }

  /** {@code -Dposestudio.logDir=<folder>} overrides the location (tests); default {@code ~/.hd-pose-studio}. */
  static Path logFile() {
    final String o = System.getProperty("posestudio.logDir");
    final Path dir = o != null && !o.isBlank() ? Path.of(o) : Path.of(System.getProperty("user.home"), ".hd-pose-studio");
    return dir.resolve("studio-diagnostics.log");
  }

  /** Whether the failure should be reported rather than allowed to unwind (everything except thread death and out-of-memory conditions the caller cannot recover from). */
  static boolean reportable(final Throwable t) {
    return t instanceof Exception || t instanceof LinkageError || t instanceof AssertionError;
  }

  static Throwable root(final Throwable t) {
    Throwable r = t;
    while(r.getCause() != null && r.getCause() != r) {
      r = r.getCause();
    }
    return r;
  }

  /** Logs the failure and returns the message to show next to the control the person used. {@code assets} are short "name=value" identities. */
  static String report(final String operation, final Throwable t, final String... assets) {
    final Throwable root = root(t);
    final String detail = root.getClass().getSimpleName() + (root.getMessage() == null ? "" : ": " + root.getMessage());
    String hint;
    if(t instanceof LinkageError || root instanceof LinkageError) {
      hint = "This Studio install is missing a program file (" + detail + "). Rebuild or restage Studio and reopen it.";
    } else if(root instanceof IOException) {
      hint = "A file could not be read or written (" + detail + "). Check that the game files and the character folder are available.";
    } else {
      hint = detail + ".";
    }
    String where = "";
    try {
      final Path log = logFile();
      Files.createDirectories(log.getParent());
      final StringWriter trace = new StringWriter();
      t.printStackTrace(new PrintWriter(trace));
      Files.writeString(log, Instant.now() + " FAILED " + operation + " " + String.join(" ", assets) + "\n" + trace + "\n",
        StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
      where = " Details: " + log;
    } catch(final IOException | RuntimeException logFailure) {
      // the message below still reaches the person
    }
    System.err.println("Studio operation failed: " + operation + " " + String.join(" ", assets) + " -> " + t);
    return "Could not " + operation + ". " + hint + where;
  }
}
