package com.auratrade.overview;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Holds one computed result and serves it while it is younger than {@code reuseFor}. After that the
 * old result is still served while a single background refresh runs; only the very first request
 * (before {@link #warmUp()} finishes) waits. A failed refresh keeps the old result.
 */
final class RefreshingCache<T> {

  private static final Logger log = LoggerFactory.getLogger(RefreshingCache.class);

  private final String name;
  private final Clock clock;
  private final Duration reuseFor;
  private final Supplier<T> compute;
  private final Function<T, Instant> computedAt;
  private final AtomicReference<T> last = new AtomicReference<>();
  private final AtomicBoolean refreshing = new AtomicBoolean();

  RefreshingCache(
      String name,
      Clock clock,
      Duration reuseFor,
      Supplier<T> compute,
      Function<T, Instant> computedAt) {
    this.name = name;
    this.clock = clock;
    this.reuseFor = reuseFor;
    this.compute = compute;
    this.computedAt = computedAt;
  }

  T get() {
    T cached = last.get();
    if (cached == null) {
      return refresh();
    }
    if (!clock.instant().isBefore(computedAt.apply(cached).plus(reuseFor))) {
      refreshInBackground();
    }
    return cached;
  }

  /**
   * The cached result without waiting: empty (and a background computation started) when nothing
   * has been computed yet; an old result also starts a refresh, as in {@link #get()}.
   */
  java.util.Optional<T> peek() {
    T cached = last.get();
    if (cached == null || !clock.instant().isBefore(computedAt.apply(cached).plus(reuseFor))) {
      refreshInBackground();
    }
    return java.util.Optional.ofNullable(cached);
  }

  /** Computes once in the background, for example at startup. */
  void warmUp() {
    refreshInBackground();
  }

  private void refreshInBackground() {
    if (refreshing.compareAndSet(false, true)) {
      Thread.ofVirtual()
          .name(name + "-refresh")
          .start(() -> {
            try {
              refresh();
            } catch (RuntimeException e) {
              log.warn("{} refresh failed: {}", name, e.getMessage());
            } finally {
              refreshing.set(false);
            }
          });
    }
  }

  private T refresh() {
    T fresh = compute.get();
    last.set(fresh);
    return fresh;
  }
}
