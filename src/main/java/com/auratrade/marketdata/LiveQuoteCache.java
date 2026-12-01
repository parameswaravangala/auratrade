package com.auratrade.marketdata;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Bounded-by-subscription latest-tick cache for read-only consumers such as the paper portfolio.
 * It is deliberately separate from the durable candle pipeline: every tick is not persisted here.
 */
@Component
public final class LiveQuoteCache {
  private static final Duration STALE_AFTER = Duration.ofSeconds(30);

  private final Clock clock;
  private final Map<Long, LiveMarketTick> latest = new ConcurrentHashMap<>();

  public LiveQuoteCache(Clock clock) {
    this.clock = clock;
  }

  @EventListener
  public void onTick(LiveMarketTick tick) {
    latest.compute(tick.instrumentId(), (id, previous) ->
        previous == null || !tick.receivedAt().isBefore(previous.receivedAt()) ? tick : previous);
  }

  /** Returns only requested instruments; callers cannot enumerate the entire cache. */
  public List<Quote> quotes(Collection<Long> instrumentIds) {
    Instant now = clock.instant();
    return instrumentIds.stream()
        .filter(id -> id != null && id > 0)
        .distinct()
        .map(latest::get)
        .filter(tick -> tick != null)
        .map(tick -> {
          long age = Math.max(0, Duration.between(tick.receivedAt(), now).toMillis());
          return new Quote(
              tick.instrumentId(),
              tick.lastPrice(),
              tick.eventTime(),
              tick.providerTime(),
              tick.receivedAt(),
              age,
              age > STALE_AFTER.toMillis(),
              tick.cumulativeVolume());
        })
        .sorted(Comparator.comparingLong(Quote::instrumentId))
        .toList();
  }

  public record Quote(
      long instrumentId,
      double lastPrice,
      Instant eventTime,
      Instant providerTime,
      Instant receivedAt,
      long ageMs,
      boolean stale,
      Long cumulativeVolume) {}
}
