package legend.game.android;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

import java.util.Arrays;
import java.util.Objects;
import java.util.function.Supplier;

/** One mailbox per attached panel. The game thread never waits for a UI frame. */
public final class PartyFeed implements View.OnAttachStateChangeListener, Runnable {
  public record State(PartyDashboard.Member[] party, PartyDashboard.Enemy[] enemies,
                      PartyDashboard.Info info, PartyDashboard.MapData map) {}

  private static volatile PartyFeed active;
  private static final PartyDashboard.Turn[] NO_TURNS = {};
  private static final PartyDashboard.Enemy[] NO_ENEMIES = {};
  private final Handler ui = new Handler(Looper.getMainLooper());
  private final PartyDashboard view;
  private volatile PartyDashboard.Snapshot latest;
  record Use(PartyDashboard.Snapshot snapshot, String item, String target) {}
  private final java.util.concurrent.atomic.AtomicReference<Use> pending = new java.util.concurrent.atomic.AtomicReference<>();

  static boolean requestUse(final PartyDashboard view, final Use use) {
    final PartyFeed feed = active;
    return feed != null && feed.view == view && feed.pending.compareAndSet(null, use);
  }

  static void processUse(final Object session, final java.util.function.Function<Use, String> apply) {
    final PartyFeed feed = active;
    if(feed == null) return;
    final Use use = feed.pending.getAndSet(null);
    if(use == null) return;
    String result = "Items unavailable during transitions";
    if(!feed.cached && session != null && session == feed.session && use.snapshot() == feed.latest && feed.view.inventoryOpen()) {
      try {
        result = apply.apply(use);
        feed.nextSample = 0;
      } catch(final RuntimeException ex) {
        Log.w("SC-Party", "Item use failed", ex);
        result = "Item use failed";
      }
    }
    final String message = result;
    feed.ui.post(() -> {
      if(active == feed) feed.view.itemResult(message);
    });
  }
  // Accessed only by the game thread.
  private PartyDashboard.Member[] previous;
  private PartyDashboard.Enemy[] previousEnemies = NO_ENEMIES;
  private PartyDashboard.Info previousInfo;
  private PartyDashboard.MapData previousMap;
  private PartyDashboard.Turn[] icons = NO_TURNS;
  private PartyDashboard.Turn[] builtIn = NO_TURNS;
  private PartyDashboard.Turn[] previousTurns = NO_TURNS;
  private Object session;
  private long validUntil;
  private boolean cached;
  private long nextSample;
  private int lastScene;
  private boolean failed;
  private boolean turnsReady;
  private boolean usingIcons;

  public PartyFeed(final PartyDashboard view) {
    this.view = view;
  }

  @Override public void onViewAttachedToWindow(final View view) {
    DashboardPrefs.load(view.getContext());
    active = this;
  }

  @Override public void onViewDetachedFromWindow(final View view) {
    if(active == this) active = null;
    this.ui.removeCallbacks(this);
  }

  static boolean inventoryOpen() {
    final PartyFeed feed = active;
    return feed != null && feed.view.inventoryOpen();
  }

  static boolean mapOpen() {
    final PartyFeed feed = active;
    return feed != null && feed.view.mapOpen();
  }

  static int comparisonSlot(final String id) {
    final PartyFeed feed = active;
    return feed == null ? -1 : feed.view.comparisonSlot(id);
  }

  public static boolean connected() {
    return active != null;
  }

  /** Game thread. Suppresses upper-screen turn order only when routed to Lower Only and drawn. */
  public static boolean showingTurns() {
    if(DashboardPrefs.turnRoute() != DashboardPrefs.TURN_LOWER) return false;
    final PartyFeed feed = active;
    if(feed == null || feed.cached || feed.view.coversParty() || feed.previousTurns.length == 0 || feed.latest == null) return false;
    if(feed.view.hasDrawn(feed.latest)) feed.turnsReady = true;
    return feed.turnsReady;
  }

  /** Game thread. Suppresses the upper-screen bottom battle status bar once the lower panel is showing party stats. */
  public static boolean hidingBattleHud() {
    if(!DashboardPrefs.hideUpperBattleHud()) return false;
    final PartyFeed feed = active;
    return feed != null && !feed.cached && feed.latest != null && feed.view.isShowingPartyStats(feed.latest);
  }

