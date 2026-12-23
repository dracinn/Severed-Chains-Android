package legend.game.devbridge;

import com.google.gson.JsonObject;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Phase 11C: bridge-owned pause and stepping of the game, run ONLY on the engine thread.
 *
 * <p><b>What a pause is.</b> The bridge has its own pause at the script engine gates: the script frame (battle scripts, damage events,
 * enemy AI, camera scripts) and every script ticker (including the battle entity ticker that advances the native animation counters and {@code Models.animateModel}) stop, while the script renderers keep running. The HD
 * bodies are drawn by those renderers, so they are drawn every frame while paused from the unchanged counters; a temporary preview submitted while paused is latched at the next draw and shows without advancing
 * anything. Freezing a character's animation counter would NOT be equivalent (scripts, AI and damage would keep running) and is never done.
 *
 * <p><b>What a step is.</b> One call of {@code ScriptManager.tick()}, i.e. one <i>engine tick</i> (one script frame: scripts, tickers and renderers; in battle {@code framesPerTick} is 1, 20 per second): it advances every
 * native animation by one sub-frame, which is half an animation key at the usual interpolation scale (a key is {@code frames_per_key} ticks, reported in the snapshot). It is neither a rendered display frame (the
 * renderer draws many frames per tick while paused) nor one animation key. Residual clocks that are not script-driven keep running while paused (the play-time clock, {@code tickCount}, the battle environment,
 * audio); none of them is battle logic.
 *
 * <p>Only the engine thread changes script control. A queued command may be cancelled. Once execution starts, the waiter must use a snapshot to reconcile a missing result.
 */
public final class GameControl {
  private static final Logger LOGGER = LogManager.getLogger(GameControl.class);
  /** Most ticks one step request may ask for. */
  public static final int MAX_STEP_TICKS = 32;
  /** A paused battle whose HD characters have all been gone for this long is released (target transition). */
  static final long TARGET_LOST_NANOS = 3_000_000_000L;
  /** Longest a network thread waits for the engine thread to execute a command. */
  static final long COMMAND_WAIT_MILLIS = 2000;

  interface Scripts {
    boolean nativePaused();
    void setBridgePaused(boolean paused);
    boolean bridgeStepRan();
  }

  interface Scene {
    /** The current battle's identity, or null outside of battle. */
    Object battle();
  }

  enum Kind { PAUSE, RESUME, STEP }

  private enum State { QUEUED, EXECUTING, COMPLETE, CANCELLED }
  private record BattleObservation(Object battle, long generation) { }

  static final class Command {
    final Kind kind;
    final ControllerLease lease;
    final Object battle;
    final long expectedGeneration;
    final int ticks;
    final long deadline;
    final CompletableFuture<JsonObject> result = new CompletableFuture<>();
    private final AtomicReference<State> state = new AtomicReference<>(State.QUEUED);

    Command(final Kind kind, final ControllerLease lease, final int ticks, final long expectedGeneration) {
      this.kind = kind;
      this.lease = lease;
      this.ticks = ticks;
      this.battle = observedBattle.battle();
      this.expectedGeneration = expectedGeneration;
      this.deadline = BridgeState.now() + TimeUnit.MILLISECONDS.toNanos(COMMAND_WAIT_MILLIS);
    }

    JsonObject cancelOrResolve(final JsonObject reason) {
      if(this.state.compareAndSet(State.QUEUED, State.CANCELLED)) {
        QUEUE.remove(this);
        this.result.complete(reason);
        return reason;
      }
      if(this.state.get() == State.CANCELLED) {
        return this.result.getNow(error("cancelled", "the command was cancelled before execution"));
      }
      return this.result.getNow(error("outcome_unknown", "the game may have started this command; check the next game snapshot before trying again"));
    }

    JsonObject await() {
      try {
        return this.result.get(Math.max(0, this.deadline - BridgeState.now()), TimeUnit.NANOSECONDS);
      } catch(final TimeoutException e) {
        return this.cancelOrResolve(expired());
      } catch(final InterruptedException e) {
        Thread.currentThread().interrupt();
        return this.cancelOrResolve(error("cancelled", "the command was cancelled before execution"));
      } catch(final ExecutionException e) {
        return error("outcome_unknown", "the command outcome could not be determined; check the next game snapshot");
      }
    }
  }

  private static final ConcurrentLinkedQueue<Command> QUEUE = new ConcurrentLinkedQueue<>();
  private static volatile Scripts scripts;
  private static volatile Scene scene;
  private static volatile JsonObject published = idleJson();
  private static volatile BattleObservation observedBattle = new BattleObservation(null, 0);

  // engine thread only
  private static boolean stepping;
  private static ControllerLease owner;
  private static Object ownedBattle;
  private static int stepsPending;
  private static long ticksStepped, sinceMillis;
  private static long lastInstanceNanos;

  private GameControl() { }

