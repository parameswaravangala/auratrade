package com.auratrade.intelligence;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Combine cached observations with explicitly labelled historical closes for display only. */
final class RealtimeDisplayPrices {
  private final RealtimeQuoteSnapshot live;
  private final RealtimeHistoricalPrices history;
  private final Clock clock;
  private final String source;

  RealtimeDisplayPrices(
      RealtimeQuoteSnapshot live, RealtimeHistoricalPrices history, Clock clock, String source) {
    this.live = live;
    this.history = history;
    this.clock = clock;
    this.source = source;
  }

  record Price(
      long instrumentId,
      Double price,
      Instant marketTime,
      Instant receivedAt,
      Instant barStart,
      String source,
      String status,
      Double previousClose) {}

  List<Price> read(Set<Long> ids) {
    if (ids.size() > 500 || ids.stream().anyMatch(id -> id == null || id <= 0)) {
      throw new IllegalArgumentException("invalid price request");
    }
    Instant now = clock.instant();
    var snapshot = live.read(ids);
    Set<Long> missing =
        snapshot.stream()
            .filter(p ->
                p.lastPrice() == null || p.marketTime().isAfter(now) || p.receivedAt().isAfter(now))
            .map(RealtimeQuoteSnapshot.Price::instrumentId)
            .collect(Collectors.toSet());
    Map<Long, RealtimeHistoricalPrices.Close> fallback =
        history.read(missing, source, now).stream()
            .collect(
                Collectors.toMap(
                    RealtimeHistoricalPrices.Close::instrumentId, Function.identity()));
    return snapshot.stream().map(p -> select(p, missing, fallback)).toList();
  }

  private static Price select(
      RealtimeQuoteSnapshot.Price p,
      Set<Long> missing,
      Map<Long, RealtimeHistoricalPrices.Close> fallback) {
    if (!missing.contains(p.instrumentId())) {
      return new Price(
          p.instrumentId(),
          p.lastPrice(),
          p.marketTime(),
          p.receivedAt(),
          null,
          null,
          p.status(),
          p.previousClose());
    }
    var close = fallback.get(p.instrumentId());
    if (close == null) {
      return new Price(p.instrumentId(), null, null, null, null, null, "UNAVAILABLE", null);
    }
    return new Price(
        p.instrumentId(),
        close.price(),
        null,
        null,
        close.barStart(),
        close.source(),
        "DAILY_CLOSE",
        null);
  }
}
