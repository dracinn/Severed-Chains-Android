package legend.game.posestudio;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Phase 11B: finds the development games that are running with the live bridge, without the user typing a path. Every such game registers one {@code session-<pid>-<id>.json} (same content and protection
 * as its session file: port, per-session token, session id, process id) in {@code ~/.hd-pose-studio/sessions} and removes it on exit. This class only reads that folder (plus the older single default
 * session file); it connects to nothing and deletes nothing.
 *
 * <p>An entry whose process no longer exists is <b>stale</b> (a game that was killed): it is ignored and reported, never used. When more than one live game is found the caller must ask the user: this class
 * never picks one for them ({@link Result#single()} is empty then).
 */
final class SessionDiscovery {
  private SessionDiscovery() { }

  /** One registered game. {@code legacy} marks the single default session file of Phase 11A. */
  record Candidate(Path file, long pid, String sessionId, String engineId, long startedMs, boolean legacy) {
    /** Plain description for a list: what the user can tell games apart by. */
    String label() {
      final String when = this.startedMs > 0 ? java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss").format(java.time.LocalTime.ofInstant(java.time.Instant.ofEpochMilli(this.startedMs), java.time.ZoneId.systemDefault())) : "unknown time";
      return "Game started " + when + " (process " + (this.pid > 0 ? this.pid : "unknown") + (this.engineId.isEmpty() ? "" : ", build " + (this.engineId.length() > 12 ? this.engineId.substring(0, 12) : this.engineId)) + ")";
    }
  }

  record Result(List<Candidate> live, List<Path> stale) {
    /** The one running game, or empty when there are none or several (never a guess). */
    java.util.Optional<Candidate> single() {
      return this.live.size() == 1 ? java.util.Optional.of(this.live.get(0)) : java.util.Optional.empty();
    }
  }

  /**
   * The home folder the game registers itself under. The packaged Studio moves its own {@code user.home} inside its application folder, so there it has to look in the Windows profile instead.
   */
  static Path gameHome() {
    final String profile = System.getenv("USERPROFILE");
    return System.getProperty("posestudio.home") != null && profile != null && !profile.isBlank() ? Path.of(profile) : Path.of(System.getProperty("user.home"));
  }

  /** {@code -Dposestudio.liveRegistry}, else {@code ~/.hd-pose-studio/sessions} (the game's default). */
  static Path defaultRegistryDir() {
    final String p = System.getProperty("posestudio.liveRegistry");
    return p != null && !p.isBlank() ? Path.of(p) : gameHome().resolve(".hd-pose-studio").resolve("sessions");
  }

  static Path legacySessionFile() {
    return gameHome().resolve(".hd-pose-studio").resolve("live-session.json");
  }

  /** Scans the registry folder (and {@code legacy}, when not null). A missing folder is an empty result. */
  static Result scan(final Path registryDir, final Path legacy) {
    final List<Candidate> live = new ArrayList<>();
    final List<Path> stale = new ArrayList<>();
    final List<Path> files = new ArrayList<>();
    if(registryDir != null && Files.isDirectory(registryDir)) {
      try(DirectoryStream<Path> ds = Files.newDirectoryStream(registryDir, "session-*.json")) {
        ds.forEach(files::add);
      } catch(final IOException ignored) {
        // an unreadable folder is an empty result: the caller says there is no game
      }
    }
    final int registered = files.size();
    if(legacy != null && Files.isRegularFile(legacy)) {
      files.add(legacy);
    }
    for(int i = 0; i < files.size(); i++) {
      final Path f = files.get(i);
      final Candidate c = read(f, i >= registered);
      if(c == null) {
        stale.add(f);
      } else if(c.legacy() && c.pid() <= 0) {
        stale.add(f);   // the older single session file (no process id): cannot be told from a leftover, so it is never chosen automatically (use the Advanced session file box)
      } else if(c.pid() > 0 && ProcessHandle.of(c.pid()).filter(ProcessHandle::isAlive).isEmpty()) {
        stale.add(f);
      } else if(live.stream().noneMatch(o -> !o.sessionId().isEmpty() && o.sessionId().equals(c.sessionId()))) {
        live.add(c);   // the same game listed in both places counts once
      }
    }
    live.sort(Comparator.comparingLong(Candidate::startedMs).thenComparing(c -> c.file().toString()));
    return new Result(List.copyOf(live), List.copyOf(stale));
  }

  private static Candidate read(final Path f, final boolean legacy) {
    try {
      final JsonObject o = JsonParser.parseString(Files.readString(f)).getAsJsonObject();
      if(!o.has("port") || !o.has("token")) {
        return null;
      }
      return new Candidate(f, o.has("pid") ? o.get("pid").getAsLong() : -1, o.has("session_id") ? o.get("session_id").getAsString() : "", o.has("engine_id") ? o.get("engine_id").getAsString() : "",
        o.has("started_ms") ? o.get("started_ms").getAsLong() : 0, legacy);
    } catch(final IOException | RuntimeException e) {
      return null;
    }
  }
}
