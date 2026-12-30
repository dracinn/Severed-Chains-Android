package legend.game.android.diagnostics.storage;

import legend.game.android.diagnostics.DiagnosticsEvent;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Read/search/paginate over stored diagnostics: session logs, crash logs
 * and exported reports. Text .log files are the human view; .jsonl
 * sidecars are the structured view.
 */
public final class LogRepository {
  private LogRepository() { }

  /** session-*.jsonl entries in sessions/, oldest first. */
  public static List<DiagnosticsStorage.Entry> sessions() {
    final List<DiagnosticsStorage.Entry> out = new ArrayList<>();
    for(final DiagnosticsStorage.Entry e : DiagnosticsStorage.list("sessions")) {
      if(e.name.endsWith(".jsonl")) {
        out.add(e);
      }
    }
    return out;
  }

  /** session-*.log text files, oldest first. */
  public static List<DiagnosticsStorage.Entry> sessionLogs() {
    final List<DiagnosticsStorage.Entry> out = new ArrayList<>();
    for(final DiagnosticsStorage.Entry e : DiagnosticsStorage.list("sessions")) {
      if(e.name.endsWith(".log")) {
        out.add(e);
      }
    }
    return out;
  }

  /** crash-*.log + crash-*.log.sent at the logs root, oldest first. */
  public static List<DiagnosticsStorage.Entry> crashes() {
    final List<DiagnosticsStorage.Entry> out = new ArrayList<>();
    for(final DiagnosticsStorage.Entry e : DiagnosticsStorage.list("")) {
      if(e.name.startsWith("crash-")) {
        out.add(e);
      }
    }
    return out;
  }

  public static List<DiagnosticsStorage.Entry> reports() {
    return DiagnosticsStorage.list("reports");
  }

  /**
   * Parses a session .jsonl into events. {@code offsetLine} skips that many
   * leading events (pagination); returns at most {@code max} events.
   */
  public static List<DiagnosticsEvent> readEvents(final DiagnosticsStorage.Entry jsonl,
                                                  final int offsetLine, final int max) {
    final List<DiagnosticsEvent> out = new ArrayList<>();
    int line = 0;
    try(final BufferedReader r = new BufferedReader(
        new InputStreamReader(DiagnosticsStorage.open(jsonl), StandardCharsets.UTF_8))) {
      String s;
      while((s = r.readLine()) != null && out.size() < max) {
        if(line++ < offsetLine) {
          continue;
        }
        final DiagnosticsEvent ev = DiagnosticsEvent.fromJson(s);
        if(ev != null) {
          out.add(ev);
        }
      }
    } catch(final IOException ignored) { }
    return out;
  }

  /**
   * The last {@code max} events of a session .jsonl — reads the tail of the
   * file only, so a huge log doesn't have to be parsed for the latest screen.
   */
  public static List<DiagnosticsEvent> tailEvents(final DiagnosticsStorage.Entry jsonl, final int max) {
    final List<DiagnosticsEvent> out = new ArrayList<>();
    final String tail = tailText(jsonl, 512 * 1024);
    if(tail.isEmpty()) {
      return out;
    }
    final String[] lines = tail.split("\n", -1);
    final int first = Math.max(0, lines.length - max);
    for(int i = first; i < lines.length; i++) {
      final DiagnosticsEvent ev = DiagnosticsEvent.fromJson(lines[i]);
      if(ev != null) {
        out.add(ev);
      }
    }
    return out;
  }

  /** Last {@code bytes} of an entry's text (may start mid-line). */
  public static String tailText(final DiagnosticsStorage.Entry entry, final int bytes) {
    try(final InputStream in = DiagnosticsStorage.open(entry)) {
      if(entry.size <= bytes) {
        final java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        in.transferTo(buf);
        return buf.toString(StandardCharsets.UTF_8.name());
      }
      if(entry.uri != null) {
        // MediaStore entries are small; a full read is still cheap enough.
        final java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        in.transferTo(buf);
        final byte[] all = buf.toByteArray();
        return new String(all, all.length - bytes, bytes, StandardCharsets.UTF_8);
      }
      try(final java.io.RandomAccessFile raf = new java.io.RandomAccessFile(entry.file, "r")) {
        raf.seek(entry.size - bytes);
        final byte[] tail = new byte[bytes];
        raf.readFully(tail);
        return new String(tail, StandardCharsets.UTF_8);
      }
    } catch(final IOException | RuntimeException e) {
      return "";
    }
  }

  /** Counts lines in an entry without materializing the whole file. */
  public static long lineCount(final DiagnosticsStorage.Entry entry) {
    long n = 0;
    try(final BufferedReader r = new BufferedReader(
        new InputStreamReader(DiagnosticsStorage.open(entry), StandardCharsets.UTF_8))) {
      while(r.readLine() != null) {
        n++;
      }
    } catch(final IOException ignored) { }
    return n;
  }

  /** Newest session .jsonl entry matching this boot, else null. */
  public static DiagnosticsStorage.Entry currentSessionJsonl() {
    final legend.game.android.diagnostics.DiagnosticsSession s =
      legend.game.android.diagnostics.DiagnosticsManager.session();
    if(s == null) {
      return null;
    }
    final String want = s.jsonlName().substring("sessions/".length());
    for(final DiagnosticsStorage.Entry e : DiagnosticsStorage.list("sessions")) {
      if(e.name.equals(want)) {
        return e;
      }
    }
    return null;
  }
}
