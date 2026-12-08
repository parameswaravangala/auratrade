package com.auratrade.intelligence;

import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.IntradayResearchPlan;
import com.auratrade.marketdata.IntradaySignal;
import com.auratrade.marketdata.IntradaySignalEngine;
import com.auratrade.marketdata.LiveCandleUpdate;
import com.auratrade.platform.time.MarketZones;
import com.auratrade.strategy.IntradayDescriptors;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Deterministic research evaluation from complete session-to-window candle evidence. */
final class IntradayWindowEvaluator {
  record Outcome(
      String strategyId,
      String version,
      String status,
      String explanation,
      IntradaySignal signal,
      IntradayResearchPlan plan) {}

  static List<Outcome> evaluate(
      long instrumentId, Instant windowStart, List<LiveCandleUpdate> history) {
    var date = windowStart.atZone(MarketZones.IST).toLocalDate();
    Instant open = date.atTime(9, 15).atZone(MarketZones.IST).toInstant();
    if (!complete(instrumentId, open, windowStart, history)) {
      return IntradayDescriptors.all().stream()
          .map(d ->
              new Outcome(
                  d.id(), d.version(), "NOT_EVALUATED", "Incomplete session evidence", null, null))
          .toList();
    }
    List<IntradaySignal> signals = new ArrayList<>();
    var detector =
        new IntradaySignalEngine(event -> {
          if (event instanceof IntradaySignal signal) signals.add(signal);
        });
    history.forEach(detector::onCandle);
    LiveCandleUpdate latest = history.getLast();
    return List.of(
        outcome(
            IntradayDescriptors.OPENING_RANGE_BREAKOUT,
            IntradaySignal.Type.OPENING_RANGE_BREAKOUT,
            signals,
            latest),
        outcome(
            IntradayDescriptors.VWAP_RECLAIM,
            IntradaySignal.Type.VWAP_RECLAIM,
            signals,
            latest));
  }

  private static Outcome outcome(
      IntradayDescriptors.Planned descriptor,
      IntradaySignal.Type type,
      List<IntradaySignal> signals,
      LiveCandleUpdate latest) {
    Optional<IntradaySignal> current =
        signals.stream()
            .filter(s -> s.type() == type && s.candleTime().equals(latest.candle().ts()))
            .findFirst();
    if (current.isEmpty()) {
      return new Outcome(
          descriptor.id(), descriptor.version(), "FAILED", "No new setup at window", null, null);
    }
    var signal = current.orElseThrow();
    var plan = IntradayResearchPlan.evaluate(signal, latest);
    return new Outcome(
        descriptor.id(),
        descriptor.version(),
        plan.isPresent() ? "PASSED" : "FAILED",
        plan.isPresent() ? signal.rationale() : "Research plan risk or entry policy rejected setup",
        signal,
        plan.orElse(null));
  }

  private static boolean complete(
      long instrumentId, Instant open, Instant windowStart, List<LiveCandleUpdate> history) {
    if (instrumentId <= 0
        || windowStart.isBefore(open)
        || !windowStart.isBefore(open.plusSeconds(375 * 60L))
        || history.isEmpty()
        || history.size() > 375
        || !windowStart.equals(open.plusSeconds((history.size() - 1L) * 60))) {
      return false;
    }
    for (int i = 0; i < history.size(); i++) {
      var update = history.get(i);
      var bar = update.candle();
      if (update.instrumentId() != instrumentId
          || update.interval() != Interval.MINUTE_1
          || !update.completed()
          || !update.volumeComplete()
          || !bar.ts().equals(open.plusSeconds(i * 60L))
          || bar.volume() < 0
          || bar.low().signum() <= 0
          || bar.high().compareTo(bar.open().max(bar.close())) < 0
          || bar.low().compareTo(bar.open().min(bar.close())) > 0) {
        return false;
      }
    }
    return true;
  }

  private IntradayWindowEvaluator() {}
}
