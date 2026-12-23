package legend.game.devbridge;

import java.util.function.LongSupplier;

/** One controller grant. A release and re-claim on the same socket creates a different lease. */
public final class ControllerLease {
  private final String owner;
  private final LongSupplier clock;
  private final long durationNanos;
  private long renewedAt;
  private boolean revoked;

  ControllerLease(final String owner, final LongSupplier clock, final long durationNanos) {
    this.owner = owner;
    this.clock = clock;
    this.durationNanos = durationNanos;
    this.renewedAt = clock.getAsLong();
  }

  public String owner() {
    return this.owner;
  }

  synchronized boolean active() {
    return !this.revoked && this.clock.getAsLong() - this.renewedAt < this.durationNanos;
  }

  synchronized boolean renew() {
    if(!this.active()) {
      return false;
    }
    this.renewedAt = this.clock.getAsLong();
    return true;
  }

  synchronized void revoke() {
    this.revoked = true;
  }
}
