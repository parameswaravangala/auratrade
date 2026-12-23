package com.auratrade.intelligence;

import com.auratrade.marketdata.LiveQuoteCache;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Informational price snapshot; freshness is not proof of execution-quality coverage. */
final class RealtimeQuoteSnapshot {
  private final LiveQuoteCache cache;
  private final Clock clock;

  RealtimeQuoteSnapshot(LiveQuoteCache cache, Clock clock) {
    this.cache = cache;
    this.clock = clock;
  }

  record Price(
      long instrumentId,
      Double lastPrice,
      Instant marketTime,
      Instant receivedAt,
      String status,
      Double previousClose) {}

  List<Price> read(Set<Long> instruments) {
    Instant now = clock.instant();
    Map<Long, LiveQuoteCache.Quote> quotes =
        cache.quotes(instruments).stream()
            .collect(Collectors.toMap(LiveQuoteCache.Quote::instrumentId, Function.identity()));
    return instruments.stream().sorted().map(id -> price(id, quotes.get(id), now)).toList();
  }

  private static Price price(long id, LiveQuoteCache.Quote quote, Instant now) {
    if (quote == null) {
      return new Price(id, null, null, null, "UNAVAILABLE", null);
    }
    boolean stale =
        quote.stale()
            || quote.eventTime().isAfter(now)
            || quote.receivedAt().isAfter(now)
            || Duration.between(quote.eventTime(), now).compareTo(Duration.ofSeconds(30)) > 0;
    return new Price(
        id,
        quote.lastPrice(),
        quote.eventTime(),
        quote.receivedAt(),
        stale ? "LAST_AVAILABLE" : "RECENT_UNVERIFIED",
        quote.previousClose());
  }
}
