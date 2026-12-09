package com.auratrade.platform.time;

import java.time.Instant;
import java.util.Objects;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Advances only at replay observation boundaries; never extrapolates from wall-clock time. */
@Component
@Profile("simulation")
public final class ReplayMarketClock implements MarketClock {
  private volatile Instant current;

  public synchronized void begin(Instant start) {
    current = Objects.requireNonNull(start);
  }

  public synchronized void advanceTo(Instant next) {
    if (next.isBefore(instant())) {
      throw new IllegalArgumentException("Market time cannot move backward within a replay");
    }
    current = next;
  }

  @Override
  public Instant instant() {
    Instant value = current;
    if (value == null) throw new IllegalStateException("Replay market time is not initialized");
    return value;
  }

  public Instant currentOrNull() {
    return current;
  }
}
