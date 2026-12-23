package legend.game.devbridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Loopback-only protocol 2 bridge. Each authenticated client has one reader and one ordered dispatcher.
 * The reader detects disconnects even when the dispatcher waits for the game thread.
 */
public final class DevBridgeServer implements AutoCloseable {
  public interface SnapshotSource {
    JsonObject snapshot(String sessionId, String engineId, long seq);
  }

  /**
   * Phase 11B: the game side of the controller requests. The server only authenticates, bounds, rate limits and routes; every game-specific check happens in the handler on the calling (network) thread, and the
   * handler hands validated values to the render thread through its own safe boundary. Each method returns the complete reply object (a result or an {@code error}); the server adds the request id.
   */
  public interface PreviewHandler {
    JsonObject set(ControllerLease lease, String sessionId, JsonObject request);

    JsonObject restore(ControllerLease lease, String sessionId, JsonObject request);

    /** Read-only pose capture; any authenticated client may ask. */
    JsonObject capture(String sessionId, JsonObject request);

    /** Phase 11C: game_pause, game_resume or game_step of the controller (executed by the engine thread, never here). */
    JsonObject gameControl(ControllerLease lease, String sessionId, JsonObject request);

    /** The controller is gone (explicit release, disconnect, lease expiry, shutdown): everything it owns must be undone. */
    void release(ControllerLease lease, String reason);
  }

  public record Config(int port, String token, String sessionId, String engineId, int maxClients, double requestsPerSecond, int handshakeTimeoutMs, int idleTimeoutMs, int leaseMillis, int maxPreviewBytes, double previewsPerSecond) {
    public Config {
      if(token == null || token.length() < 16) {
        throw new IllegalArgumentException("the session token must be at least 16 characters");
      }
    }

    /** The Phase 11A shape: default lease (5 s), preview size limit and preview rate. */
    public Config(final int port, final String token, final String sessionId, final String engineId, final int maxClients, final double requestsPerSecond, final int handshakeTimeoutMs, final int idleTimeoutMs) {
      this(port, token, sessionId, engineId, maxClients, requestsPerSecond, handshakeTimeoutMs, idleTimeoutMs, 5000, BridgeProtocol.MAX_PREVIEW_BYTES, 4.0);
    }
  }

  private final Config config;
  private final SnapshotSource source;
  private final PreviewHandler preview;
  private final Object controllerLock = new Object();
  private final LongSupplier leaseClock;
  private Client controller;
  private Thread leaseThread;
  private ServerSocket server;
  private Thread acceptThread;
  private volatile boolean closed;
  private final List<Client> clients = new CopyOnWriteArrayList<>();
  private final AtomicInteger clientSerial = new AtomicInteger();
  private final AtomicLong snapshotSeq = new AtomicLong();
  /** Diagnostics (read by tests and by the "diagnostics" part of the hello reply). */
  public final AtomicInteger authFailures = new AtomicInteger(), protocolMismatches = new AtomicInteger(), oversized = new AtomicInteger(), rateLimited = new AtomicInteger(), accepted = new AtomicInteger(), refused = new AtomicInteger();

  public DevBridgeServer(final Config config, final SnapshotSource source) {
    this(config, source, null);
  }

  /** {@code preview} null = a bridge that accepts no controller (the Phase 11A read-only behaviour). */
  public DevBridgeServer(final Config config, final SnapshotSource source, final PreviewHandler preview) {
    this(config, source, preview, System::nanoTime);
  }

  DevBridgeServer(final Config config, final SnapshotSource source, final PreviewHandler preview, final LongSupplier leaseClock) {
    this.config = config;
    this.source = source;
    this.preview = preview;
    this.leaseClock = leaseClock;
  }

  /** Current controller's owner id, or null (tests, diagnostics). */
  public String controllerOwner() {
    synchronized(this.controllerLock) {
      return this.controller == null ? null : this.controller.lease.owner();
    }
  }

  /** Ends the controller role of {@code c} (if it still holds it) and tells the handler to undo everything it owns. */
  private boolean dropController(final Client c, final String reason, final boolean onlyExpired) {
    final ControllerLease lease;
    synchronized(this.controllerLock) {
      if(this.controller != c || onlyExpired && c.lease.active()) {
        return false;
      }
      lease = c.lease;
      lease.revoke();
      if(onlyExpired) {
        c.ended = true;
      }
      c.lease = null;
      c.maxLine = BridgeProtocol.MAX_REQUEST_BYTES;
      this.controller = null;
    }
    this.preview.release(lease, reason);
    return true;
  }

