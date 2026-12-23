package legend.game.posestudio;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Phase 11A/11B: the Studio's client of the development game bridge (protocol 2). It runs on its own daemon thread, never on the JavaFX thread; the owner receives immutable {@link Status} and
 * {@link LiveSnapshot} values through a listener (the view re-posts them to the UI thread) and can read the latest ones at any time. It observes (hello, snapshot, bye) and, only when the user asks, becomes the single controller to preview a correction in the game and to capture the rendered pose (claim_control, preview_set, preview_restore, capture_pose). It never sends a file path or a command.
 *
 * <p>While connected it polls; if the game goes away (closed socket, timeout, restart) it reports that and retries with a growing delay, re-reading the session file because a restarted game has a new port
 * and token. A refusal that retrying cannot fix (wrong token, protocol mismatch, non-loopback host) stops the client with the reason. {@link #disconnect} (and {@link #close}) end the worker and close the
 * socket; no thread outlives them.
 */
public final class LiveGameClient implements AutoCloseable {
  public static final int PROTOCOL = 2;
  public static final int MAX_LINE_BYTES = 262144;
  private static final int REPLY_TIMEOUT_MS = 3000;

  public enum State { DISCONNECTED, CONNECTING, CONNECTED, ERROR }

  /** Connection status: {@code code} is a bridge error code or a local one (session_missing, session_invalid, not_loopback, connection_lost). {@code fatal} errors are not retried. */
  public record Status(State state, String message, String code, boolean fatal, String sessionId, String engineId, int protocol, List<String> capabilities) {
    static Status of(final State state, final String message) {
      return new Status(state, message, "", false, "", "", 0, List.of());
    }
  }

  /** What happened to a preview request or to the control of the game: {@code kind} is control_denied, submitted, rejected, restoring, lease_lost or released. */
  public record PreviewEvent(String kind, long revision, String instanceId, String code, String message) { }

  /** The answer to a pose capture request: {@code capture} is the game's capture object when {@code ok}. */
  public record CaptureEvent(boolean ok, com.google.gson.JsonObject capture, String code, String message) { }

  /** A session file that cannot be used: {@code fatal} problems are not retried (they need the user). */
  public static final class SessionException extends IOException {
    public final String code;
    public final boolean fatal;

    public SessionException(final String code, final String message, final boolean fatal) {
      super(message);
      this.code = code;
      this.fatal = fatal;
    }
  }

  /** Chooses the session file at every (re)connection attempt (automatic discovery); throws {@link SessionException} when there is none or it is ambiguous. */
  public interface SessionResolver {
    Path resolve() throws SessionException;
  }

  /** The answer to a pause, resume or step request: {@code kind} is paused, resumed, stepped or rejected; {@code game} is the game's pause state after it (may be null). */
  public record GameEvent(String kind, boolean ok, String code, String message, com.google.gson.JsonObject game) { }

  public interface Listener {
    void onStatus(Status status);

    void onSnapshot(LiveSnapshot snapshot);

    default void onPreview(final PreviewEvent event) { }

    default void onCapture(final CaptureEvent event) { }

    default void onGame(final GameEvent event) { }
  }

  private final SessionResolver resolver;
  private final Listener listener;
  private final int pollMillis;
  private Thread worker;
  private volatile boolean wanted;
  private volatile Socket socket;
  private volatile Status status = Status.of(State.DISCONNECTED, "Not connected.");
  private volatile LiveSnapshot latest;
  /** Diagnostics for the Advanced view. */
  public final AtomicInteger requests = new AtomicInteger(), errors = new AtomicInteger(), reconnects = new AtomicInteger();
  private volatile long lastRttMillis = -1;

  public LiveGameClient(final Path sessionFile, final Listener listener, final int pollMillis) {
    this(() -> sessionFile, listener, pollMillis);
    this.fixedFile = sessionFile;
  }

  public LiveGameClient(final SessionResolver resolver, final Listener listener, final int pollMillis) {
    this.resolver = resolver;
    this.listener = listener;
    this.pollMillis = Math.max(50, pollMillis);
  }

  private Path fixedFile;

  public Status status() {
    return this.status;
  }

  public LiveSnapshot latest() {
    return this.latest;
  }

  public long lastRttMillis() {
    return this.lastRttMillis;
  }

  /** The fixed session file, or null when the client discovers it. */
  public Path sessionFile() {
    return this.fixedFile;
  }

  public synchronized boolean isRunning() {
    return this.worker != null && this.worker.isAlive();
  }

  /** Starts (or restarts after a fatal error) the worker. Returns immediately. */
  public synchronized void connect() {
    if(this.isRunning()) {
      return;
    }
    this.wanted = true;
    this.latest = null;
    this.setStatus(Status.of(State.CONNECTING, "Connecting to the game..."));
    this.worker = new Thread(this::run, "live-game-client");
    this.worker.setDaemon(true);
    this.worker.start();
  }

  /** Ends the worker, closes the socket and reports "not connected". Safe to call repeatedly and from any thread. */
  public void disconnect() {
    final Thread t;
    synchronized(this) {
      this.wanted = false;
      t = this.worker;
      this.clearLink();
      this.closeSocket();
      this.setStatus(Status.of(State.DISCONNECTED, "Not connected."));
    }
    if(t != null && t != Thread.currentThread()) {
      t.interrupt();
      try {
        t.join(3000);
      } catch(final InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }

  @Override
  public void close() {
    this.disconnect();
  }

  private void closeSocket() {
    final Socket s = this.socket;
    if(s != null) {
      try {
        s.close();
      } catch(final IOException ignored) { }
    }
  }

  private void setStatus(final Status s) {
    this.status = s;
    try {
      this.listener.onStatus(s);
    } catch(final RuntimeException ignored) {
      // a listener failure must never stop the worker
    }
  }

  private synchronized void setWorkerStatus(final Status s) {
    if(this.wanted) {
      this.setStatus(s);
      if(s.fatal()) {
        this.wanted = false;
      }
    }
  }

  private void run() {
    long retryMillis = 500;
    boolean everConnected = false;
    while(this.wanted) {
      try {
        final Session s = this.readSession();
        try(Socket sock = new Socket()) {
          synchronized(this) {
            if(!this.wanted) {
              return;
            }
            this.socket = sock;
          }
          sock.connect(new InetSocketAddress(InetAddress.getByName(s.host), s.port), 3000);
          sock.setSoTimeout(REPLY_TIMEOUT_MS);
          sock.setTcpNoDelay(true);
          final InputStream in = sock.getInputStream();
          final OutputStream out = sock.getOutputStream();
          final JsonObject hello = new JsonObject();
          hello.addProperty("type", "hello");
          hello.addProperty("protocol", PROTOCOL);
          hello.addProperty("token", s.token);
          hello.addProperty("client", "hd-pose-studio");
          write(out, hello);
          final JsonObject ok = readJson(in, System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(REPLY_TIMEOUT_MS));
          if(ok == null) {
            throw new IOException("the game closed the connection during the handshake");
          }
          if("error".equals(str(ok, "type"))) {
            final String code = str(ok, "code");
            final boolean fatal = !"busy".equals(code) && !"rate_limited".equals(code);
            this.errors.incrementAndGet();
            this.setWorkerStatus(new Status(State.ERROR, friendly(code, str(ok, "message"), ok), code, fatal, "", "", 0, List.of()));
            if(fatal) {
              return;
            }
            throw new IOException(str(ok, "message"));
          }
          if(!"hello_ok".equals(str(ok, "type"))) {
            throw new IOException("unexpected reply " + str(ok, "type"));
          }
          final List<String> caps = new ArrayList<>();
          if(ok.has("capabilities") && ok.get("capabilities").isJsonArray()) {
            ok.getAsJsonArray("capabilities").forEach(e -> caps.add(e.getAsString()));
          }
          if(!ok.has("read_only")) {
            this.errors.incrementAndGet();
            this.setWorkerStatus(new Status(State.ERROR, "The game side did not say whether it is read-only; this Studio version refuses to talk to it.", "not_read_only", true, "", "", 0, List.of()));
            return;
          }
          if(everConnected) {
            this.reconnects.incrementAndGet();
          }
          everConnected = true;
          retryMillis = 500;
          final Link connected = new Link(str(ok, "session_id"), System.nanoTime(), ok.has("max_preview_bytes") ? ok.get("max_preview_bytes").getAsInt() : 0, List.copyOf(caps));
          final Status ready = new Status(State.CONNECTED, "Connected to the game.", "", false, connected.sessionId(), str(ok, "engine_id"), ok.has("protocol") ? ok.get("protocol").getAsInt() : PROTOCOL, List.copyOf(caps));
          this.commandId = 0;
          while(this.wanted) {
            final JsonObject req = new JsonObject();
            req.addProperty("type", "snapshot");
            if(connected.capabilities().contains(NativeActors.CAPABILITY)) {
              req.addProperty(NativeActors.FIELD, true);
            }
            final long t0 = System.nanoTime();
            final JsonObject resp = this.request(in, out, req, "snapshot");
            if("error".equals(str(resp, "type"))) {
              this.errors.incrementAndGet();
              if("rate_limited".equals(str(resp, "code"))) {
                Thread.sleep(this.pollMillis * 2L);
                continue;
              }
              throw new IOException(str(resp, "message"));
            }
            this.lastRttMillis = (System.nanoTime() - t0) / 1_000_000L;
            final LiveSnapshot snap = LiveSnapshot.parse(resp.getAsJsonObject("snapshot"), System.nanoTime());
            if(!connected.sessionId().equals(snap.sessionId())) {
              throw new IOException("the snapshot belongs to a different game session");
            }
            synchronized(this) {
              if(!this.wanted) {
                return;
              }
              if(this.link == null) {
                this.link = connected;
                this.setStatus(ready);
              }
              if(this.latest == null || snap.seq() > this.latest.seq()) {
                try {
                  this.listener.onSnapshot(snap);
                } catch(final RuntimeException ignored) { }
                if(this.wanted && this.link == connected) {
                  this.latest = snap;
                }
              }
            }
            // Wait for the next poll, but wake at once for a command: preview, restore and capture are answered between two snapshots on this same connection.
            final Queued cmd = this.commands.poll(this.pollMillis, java.util.concurrent.TimeUnit.MILLISECONDS);
            if(cmd != null && this.wanted && cmd.link() == this.link) {
              this.execute(cmd, in, out);
            }
          }
          try {
            final JsonObject bye = new JsonObject();
            bye.addProperty("type", "bye");
            write(out, bye);
          } catch(final IOException ignored) { }
          return;
        }
      } catch(final SessionException f) {
        this.errors.incrementAndGet();
        this.setWorkerStatus(new Status(f.fatal ? State.ERROR : State.CONNECTING, f.getMessage(), f.code, f.fatal, "", "", 0, List.of()));
        if(f.fatal) {
          return;
        }
      } catch(final InterruptedException e) {
        return;
      } catch(final IOException e) {
        if(!this.wanted) {
          return;
        }
        this.errors.incrementAndGet();
        this.clearLink();
        this.setWorkerStatus(new Status(State.CONNECTING, everConnected ? "The connection to the game was lost (" + e.getMessage() + "). Trying again..." : "Could not reach the game (" + e.getMessage() + "). Trying again...",
          "connection_lost", false, "", "", 0, List.of()));
      } catch(final RuntimeException e) {
        this.errors.incrementAndGet();
        this.clearLink();
        this.setWorkerStatus(new Status(State.ERROR, "Unexpected reply from the game: " + e.getMessage(), "bad_reply", true, "", "", 0, List.of()));
        return;
      } finally {
        this.socket = null;
        this.clearLink();
      }
      try {
        Thread.sleep(retryMillis);
      } catch(final InterruptedException e) {
        return;
      }
      retryMillis = Math.min(5000, retryMillis * 2);
    }
  }

  // ---- Phase 11B: control, correction preview and pose capture -------------------------------------------------------------------------------------------

  /** What the current connection negotiated. */
  private record Link(String sessionId, long startedNanos, int maxPreviewBytes, List<String> capabilities) { }

  private record Queued(Link link, Command command, long intent, long battleGeneration) { }

  private sealed interface Command permits PreviewSet, PreviewRestore, Capture, GameCommand { }

  private sealed interface GameCommand extends Command permits GamePause, GameResume, GameStep { }

  private record GamePause() implements GameCommand { }

  private record GameResume() implements GameCommand { }

  private record GameStep(int ticks) implements GameCommand { }

  private record PreviewSet(String instanceId, long generation, String observedClip, String importedPackageId, long revision, String clipFingerprint, JsonObject payload) implements Command { }

  private record PreviewRestore(String instanceId, long generation) implements Command { }

  private record Capture(String instanceId, long generation, String observedClip) implements Command { }

  private final java.util.concurrent.LinkedBlockingQueue<Queued> commands = new java.util.concurrent.LinkedBlockingQueue<>(8);
  private volatile Link link;
  private volatile String controllerOwner = "";
  private final java.util.concurrent.atomic.AtomicLong revisions = new java.util.concurrent.atomic.AtomicLong();
  private int commandId;
  private long previewIntent, gameIntent;

  private synchronized void clearLink() {
    this.latest = null;
    this.link = null;
    this.controllerOwner = "";
    this.commands.clear();
  }

  private synchronized boolean offer(final Command command, final LiveSnapshot observed) {
    if(!this.wanted || this.link == null || this.latest == null) {
      return false;
    }
    if(observed != null && (!this.link.sessionId().equals(observed.sessionId()) || observed.receivedNanos() - this.link.startedNanos() < 0)) {
      return false;
    }
    final LiveSnapshot source = observed == null ? this.latest : observed;
    final boolean preview = command instanceof PreviewSet || command instanceof PreviewRestore;
    final boolean game = command instanceof GameCommand;
    final long intent = preview ? this.previewIntent + 1 : game ? this.gameIntent + 1 : 0;
    if(!this.commands.offer(new Queued(this.link, command, intent, source.game().battleGeneration()))) {
      return false;
    }
    if(preview) {
      this.previewIntent = intent;
    } else if(game) {
      this.gameIntent = intent;
    }
    return true;
  }

  /** True while this client holds the single controller role of the game (a preview may be active). */
  public boolean controlling() {
    return !this.controllerOwner.isEmpty();
  }

  public String controllerOwner() {
    return this.controllerOwner;
  }

  /** True when the connected game offers the correction preview (a game started with the bridge on, protocol 2). */
  public boolean supportsPreview() {
    final Link l = this.link;
    return l != null && l.capabilities().contains("preview.battle");
  }

  /** Next revision number of a preview request (1, 2, 3...; a larger number replaces the earlier preview, a smaller one is refused as stale). */
  public long nextRevision() {
    return this.revisions.incrementAndGet();
  }

  /**
   * Queues a preview request for the connected game: {@code payload} is a complete correction (the same document Export Correction writes) for the animation whose fingerprint is {@code clipFingerprint} on
   * the game character {@code instanceId}. Returns false when there is no connection or the queue is full. The outcome arrives later as a {@link PreviewEvent}: "submitted" means the game validated it (it is
   * applied at its next draw, which the snapshot's preview state confirms), "rejected" means nothing changed.
   */
  public synchronized boolean submitPreview(final String instanceId, final long revision, final String clipFingerprint, final JsonObject payload) {
    final LiveSnapshot snapshot = this.latest;
    final LiveSnapshot.Instance target = snapshot == null ? null : snapshot.find(instanceId);
    return target == null ? this.offer(new PreviewSet(instanceId, 0, "", "", revision, clipFingerprint, payload.deepCopy()), snapshot)
      : this.submitPreview(snapshot, target, revision, clipFingerprint, payload);
  }

  boolean submitPreview(final LiveSnapshot snapshot, final LiveSnapshot.Instance target, final long revision, final String clipFingerprint, final JsonObject payload) {
    return this.offer(new PreviewSet(target.id(), target.targetGeneration(), target.clipFingerprint(), target.importedTarget().packageId(), revision, clipFingerprint, payload.deepCopy()), snapshot);
  }

  /** Queues "restore the production animation" for one game character. */
  public synchronized boolean restorePreview(final String instanceId) {
    final LiveSnapshot snapshot = this.latest;
    final LiveSnapshot.Instance target = snapshot == null ? null : snapshot.find(instanceId);
    return this.restorePreview(snapshot, instanceId, target == null ? 0 : target.targetGeneration());
  }

  boolean restorePreview(final LiveSnapshot snapshot, final String instanceId, final long generation) {
    return this.offer(new PreviewRestore(instanceId, generation), snapshot);
  }

  /** True when the connected game can be paused and stepped by this Studio (a game started with the bridge of this version). */
  public boolean supportsPause() {
    final Link l = this.link;
    return l != null && l.capabilities().contains("control.pause");
  }

  /** Queues "pause the game" (engine pause of the script engine; the screen keeps drawing). The outcome arrives as a {@link GameEvent}. */
  public boolean pauseGame() {
    return this.pauseGame(null);
  }

  boolean pauseGame(final LiveSnapshot observed) {
    return this.offer(new GamePause(), observed);
  }

  /** Queues "resume the game". */
  public boolean resumeGame() {
    return this.resumeGame(null);
  }

  boolean resumeGame(final LiveSnapshot observed) {
    return this.offer(new GameResume(), observed);
  }

  /** Queues a step of {@code ticks} engine ticks (1 to 32) while this Studio holds the pause. One tick is one script frame, not a rendered frame and not an animation key. */
  public boolean stepGame(final int ticks) {
    return this.stepGame(null, ticks);
  }

  boolean stepGame(final LiveSnapshot observed, final int ticks) {
    return this.offer(new GameStep(ticks), observed);
  }

  /** Queues a pose capture; the result arrives as a {@link CaptureEvent}. */
  public synchronized boolean requestCapture(final String instanceId) {
    final LiveSnapshot snapshot = this.latest;
    final LiveSnapshot.Instance target = snapshot == null ? null : snapshot.find(instanceId);
    return target == null ? this.offer(new Capture(instanceId, 0, ""), snapshot) : this.requestCapture(snapshot, target);
  }

  boolean requestCapture(final LiveSnapshot snapshot, final LiveSnapshot.Instance target) {
    return this.offer(new Capture(target.id(), target.targetGeneration(), target.clipFingerprint()), snapshot);
  }

  private void preview(final String kind, final long revision, final String instance, final String code, final String message) {
    try {
      this.listener.onPreview(new PreviewEvent(kind, revision, instance, code, message));
    } catch(final RuntimeException ignored) { }
  }

  private synchronized void preview(final Queued queued, final String kind, final long revision, final String instance, final String code, final String message) {
    if(this.wanted && this.link == queued.link() && this.previewIntent == queued.intent()) {
      this.preview(kind, revision, instance, code, message);
    }
  }

  /** A pushed or answered {@code lease_expired} means the game dropped this client's control and its preview: report it, then end the connection (the loop reconnects as an observer). */
  private synchronized void checkLease(final JsonObject resp) throws IOException {
    if("error".equals(str(resp, "type")) && "lease_expired".equals(str(resp, "code"))) {
      this.controllerOwner = "";
      if(this.wanted && this.link != null) {
        this.preview("lease_lost", 0, "", "lease_expired", "The game ended the control lease. Reconnecting to check game state.");
      }
      throw new IOException("the game ended the control lease");
    }
  }

  private JsonObject request(final InputStream in, final OutputStream out, final JsonObject req, final String expectedType) throws IOException {
    final int id = ++this.commandId;
    req.addProperty("id", id);
    final long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(REPLY_TIMEOUT_MS);
    write(out, req);
    this.requests.incrementAndGet();
    for(int discarded = 0; discarded <= 8; discarded++) {
      final long remaining = deadline - System.nanoTime();
      final Socket connected = this.socket;
      if(remaining <= 0 || connected == null) {
        throw new IOException("no answer from the game");
      }
      connected.setSoTimeout((int)Math.max(1, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(remaining)));
      final JsonObject resp = readJson(in, deadline);
      if(resp == null) {
        throw new IOException("the game closed the connection");
      }
      this.checkLease(resp);
      final String type = str(resp, "type");
      final String responseId = str(resp, "id");
      if(Integer.toString(id).equals(responseId) && (expectedType.equals(type) || "error".equals(type))) {
        return resp;
      }
      try {
        if(Integer.parseInt(responseId) < id) {
          continue;   // a duplicate or late response to an old request
        }
      } catch(final NumberFormatException ignored) { }
      throw new IOException("the game sent a response for a different request");
    }
    throw new IOException("the game sent too many obsolete responses");
  }

  private JsonObject mutate(final InputStream in, final OutputStream out, final JsonObject req, final String expectedType) throws IOException {
    try {
      return this.request(in, out, req, expectedType);
    } catch(final IOException e) {
      throw new IOException("the outcome of the last command is unknown (" + e.getMessage() + "); the next connection will check current game state", e);
    }
  }

  /** Claims the single controller role if this client does not hold it yet; returns an error reply (to report) or null when it holds it. */
  private JsonObject ensureControl(final Link link, final InputStream in, final OutputStream out) throws IOException {
    if(this.controlling()) {
      return null;
    }
    final JsonObject claim = new JsonObject();
    claim.addProperty("type", "claim_control");
    final JsonObject r = this.request(in, out, claim, "control_granted");
    if("error".equals(str(r, "type"))) {
      this.errors.incrementAndGet();
      return r;
    }
    final String owner = str(r, "owner");
    if(owner.isEmpty()) {
      throw new IOException("the game did not identify the controller grant");
    }
    synchronized(this) {
      if(!this.wanted || this.link != link) {
        throw new IOException("the Studio connection ended before the command was sent");
      }
      this.controllerOwner = owner;
    }
    return null;
  }

  private synchronized void game(final Queued queued, final String kind, final boolean ok, final String code, final String message, final JsonObject game) {
    if(this.wanted && this.link == queued.link() && this.gameIntent == queued.intent()) {
      try {
        this.listener.onGame(new GameEvent(kind, ok, code, message, game));
      } catch(final RuntimeException ignored) { }
    }
  }

  private void executeGame(final Queued queued, final InputStream in, final OutputStream out) throws IOException {
    final Link l = queued.link();
    final Command cmd = queued.command();
    if(!l.capabilities().contains("control.pause")) {
      this.game(queued, "rejected", false, "unsupported", "This game cannot be paused from Studio (start it with the live bridge of this version).", null);
      return;
    }
    final String type = cmd instanceof GamePause ? "game_pause" : cmd instanceof GameResume ? "game_resume" : "game_step";
    if(cmd instanceof GameResume && !this.controlling()) {
      this.game(queued, "resumed", true, "", "This Studio holds no pause.", null);
      return;
    }
    final JsonObject denied = this.ensureControl(l, in, out);
    if(denied != null) {
      this.game(queued, "rejected", false, str(denied, "code"), "controller_busy".equals(str(denied, "code")) ? "Another Studio is already controlling the game." : str(denied, "message"), null);
      return;
    }
    final JsonObject req = new JsonObject();
    req.addProperty("type", type);
    req.addProperty("session_id", l.sessionId());
    if(queued.battleGeneration() > 0) {
      req.addProperty("battle_generation", queued.battleGeneration());
    }
    if(cmd instanceof final GameStep st) {
      req.addProperty("ticks", st.ticks());
    }
    final JsonObject r = this.mutate(in, out, req, "game_control_result");
    if("error".equals(str(r, "type"))) {
      this.errors.incrementAndGet();
      if("not_controller".equals(str(r, "code"))) {
        this.controllerOwner = "";
      }
      this.game(queued, "outcome_unknown".equals(str(r, "code")) ? "uncertain" : "rejected", false, str(r, "code"), str(r, "message"), null);
    } else {
      this.game(queued, cmd instanceof GamePause ? "paused" : cmd instanceof GameResume ? "resumed" : "stepped", true, "", str(r, "note"), r.has("game") && r.get("game").isJsonObject() ? r.getAsJsonObject("game") : null);
    }
  }

  private void execute(final Queued queued, final InputStream in, final OutputStream out) throws IOException {
    final Command cmd = queued.command();
    final Link l = queued.link();
    if(cmd instanceof GameCommand) {
      this.executeGame(queued, in, out);
      return;
    }
    if(cmd instanceof final PreviewSet p) {
      if(!l.capabilities().contains("preview.battle")) {
        this.preview(queued, "rejected", p.revision(), p.instanceId(), "unsupported", "This game does not offer the correction preview (start it with the live bridge of this version).");
        return;
      }
      final String text = p.payload().toString();
      if(l.maxPreviewBytes() > 0 && text.length() + 1024 > l.maxPreviewBytes()) {
        this.preview(queued, "rejected", p.revision(), p.instanceId(), "too_large", "The correction is too large for the game's live limit (" + (text.length() / 1024) + " KiB, limit " + (l.maxPreviewBytes() / 1024) + " KiB).");
        return;
      }
      final JsonObject denied = this.ensureControl(l, in, out);
      if(denied != null) {
        this.preview(queued, "control_denied", p.revision(), p.instanceId(), str(denied, "code"), "controller_busy".equals(str(denied, "code")) ? "Another Studio is already controlling the game preview." : str(denied, "message"));
        return;
      }
      final JsonObject req = new JsonObject();
      req.addProperty("type", "preview_set");
      req.addProperty("session_id", l.sessionId());
      req.addProperty("instance_id", p.instanceId());
      req.addProperty("revision", p.revision());
      req.addProperty("clip_fingerprint", p.clipFingerprint());
      if(!p.importedPackageId().isBlank()) {
        req.addProperty("imported_package_id", p.importedPackageId());
      }
      if(p.generation() > 0) {
        req.addProperty("target_generation", p.generation());
        req.addProperty("observed_clip_fingerprint", p.observedClip());
      }
      req.add("payload", p.payload());
      final JsonObject r = this.mutate(in, out, req, "preview_result");
      if("error".equals(str(r, "type"))) {
        this.errors.incrementAndGet();
        if("not_controller".equals(str(r, "code"))) {
          this.controllerOwner = "";
        }
        this.preview(queued, "outcome_unknown".equals(str(r, "code")) ? "uncertain" : "rejected", p.revision(), p.instanceId(), str(r, "code"), str(r, "message"));
      } else {
        this.preview(queued, "submitted", p.revision(), p.instanceId(), "", str(r, "note"));
      }
    } else if(cmd instanceof final PreviewRestore rs) {
      if(!this.controlling()) {
        this.preview(queued, "restoring", 0, rs.instanceId(), "", "No preview from this Studio is active.");
        return;
      }
      final JsonObject req = new JsonObject();
      req.addProperty("type", "preview_restore");
      req.addProperty("session_id", l.sessionId());
      req.addProperty("instance_id", rs.instanceId());
      if(rs.generation() > 0) {
        req.addProperty("target_generation", rs.generation());
      }
      final JsonObject r = this.mutate(in, out, req, "preview_result");
      if("error".equals(str(r, "type"))) {
        this.errors.incrementAndGet();
        if("not_controller".equals(str(r, "code"))) {
          this.controllerOwner = "";
        }
        this.preview(queued, "outcome_unknown".equals(str(r, "code")) ? "uncertain" : "restore_rejected", 0, rs.instanceId(), str(r, "code"), str(r, "message"));
      } else {
        this.preview(queued, "restoring", 0, rs.instanceId(), "", str(r, "note"));
      }
    } else if(cmd instanceof final Capture c) {
      final JsonObject req = new JsonObject();
      req.addProperty("type", "capture_pose");
      req.addProperty("session_id", l.sessionId());
      req.addProperty("instance_id", c.instanceId());
      if(c.generation() > 0) {
        req.addProperty("target_generation", c.generation());
        req.addProperty("observed_clip_fingerprint", c.observedClip());
      }
      final JsonObject r = this.request(in, out, req, "pose_capture");
      synchronized(this) {
        if(this.wanted && this.link == l) {
          try {
            if("error".equals(str(r, "type"))) {
              this.errors.incrementAndGet();
              this.listener.onCapture(new CaptureEvent(false, null, str(r, "code"), str(r, "message")));
            } else {
              this.listener.onCapture(new CaptureEvent(true, r.getAsJsonObject("capture"), "", ""));
            }
          } catch(final RuntimeException ignored) { }
        }
      }
    }
  }

  private record Session(String host, int port, String token) { }

  private Session readSession() throws IOException {
    final Path sessionFile = this.resolver.resolve();
    if(!Files.isRegularFile(sessionFile)) {
      throw new SessionException("session_missing", "The game is not running with the live bridge: there is no session file at " + sessionFile + ". Start the development game with the bridge enabled (see Help), or give Studio the session file of the game (Advanced view, or the -LiveSession launch option).", false);
    }
    final JsonObject o;
    try {
      o = JsonParser.parseString(Files.readString(sessionFile)).getAsJsonObject();
    } catch(final RuntimeException e) {
      throw new SessionException("session_invalid", "The live session file is not valid: " + sessionFile.getFileName(), false);
    }
    final String host = o.has("host") ? o.get("host").getAsString() : "";
    final int port = o.has("port") ? o.get("port").getAsInt() : -1;
    final String token = o.has("token") ? o.get("token").getAsString() : "";
    if(!isLoopback(host)) {
      throw new SessionException("not_loopback", "The session file names a host that is not this computer (" + host + "). Studio only connects to the local machine.", true);
    }
    if(port <= 0 || port > 65535 || token.length() < 16) {
      throw new SessionException("session_invalid", "The live session file is incomplete.", false);
    }
    if(o.has("protocol") && o.get("protocol").getAsInt() != PROTOCOL) {
      throw new SessionException("protocol_mismatch", "The game speaks live protocol " + o.get("protocol").getAsInt() + " but this Studio speaks " + PROTOCOL + ". Update the Studio or the game.", true);
    }
    return new Session(host, port, token);
  }

  static boolean isLoopback(final String host) {
    return "127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host) || "::1".equals(host) || "[::1]".equals(host);
  }

  static String friendly(final String code, final String message, final JsonObject err) {
    return switch(code) {
      case "bad_auth" -> "The game refused the connection (wrong session token). The game may have been restarted: press Connect again.";
      case "protocol_mismatch" -> "Incompatible live protocol: the game speaks version " + (err.has("server_protocol") ? err.get("server_protocol").getAsInt() : "?") + ", this Studio speaks " + PROTOCOL + ".";
      case "busy" -> "The game already has the maximum number of connections.";
      case "handshake_required" -> "The game did not receive a handshake in time.";
      default -> "The game reported: " + message;
    };
  }

  private static String str(final JsonObject o, final String k) {
    return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
  }

  private static void write(final OutputStream out, final JsonObject o) throws IOException {
    out.write((o.toString() + "\n").getBytes(StandardCharsets.UTF_8));
    out.flush();
  }

  /** One bounded line as a JSON object, or null at end of stream. A read timeout is an IOException (the game stopped answering). */
  private static JsonObject readJson(final InputStream in, final long deadline) throws IOException {
    final ByteArrayOutputStream bos = new ByteArrayOutputStream(512);
    while(true) {
      if(System.nanoTime() - deadline >= 0) {
        throw new IOException("no answer from the game");
      }
      final int b;
      try {
        b = in.read();
      } catch(final SocketTimeoutException e) {
        throw new IOException("no answer from the game");
      }
      if(b < 0) {
        return bos.size() == 0 ? null : parse(bos.toString(StandardCharsets.UTF_8));
      }
      if(b == '\n') {
        return parse(bos.toString(StandardCharsets.UTF_8));
      }
      if(bos.size() >= MAX_LINE_BYTES) {
        throw new IOException("reply larger than " + MAX_LINE_BYTES + " bytes");
      }
      bos.write(b);
    }
  }

  private static JsonObject parse(final String s) throws IOException {
    try {
      return JsonParser.parseString(s).getAsJsonObject();
    } catch(final RuntimeException e) {
      throw new IOException("unreadable reply");
    }
  }
}