  /** Test hook: replaces the engine switches and clears all state. */
  static void resetForTest(final Scripts s, final Scene sc) {
    scripts = s;
    scene = sc;
    for(final Command c : QUEUE) {
      c.cancelOrResolve(error("cancelled", "test ended"));
    }
    stepping = false;
    owner = null;
    ownedBattle = null;
    observedBattle = new BattleObservation(sc == null ? null : sc.battle(), sc == null ? 0 : 1);
    stepsPending = 0;
    ticksStepped = 0;
    sinceMillis = 0;
    lastInstanceNanos = 0;
    published = idleJson();
  }

  private static Scripts scripts() {
    final Scripts s = scripts;
    return s != null ? s : RealEngine.SCRIPTS_SWITCH;
  }

  private static Scene scene() {
    final Scene s = scene;
    return s != null ? s : RealEngine.BATTLE_SCENE;
  }

  /** The real engine switches, resolved only when used (never in unit tests, which inject fakes). */
  private static final class RealEngine {
    static final Scripts SCRIPTS_SWITCH = new Scripts() {
      @Override
      public boolean nativePaused() {
        return legend.core.GameEngine.SCRIPTS.isNativePaused();
      }

      @Override
      public void setBridgePaused(final boolean paused) {
        legend.core.GameEngine.SCRIPTS.setBridgePaused(paused);
      }

      @Override
      public boolean bridgeStepRan() {
        return legend.core.GameEngine.SCRIPTS.bridgeStepRan();
      }
    };
    static final Scene BATTLE_SCENE = () -> legend.game.EngineStates.currentEngineState_8004dd04 instanceof final legend.game.combat.Battle battle ? battle : null;
  }

  // ---- network side ---------------------------------------------------------------------------------------------------------------------------------------

  static Command enqueue(final Kind kind, final ControllerLease lease, final int ticks) {
    return enqueue(kind, lease, ticks, 0);
  }

  static Command enqueue(final Kind kind, final ControllerLease lease, final int ticks, final long expectedGeneration) {
    final Command c = new Command(kind, lease, ticks, expectedGeneration);
    QUEUE.add(c);
    if(!lease.active()) {
      c.cancelOrResolve(inactive());
    }
    return c;
  }

  static void release(final ControllerLease lease) {
    for(final Command c : QUEUE) {
      if(c.lease == lease) {
        c.cancelOrResolve(inactive());
      }
    }
  }

  static Object observedBattle() {
    return observedBattle.battle();
  }

  /** The latest published game control state (any thread). */
  public static JsonObject json() {
    return published.deepCopy();
  }

  // ---- engine thread --------------------------------------------------------------------------------------------------------------------------------------

  /** Start of a frame, before the script engine runs: executes queued commands, enforces the lifecycle rules, and turns one pending step into a single un-paused tick. */
  public static boolean beforeScripts(final long nowNanos) {
    observeBattle();
    enforceOwnership(nowNanos);
    Command c;
    while((c = QUEUE.poll()) != null) {
      if(BridgeState.now() - c.deadline >= 0) {
        c.cancelOrResolve(expired());
        continue;
      }
      if(!c.lease.active()) {
        c.cancelOrResolve(inactive());
        continue;
      }
      if(!c.state.compareAndSet(State.QUEUED, State.EXECUTING)) {
        continue;
      }
      JsonObject result;
      try {
        // The CAS arbitrates cancellation. Check prerequisites again before making any change.
        if(!c.lease.active()) {
          result = inactive();
        } else if(BridgeState.now() - c.deadline >= 0) {
          result = expired();
        } else if(observedBattle.battle() == null) {
          result = error("not_in_battle", "game control is supported in a battle only");
        } else if(c.battle != observedBattle.battle() || scene().battle() != observedBattle.battle()
          || c.expectedGeneration != 0 && c.expectedGeneration != observedBattle.generation()) {
          result = error("scene_changed", "the battle changed before the command could run");
        } else {
          enforceOwnership(nowNanos);
          result = execute(c);
        }
      } catch(final RuntimeException e) {
        LOGGER.warn("Live game control command failed", e);
        result = error("outcome_unknown", "the game encountered an error during the command; check the next game snapshot");
      }
      c.result.complete(result);
      c.state.set(State.COMPLETE);
    }
    enforceOwnership(nowNanos);
    if(scripts().nativePaused()) {
      stepsPending = 0;
    }
    stepping = owner != null && stepsPending > 0;
    publish();
    return stepping;
  }

  /** End of the script engine call: report only steps that actually ran. */
  public static void afterScripts() {
    if(stepping && scripts().bridgeStepRan()) {
      stepsPending--;
      ticksStepped++;
    }
    stepping = false;
    if(scripts().nativePaused()) {
      stepsPending = 0;
    }
    observeBattle();
    enforceOwnership(BridgeState.now());
    publish();
  }