  /** A covered lower panel falls back to one forecast, preferring icons. */
  public static boolean hideTextTurns() {
    final PartyFeed feed = active;
    return showingTurns() || feed != null && feed.view.coversParty() && feed.usingIcons;
  }

  static void iconTurns(final PartyDashboard.Turn[] turns) {
    final PartyFeed feed = active;
    if(feed != null) feed.icons = turns;
  }

  static void builtInTurns(final PartyDashboard.Turn[] turns) {
    final PartyFeed feed = active;
    if(feed != null) feed.builtIn = turns;
  }

  /** Scene zero means loading, title or otherwise outside gameplay. */
  public static void tick(final Object session, final int scene, final Supplier<State> read) {
    final PartyFeed feed = active;
    if(feed == null) return;
    final long now = System.nanoTime();
    if(feed.session != session) {
      feed.session = session;
      feed.validUntil = 0;
      feed.cached = false;
      feed.lastScene = -1;
      feed.publish(null, NO_ENEMIES, null, null, NO_TURNS);
    }
    final boolean allowLowerTurns = DashboardPrefs.turnRoute() != DashboardPrefs.TURN_UPPER;
    // A frame with no mod draw clears the strip, even between party samples.
    // Resolve after both render listeners have run, independent of registration order.
    final boolean icons = scene == 3 && allowLowerTurns && feed.icons.length != 0;
    final PartyDashboard.Turn[] turns = scene != 3 || !allowLowerTurns
      ? NO_TURNS : (icons ? feed.icons : feed.builtIn);
    feed.icons = NO_TURNS;
    feed.builtIn = NO_TURNS;
    if(feed.usingIcons != icons) {
      feed.usingIcons = icons;
      feed.turnsReady = false;
    }
    if(scene == 0) {
      feed.lastScene = 0;
      feed.bridge(now);
      return;
    }
    if(scene == feed.lastScene && now - feed.nextSample < 0) {
      if(feed.cached || feed.previous == null) {
        feed.bridge(now);
        return;
      }
      feed.publish(feed.previous, feed.previousEnemies, feed.previousInfo, feed.previousMap, turns);
      return;
    }
    feed.lastScene = scene;
    feed.nextSample = now + 100_000_000L;
    try {
      final State state = read.get();
      if(state == null || state.party() == null || state.party().length == 0) {
        feed.bridge(now);
        return;
      }
      feed.cached = false;
      feed.validUntil = now + 5_000_000_000L;
      feed.publish(state.party(), state.enemies() == null ? NO_ENEMIES : state.enemies(),
        state.info(), state.map(), turns);
      feed.failed = false;
    } catch(final RuntimeException ex) {
      // An incomplete modded character must not interrupt the game loop.
      if(!feed.failed) Log.w("SC-Party", "Party data unavailable", ex);
      feed.failed = true;
      feed.bridge(now);
    }
  }

  // Reuse only the same session's last good party. Never extend the deadline
  // on a miss or let a cached frame suppress the game's live battle HUD.
  private void bridge(final long now) {
    if(this.previous == null || now - this.validUntil >= 0) {
      this.cached = false;
      this.publish(null, NO_ENEMIES, null, null, NO_TURNS);
    } else if(!this.cached) {
      this.cached = true;
      final PartyDashboard.Member[] cards = this.previous.clone();
      for(int i = 0; i < cards.length; i++) cards[i] = cards[i].inactive();
      this.publish(cards, NO_ENEMIES, this.previousInfo, this.previousMap, NO_TURNS);
    }
  }

  private void publish(final PartyDashboard.Member[] party, final PartyDashboard.Enemy[] enemies,
                       final PartyDashboard.Info info, final PartyDashboard.MapData map,
                       final PartyDashboard.Turn[] turns) {
    if(party == null || turns.length == 0) this.turnsReady = false;
    if(Arrays.equals(this.previous, party)
      && Arrays.equals(this.previousEnemies, enemies)
      && Objects.equals(this.previousInfo, info)
      && Objects.equals(this.previousMap, map)
      && Arrays.equals(this.previousTurns, turns)) return;
    this.previous = party;
    this.previousEnemies = enemies;
    this.previousInfo = info;
    this.previousMap = map;
    this.previousTurns = turns;
    this.latest = party == null ? null : new PartyDashboard.Snapshot(party, turns, enemies, info, map, false);
    this.ui.removeCallbacks(this);
    this.ui.post(this);
  }

  @Override public void run() {
    if(active == this) this.view.bind(this.latest);
  }
}