  private void leaseLoop() {
    while(!this.closed) {
      try {
        Thread.sleep(Math.max(20, Math.min(100, this.config.leaseMillis() / 4)));
      } catch(final InterruptedException e) {
        return;
      }
      final Client c;
      synchronized(this.controllerLock) {
        c = this.controller;
      }
      if(c != null && this.dropController(c, BridgeProtocol.ERR_LEASE, true)) {
        c.terminate(BridgeProtocol.error(BridgeProtocol.ERR_LEASE, "the controller lease expired; the game will release its temporary state at the next engine boundary", null));
      }
    }
  }

  public synchronized void start() throws IOException {
    if(this.server != null) {
      throw new IllegalStateException("already started");
    }
    this.server = new ServerSocket();
    this.server.setReuseAddress(true);
    this.server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), this.config.port()), 4);
    this.acceptThread = new Thread(this::acceptLoop, "devbridge-accept");
    this.acceptThread.setDaemon(true);
    this.acceptThread.start();
    if(this.preview != null) {
      this.leaseThread = new Thread(this::leaseLoop, "devbridge-lease");
      this.leaseThread.setDaemon(true);
      this.leaseThread.start();
    }
  }

  public int port() {
    return this.server.getLocalPort();
  }

  public int activeClients() {
    int n = 0;
    for(final Client c : this.clients) {
      if(c.thread.isAlive()) {
        n++;
      }
    }
    return n;
  }

  private void acceptLoop() {
    while(!this.closed) {
      final Socket s;
      try {
        s = this.server.accept();
      } catch(final IOException e) {
        return;   // closed
      }
      try {
        if(!s.getInetAddress().isLoopbackAddress()) {
          s.close();
          continue;
        }
        final boolean accepted;
        synchronized(this.clients) {
          this.clients.removeIf(c -> !c.thread.isAlive());
          accepted = !this.closed && this.clients.size() < this.config.maxClients();
          if(accepted) {
            this.accepted.incrementAndGet();
            final Client c = new Client(s, this.clientSerial.incrementAndGet());
            this.clients.add(c);
            c.thread.start();
          }
        }
        if(!accepted) {
          this.refused.incrementAndGet();
          this.reply(s.getOutputStream(), BridgeProtocol.error(BridgeProtocol.ERR_BUSY, "too many connected clients", null));
          s.close();
        }
      } catch(final IOException e) {
        try {
          s.close();
        } catch(final IOException ignored) { }
      }
    }
  }

  private final class Client implements Runnable {
    final Socket socket;
    final Thread thread;
    final Thread dispatcher;
    final ArrayBlockingQueue<Request> inbox = new ArrayBlockingQueue<>(8);
    private volatile OutputStream output;
    private volatile boolean ended;
    private double tokens = DevBridgeServer.this.config.requestsPerSecond();
    private long lastRefill = System.nanoTime();
    private int rateViolations;
    final String owner;
    private ControllerLease lease; // controllerLock
    private int grant;
    private int lastControlId;
    /** Reading limit for this connection: observers stay small, only the controller may send a correction payload. */
    private volatile int maxLine = BridgeProtocol.MAX_REQUEST_BYTES;
    private double previewTokens = DevBridgeServer.this.config.previewsPerSecond();
    private long previewRefill = System.nanoTime();

    Client(final Socket socket, final int serial) {
      this.socket = socket;
      this.owner = "client-" + serial;
      this.thread = new Thread(this, "devbridge-client-" + serial);
      this.thread.setDaemon(true);
      this.dispatcher = new Thread(this::dispatchLoop, "devbridge-dispatch-" + serial);
      this.dispatcher.setDaemon(true);
    }

    private boolean allow() {
      final long now = System.nanoTime();
      final double rps = DevBridgeServer.this.config.requestsPerSecond();
      this.tokens = Math.min(rps, this.tokens + (now - this.lastRefill) / 1e9 * rps);
      this.lastRefill = now;
      if(this.tokens >= 1.0) {
        this.tokens -= 1.0;
        return true;
      }
      return false;
    }

    private ControllerLease lease() {
      synchronized(DevBridgeServer.this.controllerLock) {
        return this.lease != null && this.lease.active() ? this.lease : null;
      }
    }

    private void renew() {
      synchronized(DevBridgeServer.this.controllerLock) {
        if(this.lease != null) {
          this.lease.renew();
        }
      }
    }

    /** Grants the single controller role (or says who holds it). Only the controller may send a correction payload, so only it gets the larger line limit. */
    private JsonObject claim() {
      if(DevBridgeServer.this.preview == null) {
        return BridgeProtocol.error(BridgeProtocol.ERR_UNSUPPORTED, "this bridge does not accept a controller", null);
      }
      synchronized(DevBridgeServer.this.controllerLock) {
        if(this.ended || DevBridgeServer.this.closed) {
          return BridgeProtocol.error(BridgeProtocol.ERR_NOT_CONTROLLER, "the connection ended", null);
        }
        final Client held = DevBridgeServer.this.controller;
        if(held != null && held != this) {
          return BridgeProtocol.error(BridgeProtocol.ERR_CONTROLLER_BUSY, "another client already controls the preview (" + held.lease.owner() + "); only one controller at a time", null);
        }
        if(held == null) {
          this.lease = new ControllerLease(this.owner + "-" + ++this.grant, DevBridgeServer.this.leaseClock, DevBridgeServer.this.config.leaseMillis() * 1_000_000L);
          DevBridgeServer.this.controller = this;
        } else if(!this.lease.renew()) {
          return BridgeProtocol.error(BridgeProtocol.ERR_LEASE, "the controller lease expired", null);
        }
        this.maxLine = DevBridgeServer.this.config.maxPreviewBytes();
        final JsonObject r = new JsonObject();
        r.addProperty("type", "control_granted");
        r.addProperty("owner", this.lease.owner());
        r.addProperty("lease_ms", DevBridgeServer.this.config.leaseMillis());
        r.addProperty("max_preview_bytes", DevBridgeServer.this.config.maxPreviewBytes());
        return r;
      }
    }

    private boolean allowPreview() {
      final long now = System.nanoTime();
      final double rps = DevBridgeServer.this.config.previewsPerSecond();
      this.previewTokens = Math.min(Math.max(1.0, rps), this.previewTokens + (now - this.previewRefill) / 1e9 * rps);
      this.previewRefill = now;
      if(this.previewTokens >= 1.0) {
        this.previewTokens -= 1.0;
        return true;
      }
      return false;
    }

    @Override
    public void run() {
      try {
        this.serve();
      } finally {
        this.terminate(null);
        this.dispatcher.interrupt();
        try {
          this.dispatcher.join(2000);
        } catch(final InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
    }

    private void terminate(final JsonObject message) {
      this.ended = true;
      DevBridgeServer.this.dropController(this, "disconnected", false);
      try {
        if(message != null && this.output != null) {
          DevBridgeServer.this.reply(this.output, message);
        }
      } catch(final IOException ignored) {
      } finally {
        try {
          this.socket.close();
        } catch(final IOException ignored) { }
      }
    }

    private void serve() {
      try(this.socket) {
        this.socket.setTcpNoDelay(true);
        final InputStream in = this.socket.getInputStream();
        final OutputStream out = this.socket.getOutputStream();
        this.output = out;
        boolean ready = false;
        this.socket.setSoTimeout(DevBridgeServer.this.config.handshakeTimeoutMs());
        while(!DevBridgeServer.this.closed) {
          final BridgeProtocol.Line line;
          try {
            line = BridgeProtocol.readLine(in, () -> this.maxLine);
          } catch(final SocketTimeoutException e) {
            DevBridgeServer.this.reply(out, BridgeProtocol.error(ready ? BridgeProtocol.ERR_BAD_REQUEST : BridgeProtocol.ERR_NOT_READY, ready ? "idle timeout" : "no hello within the handshake time", null));
            return;
          }
          if(line.tooLarge()) {
            DevBridgeServer.this.oversized.incrementAndGet();
            DevBridgeServer.this.reply(out, BridgeProtocol.error(BridgeProtocol.ERR_TOO_LARGE, "request larger than " + this.maxLine + " bytes", null));
            return;
          }
          if(line.eof()) {
            return;
          }
          final JsonObject req = BridgeProtocol.parseRequest(line.text());
          if(req == null) {
            DevBridgeServer.this.reply(out, BridgeProtocol.error(BridgeProtocol.ERR_BAD_REQUEST, "not a JSON object with a string type", null));
            if(!ready) {
              return;
            }
            continue;
          }
          final String type = req.get("type").getAsString();
          final Integer id = requestId(req);
          if(!this.allow()) {
            DevBridgeServer.this.rateLimited.incrementAndGet();
            DevBridgeServer.this.reply(out, BridgeProtocol.error(BridgeProtocol.ERR_RATE, "too many requests; limit " + (int)DevBridgeServer.this.config.requestsPerSecond() + " per second", id));
            if(++this.rateViolations >= 5) {
              return;
            }
            continue;
          }
          this.rateViolations = 0;
          if(!ready) {
            if(!"hello".equals(type)) {
              DevBridgeServer.this.reply(out, BridgeProtocol.error(BridgeProtocol.ERR_NOT_READY, "send hello first", id));
              return;
            }
            if(!DevBridgeServer.this.handshake(req, out)) {
              return;
            }
            ready = true;
            this.socket.setSoTimeout(DevBridgeServer.this.config.idleTimeoutMs());
            this.dispatcher.start();
            continue;
          }
          this.renew();   // only a well-formed request within the rate limit renews a live grant
          if(!this.inbox.offer(new Request(type, id, req))) {
            DevBridgeServer.this.reply(out, BridgeProtocol.error(BridgeProtocol.ERR_BUSY, "too many pending requests", id));
            return;
          }
        }
      } catch(final IOException e) {
        // peer closed or server closing
      }
    }

    private void dispatchLoop() {
      try {
        while(!this.ended && !DevBridgeServer.this.closed) {
          final Request request = this.inbox.take();
          final String type = request.type();
          final Integer id = request.id();
          final JsonObject req = request.body();
          final OutputStream out = this.output;
          if(isControl(type) && (req.has("id") || "game_step".equals(type) || "preview_restore".equals(type))) {
            if(id == null || id < 1) {
              DevBridgeServer.this.reply(out, BridgeProtocol.error(BridgeProtocol.ERR_BAD_REQUEST, "a positive integer request id is required", null));
              continue;
            }
            if(id <= this.lastControlId) {
              DevBridgeServer.this.reply(out, BridgeProtocol.error("duplicate_request", "this controller request id has already been used or superseded; check the current snapshot", id));
              continue;
            }
            this.lastControlId = id;
          }
          switch(type) {
            case "snapshot" -> {
              final JsonObject snap = DevBridgeServer.this.source.snapshot(DevBridgeServer.this.config.sessionId(), DevBridgeServer.this.config.engineId(), DevBridgeServer.this.snapshotSeq.incrementAndGet());
              final var actorsRequested = req.get(NativeActorDiscovery.FIELD);
              if(NativeActorDiscovery.available() && actorsRequested != null && actorsRequested.isJsonPrimitive() && actorsRequested.getAsJsonPrimitive().isBoolean() && actorsRequested.getAsBoolean()) {
                snap.add(NativeActorDiscovery.FIELD, NativeActorDiscovery.snapshotJson());
              }
              final JsonObject r = new JsonObject();
              r.addProperty("type", "snapshot");
              if(id != null) {
                r.addProperty("id", id);
              }
              r.add("snapshot", snap);
              DevBridgeServer.this.reply(out, r);
            }
            case "ping" -> {
              final JsonObject r = new JsonObject();
              r.addProperty("type", "pong");
              if(id != null) {
                r.addProperty("id", id);
              }
              r.addProperty("time_ms", System.currentTimeMillis());
              DevBridgeServer.this.reply(out, r);
            }
            case "bye" -> {
              final JsonObject r = new JsonObject();
              r.addProperty("type", "bye");
              DevBridgeServer.this.reply(out, withId(r, id));
              return;
            }
            case "hello" -> DevBridgeServer.this.reply(out, BridgeProtocol.error(BridgeProtocol.ERR_BAD_REQUEST, "already connected", id));
            case "claim_control" -> DevBridgeServer.this.reply(out, withId(this.claim(), id));
            case "release_control" -> {
              DevBridgeServer.this.dropController(this, "released", false);
              final JsonObject r = new JsonObject();
              r.addProperty("type", "control_released");
              DevBridgeServer.this.reply(out, withId(r, id));
            }
            case "preview_set", "preview_restore" -> {
              final ControllerLease lease = this.lease();
              if(DevBridgeServer.this.preview == null) {
                DevBridgeServer.this.reply(out, BridgeProtocol.error(BridgeProtocol.ERR_UNSUPPORTED, "this bridge does not accept a correction preview", id));
              } else if(lease == null) {
                DevBridgeServer.this.reply(out, BridgeProtocol.error(BridgeProtocol.ERR_NOT_CONTROLLER, "send claim_control first (only the controlling client may change the preview)", id));
              } else if(!this.allowPreview()) {
                DevBridgeServer.this.rateLimited.incrementAndGet();
                DevBridgeServer.this.reply(out, BridgeProtocol.error(BridgeProtocol.ERR_RATE, "too many preview updates; limit " + (int)DevBridgeServer.this.config.previewsPerSecond() + " per second", id));
              } else {
                final String sid = DevBridgeServer.this.config.sessionId();
                final JsonObject r = "preview_set".equals(type) ? DevBridgeServer.this.preview.set(lease, sid, req) : DevBridgeServer.this.preview.restore(lease, sid, req);
                DevBridgeServer.this.reply(out, withId(r, id));
              }
            }
            case "game_pause", "game_resume", "game_step" -> {
              final ControllerLease lease = this.lease();
              if(DevBridgeServer.this.preview == null) {
                DevBridgeServer.this.reply(out, BridgeProtocol.error(BridgeProtocol.ERR_UNSUPPORTED, "this bridge does not control the game", id));
              } else if(lease == null) {
                DevBridgeServer.this.reply(out, BridgeProtocol.error(BridgeProtocol.ERR_NOT_CONTROLLER, "send claim_control first (only the controlling client may pause or step the game)", id));
              } else {
                DevBridgeServer.this.reply(out, withId(DevBridgeServer.this.preview.gameControl(lease, DevBridgeServer.this.config.sessionId(), req), id));
              }
            }
            case "capture_pose" -> {
              if(DevBridgeServer.this.preview == null) {
                DevBridgeServer.this.reply(out, BridgeProtocol.error(BridgeProtocol.ERR_UNSUPPORTED, "this bridge does not provide pose capture", id));
              } else {
                DevBridgeServer.this.reply(out, withId(DevBridgeServer.this.preview.capture(DevBridgeServer.this.config.sessionId(), req), id));
              }
            }
            default -> DevBridgeServer.this.reply(out, BridgeProtocol.error(BridgeProtocol.ERR_UNSUPPORTED, "unsupported request \"" + sanitize(type) + "\"; this bridge accepts only hello, snapshot, ping, bye, claim_control, release_control, preview_set, preview_restore, capture_pose, game_pause, game_resume and game_step", id));
          }
        }
      } catch(final IOException | InterruptedException e) {
        // peer closed or server closing
      } finally {
        this.terminate(null);
      }
    }
  }

  private record Request(String type, Integer id, JsonObject body) { }

  private static Integer requestId(final JsonObject req) {
    final var value = req.get("id");
    if(value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
      try {
        return Integer.valueOf(value.getAsString());
      } catch(final NumberFormatException ignored) { }
    }
    return null;
  }

  private static boolean isControl(final String type) {
    return switch(type) {
      case "claim_control", "release_control", "preview_set", "preview_restore", "game_pause", "game_resume", "game_step" -> true;
      default -> false;
    };
  }

  private static JsonObject withId(final JsonObject o, final Integer id) {
    if(id != null && !o.has("id")) {
      o.addProperty("id", id);
    }
    return o;
  }

  private static String sanitize(final String s) {
    final String t = s.length() > 40 ? s.substring(0, 40) : s;
    return t.replaceAll("[^A-Za-z0-9_.-]", "?");
  }

  private boolean handshake(final JsonObject req, final OutputStream out) throws IOException {
    final String presented = req.has("token") && req.get("token").isJsonPrimitive() ? req.get("token").getAsString() : "";
    if(!MessageDigest.isEqual(presented.getBytes(StandardCharsets.UTF_8), this.config.token().getBytes(StandardCharsets.UTF_8))) {
      this.authFailures.incrementAndGet();
      try {
        Thread.sleep(250);   // slows guessing; on this client's own thread only
      } catch(final InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      this.reply(out, BridgeProtocol.error(BridgeProtocol.ERR_BAD_AUTH, "invalid session token", null));
      return false;
    }
    final int clientProtocol = req.has("protocol") && req.get("protocol").isJsonPrimitive() && req.get("protocol").getAsJsonPrimitive().isNumber() ? req.get("protocol").getAsInt() : -1;
    if(clientProtocol != BridgeProtocol.VERSION) {
      this.protocolMismatches.incrementAndGet();
      final JsonObject e = BridgeProtocol.error(BridgeProtocol.ERR_PROTOCOL, "this bridge speaks protocol " + BridgeProtocol.VERSION + ", the client sent " + clientProtocol, null);
      e.addProperty("server_protocol", BridgeProtocol.VERSION);
      this.reply(out, e);
      return false;
    }
    final JsonObject r = new JsonObject();
    r.addProperty("type", "hello_ok");
    r.addProperty("protocol", BridgeProtocol.VERSION);
    r.addProperty("server", BridgeProtocol.SERVER_NAME);
    r.addProperty("session_id", this.config.sessionId());
    r.addProperty("engine_id", this.config.engineId() == null ? "" : this.config.engineId());
    r.addProperty("read_only", this.preview == null);
    final JsonArray caps = BridgeProtocol.stringArray(BridgeProtocol.CAP_SNAPSHOT, BridgeProtocol.CAP_PING, BridgeProtocol.CAP_BATTLE);
    if(NativeActorDiscovery.available()) {
      caps.add(NativeActorDiscovery.CAPABILITY);
    }
    if(this.preview != null) {
      caps.add(BridgeProtocol.CAP_PREVIEW);
      caps.add(BridgeProtocol.CAP_CAPTURE);
      caps.add(BridgeProtocol.CAP_PAUSE);
      r.addProperty("lease_ms", this.config.leaseMillis());
      r.addProperty("max_preview_bytes", this.config.maxPreviewBytes());
    }
    r.add("capabilities", caps);
    r.addProperty("max_request_bytes", BridgeProtocol.MAX_REQUEST_BYTES);
    r.addProperty("requests_per_second", this.config.requestsPerSecond());
    this.reply(out, r);
    return true;
  }

  private void reply(final OutputStream out, final JsonObject o) throws IOException {
    byte[] bytes = BridgeProtocol.encode(o).getBytes(StandardCharsets.UTF_8);
    if(bytes.length > BridgeProtocol.MAX_RESPONSE_BYTES) {
      bytes = BridgeProtocol.encode(BridgeProtocol.error(BridgeProtocol.ERR_TOO_LARGE, "response exceeded the size limit", null)).getBytes(StandardCharsets.UTF_8);
    }
    synchronized(out) {
      out.write(bytes);
      out.flush();
    }
  }

  /** Stops accepting, closes every client socket and joins the worker threads. Idempotent. */
  @Override
  public synchronized void close() {
    if(this.closed) {
      return;
    }
    this.closed = true;
    try {
      if(this.server != null) {
        this.server.close();
      }
    } catch(final IOException ignored) { }
    final Client held;
    synchronized(this.controllerLock) {
      held = this.controller;
    }
    if(held != null) {
      this.dropController(held, "game_shutdown", false);
    }
    if(this.leaseThread != null) {
      this.leaseThread.interrupt();
    }
    final List<Client> snapshot;
    synchronized(this.clients) {
      snapshot = new ArrayList<>(this.clients);
    }
    for(final Client c : snapshot) {
      try {
        c.socket.close();
      } catch(final IOException ignored) { }
    }
    final List<Thread> threads = new ArrayList<>();
    if(this.acceptThread != null) {
      threads.add(this.acceptThread);
    }
    if(this.leaseThread != null) {
      threads.add(this.leaseThread);
    }
    for(final Client c : snapshot) {
      threads.add(c.thread);
    }
    for(final Thread t : threads) {
      try {
        t.join(2000);
      } catch(final InterruptedException e) {
        Thread.currentThread().interrupt();
        break;
      }
    }
    this.clients.clear();
  }

  public boolean isClosed() {
    return this.closed;
  }
}
