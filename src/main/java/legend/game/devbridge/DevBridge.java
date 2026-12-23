package legend.game.devbridge;

import com.google.gson.JsonObject;
import legend.game.release.ReleaseRuntime;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Opt-in launcher of the development bridge (Phase 11A). <b>Off unless {@code -Ddevbridge.enable=true}</b>; {@link #ON} is a {@code static final} so every call site in the game compiles away when it is off.
 *
 * <p>Properties: {@code devbridge.port} (default 0 = any free loopback port), {@code devbridge.sessionFile} (where the port and the random per-session token are written for the Studio; default
 * {@code ~/.hd-pose-studio/live-session.json}; refused inside the protected installation or a saves folder), {@code devbridge.engineId} (the engine build identifier the launcher passes, e.g. a git hash).
 * Live control and correction previews are temporary. The bridge never writes game assets or saves.
 */
public final class DevBridge {
  private static final Logger LOGGER = LogManager.getLogger(DevBridge.class);
  public static final boolean ON = Boolean.getBoolean("devbridge.enable");
  private static DevBridgeServer server;
  private static Path sessionFile;
  private static Path registryFile;

  private DevBridge() { }

  /** Default session file shared by the game and the Studio. */
  public static Path defaultSessionFile() {
    return Path.of(System.getProperty("user.home"), ".hd-pose-studio", "live-session.json");
  }

  /** Why a session file path is not acceptable, or null. */
  public static String sessionFileProblem(final Path p) {
    final String s = p.toAbsolutePath().normalize().toString().replace('\\', '/').toLowerCase();
    if(s.contains("/severed_chains_windows/")) {
      return "the session file must not be inside the protected installation";
    }
    if(s.contains("/saves/") || s.endsWith(".sav") || s.endsWith(".iso")) {
      return "the session file must not be a save file or a disc image";
    }
    return null;
  }

  /** Starts the bridge when enabled; idempotent; never throws (a failure is logged and the game runs normally). */
  public static synchronized void startIfEnabled() {
    if(!ON || server != null) {
      return;
    }
    DevBridgeServer starting = null;
    try {
      final byte[] tok = new byte[16];
      new SecureRandom().nextBytes(tok);
      final String token = HexFormat.of().formatHex(tok);
      final String sessionId = UUID.randomUUID().toString();
      final String engineId = System.getProperty("devbridge.engineId", "");
      final Path file = System.getProperty("devbridge.sessionFile") != null ? Path.of(System.getProperty("devbridge.sessionFile")) : defaultSessionFile();
      final String problem = sessionFileProblem(file);
      if(problem != null) {
        LOGGER.error("Development bridge not started: {}", problem);
        return;
      }
      starting = new DevBridgeServer(
        new DevBridgeServer.Config(Integer.getInteger("devbridge.port", 0), token, sessionId, engineId, 3, 20.0, 5000, 30000, Integer.getInteger("devbridge.leaseMs", 5000), BridgeProtocol.MAX_PREVIEW_BYTES, 4.0),
        BridgeState::snapshotJson,
        LivePreview.HANDLER
      );
      starting.start();
      final JsonObject j = new JsonObject();
      j.addProperty("format", "hd-pose-studio-live-session");
      j.addProperty("protocol", BridgeProtocol.VERSION);
      j.addProperty("host", "127.0.0.1");
      j.addProperty("port", starting.port());
      j.addProperty("token", token);
      j.addProperty("session_id", sessionId);
      j.addProperty("engine_id", engineId);
      j.addProperty("pid", ProcessHandle.current().pid());
      j.addProperty("started_ms", System.currentTimeMillis());
      // Lets Studio find a companion installed somewhere other than its default folder.
      final Path state = ReleaseRuntime.stateFolder();
      if(state != null) {
        j.addProperty("state_dir", state.toAbsolutePath().toString());
      }
      writeSession(file, j);
      server = starting;
      sessionFile = file;
      registerSession(j, sessionId);
      Runtime.getRuntime().addShutdownHook(new Thread(DevBridge::stop, "devbridge-shutdown"));
      LOGGER.info("Development bridge (protocol {}) listening on 127.0.0.1:{}; session file {}", BridgeProtocol.VERSION, starting.port(), file);
    } catch(final Exception e) {
      if(server == null && starting != null) {
        starting.close();
      }
      LOGGER.error("Development bridge could not start; the game continues without it", e);
    }
  }

  /**
   * Folder where every running development game registers itself (Phase 11B automatic discovery): one {@code session-<pid>-<id>.json} per game, same content and same protection as the session file (it holds the
   * per-session token, so it lives in the user's own profile and is removed on shutdown). {@code -Ddevbridge.registryDir} overrides it (tests, isolated runs); {@code -Ddevbridge.registryDir=off} disables it.
   */
  public static Path registryDir() {
    final String p = System.getProperty("devbridge.registryDir");
    if(p != null && p.equalsIgnoreCase("off")) {
      return null;
    }
    return p != null && !p.isBlank() ? Path.of(p) : Path.of(System.getProperty("user.home"), ".hd-pose-studio", "sessions");
  }

  /** Writes this game's registry entry and removes entries whose process no longer exists (housekeeping of this folder only, and only {@code session-*.json} files). Never throws. */
  private static void registerSession(final JsonObject j, final String sessionId) {
    try {
      final Path dir = registryDir();
      if(dir == null) {
        return;
      }
      final String problem = sessionFileProblem(dir.resolve("x.json"));
      if(problem != null) {
        LOGGER.warn("Development bridge registry not used: {}", problem);
        return;
      }
      Files.createDirectories(dir);
      try(var list = Files.newDirectoryStream(dir, "session-*.json")) {
        for(final Path p : list) {
          try {
            final long pid = com.google.gson.JsonParser.parseString(Files.readString(p)).getAsJsonObject().get("pid").getAsLong();
            if(ProcessHandle.of(pid).isEmpty()) {
              Files.deleteIfExists(p);
            }
          } catch(final Exception ignored) {
            // an unreadable entry is left alone: it is not ours to judge
          }
        }
      }
      final Path file = dir.resolve("session-" + ProcessHandle.current().pid() + "-" + sessionId.substring(0, 8) + ".json");
      writeSession(file, j);
      registryFile = file;
    } catch(final Exception e) {
      LOGGER.warn("Development bridge registry entry could not be written; the session file still works", e);
    }
  }

  private static void writeSession(final Path file, final JsonObject j) throws IOException {
    final Path abs = file.toAbsolutePath();
    if(abs.getParent() != null) {
      Files.createDirectories(abs.getParent());
    }
    final Path tmp = abs.resolveSibling(abs.getFileName() + ".tmp");
    Files.writeString(tmp, j.toString());
    Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING);
  }

  /** The running server (tests), or null. */
  public static synchronized DevBridgeServer server() {
    return server;
  }

  /** Closes the server and removes the session file. Idempotent. */
  public static synchronized void stop() {
    if(server != null) {
      server.close();
      server = null;
    }
    if(sessionFile != null) {
      try {
        Files.deleteIfExists(sessionFile);
      } catch(final IOException ignored) { }
      sessionFile = null;
    }
    if(registryFile != null) {
      try {
        Files.deleteIfExists(registryFile);
      } catch(final IOException ignored) { }
      registryFile = null;
    }
  }
}