  private static void observeBattle() {
    final Object battle = scene().battle();
    if(observedBattle.battle() != battle) {
      observedBattle = new BattleObservation(battle, observedBattle.generation() + 1);
    }
  }

  private static void enforceOwnership(final long nowNanos) {
    if(owner == null) {
      return;
    }
    if(!owner.active()) {
      drop("controller ended");
    } else if(ownedBattle != scene().battle()) {
      drop("scene changed");
    } else if(!BridgeState.liveBattle(nowNanos).isEmpty()) {
      lastInstanceNanos = nowNanos;
    } else if(nowNanos - lastInstanceNanos > TARGET_LOST_NANOS) {
      drop("target lost");
    }
  }

  private static JsonObject execute(final Command c) {
    final Scripts s = scripts();
    switch(c.kind) {
      case PAUSE -> {
        if(owner != null) {
          return owner == c.lease ? ok("pause", "already paused by this Studio") : inactive();
        }
        if(s.nativePaused()) {
          return error("paused_elsewhere", "the game is already paused by something else (a transition or another tool); the bridge does not take that over");
        }
        owner = c.lease;
        ownedBattle = c.battle;
        s.setBridgePaused(true);
        stepsPending = 0;
        sinceMillis = System.currentTimeMillis();
        lastInstanceNanos = BridgeState.now();
        LOGGER.info("Live control: game paused by {}", c.lease.owner());
        return ok("pause", "game paused: battle scripts, damage, AI, camera and animations are frozen; the screen still draws");
      }
      case RESUME -> {
        if(owner != c.lease) {
          return error("not_owned", s.nativePaused() ? "the game is paused by another owner" : "this Studio holds no pause");
        }
        drop("resume requested");
        return ok("resume", s.nativePaused() ? "Studio released its pause; the game's pause is still active" : "game resumed");
      }
      case STEP -> {
        if(owner != c.lease) {
          return error("not_paused", "pause the game first (stepping works only while this Studio holds the pause)");
        }
        if(c.ticks < 1 || c.ticks > MAX_STEP_TICKS) {
          return error("bad_request", "ticks must be 1 to " + MAX_STEP_TICKS);
        }
        if(s.nativePaused()) {
          return error("paused_elsewhere", "the game's pause prevents stepping");
        }
        if(stepsPending + c.ticks > MAX_STEP_TICKS) {
          return error("engine_busy", "too many steps are already pending");
        }
        stepsPending += c.ticks;
        return ok("step", c.ticks + " engine tick(s) queued; see the snapshot for ticks actually run");
      }
    }
    return error("bad_request", "unknown command");
  }

  private static void drop(final String why) {
    scripts().setBridgePaused(false);
    LOGGER.info("Live control: bridge pause released ({}); {} tick(s) were stepped", why, ticksStepped);
    stepping = false;
    stepsPending = 0;
    owner = null;
    ownedBattle = null;
    lastInstanceNanos = 0;
  }

  private static void publish() {
    final JsonObject o = new JsonObject();
    final boolean nativePaused = scripts().nativePaused();
    o.addProperty("paused", nativePaused || owner != null);
    o.addProperty("paused_by", nativePaused ? "game" : owner != null ? "bridge" : "none");
    o.addProperty("owner", owner == null ? "" : owner.owner());
    o.addProperty("ticks_stepped", ticksStepped);
    o.addProperty("steps_pending", stepsPending);
    o.addProperty("paused_since_ms", owner != null ? sinceMillis : 0);
    o.addProperty("battle_generation", observedBattle.generation());
    o.addProperty("step_unit", "engine tick: one script frame (scripts, tickers, renderers); advances animations by one sub-frame, a key is frames_per_key ticks");
    published = o;
  }

  private static JsonObject idleJson() {
    final JsonObject o = new JsonObject();
    o.addProperty("paused", false);
    o.addProperty("paused_by", "none");
    o.addProperty("owner", "");
    o.addProperty("ticks_stepped", 0);
    o.addProperty("steps_pending", 0);
    o.addProperty("paused_since_ms", 0);
    o.addProperty("step_unit", "engine tick: one script frame (scripts, tickers, renderers); advances animations by one sub-frame, a key is frames_per_key ticks");
    return o;
  }

  private static JsonObject ok(final String action, final String note) {
    final JsonObject r = new JsonObject();
    r.addProperty("type", "game_control_result");
    r.addProperty("action", action);
    r.addProperty("note", note);
    publish();
    r.add("game", published.deepCopy());
    return r;
  }

  private static JsonObject error(final String code, final String message) {
    return BridgeProtocol.error(code, message, null);
  }

  private static JsonObject expired() {
    return error("engine_busy", "the command expired before execution; it did not change the game");
  }

  private static JsonObject inactive() {
    return error(BridgeProtocol.ERR_NOT_CONTROLLER, "the controller ended before execution");
  }
}
