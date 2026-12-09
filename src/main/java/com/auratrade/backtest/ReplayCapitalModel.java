package com.auratrade.backtest;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Deterministic chronological accounting for modeled replay outcomes, not broker execution. */
public final class ReplayCapitalModel {
  private static final MathContext MC = MathContext.DECIMAL128;

  public record Settings(
      BigDecimal capital,
      BigDecimal riskFraction,
      BigDecimal positionFraction,
      int maxPositions,
      int costBps) {
    public Settings {
      if (capital.signum() <= 0
          || capital.compareTo(new BigDecimal("1000000000")) > 0
          || riskFraction.signum() <= 0
          || riskFraction.compareTo(BigDecimal.ONE) > 0
          || positionFraction.signum() <= 0
          || positionFraction.compareTo(BigDecimal.ONE) > 0
          || maxPositions < 1
          || maxPositions > 500
          || costBps < 0
          || costBps > 1000) {
        throw new IllegalArgumentException("Invalid portfolio assumptions");
      }
    }
  }

  public record Event(
      long recommendationId,
      long instrumentId,
      Instant at,
      boolean entry,
      BigDecimal price,
      BigDecimal stop,
      int rank,
      BigDecimal score) {}

  public record Mark(long instrumentId, Instant at, BigDecimal price) {}

  public record EquityPoint(Instant at, BigDecimal equity) {}

  public record Result(
      int admitted,
      int rejected,
      int closed,
      int open,
      int ambiguous,
      BigDecimal cash,
      BigDecimal reservedEntryValue,
      BigDecimal realizedNetPnl,
      BigDecimal costs,
      BigDecimal bookEquity,
      BigDecimal bookDrawdownPct,
      BigDecimal marketValue,
      BigDecimal unrealizedGrossPnl,
      BigDecimal marketEquity,
      BigDecimal marketDrawdownPct,
      List<EquityPoint> equityCurve) {}

  private record Position(long instrument, long quantity, BigDecimal value, BigDecimal buyCost) {}

  private ReplayCapitalModel() {}

  public static Result calculate(Settings settings, List<Event> events) {
    return calculate(settings, events, List.of(), List.of());
  }

  public static Result calculate(
      Settings settings, List<Event> events, List<Mark> marks, List<Instant> boundaries) {
    BigDecimal cash = settings.capital();
    BigDecimal reserved = BigDecimal.ZERO;
    BigDecimal pnl = BigDecimal.ZERO;
    BigDecimal costs = BigDecimal.ZERO;
    BigDecimal peak = cash;
    BigDecimal drawdown = BigDecimal.ZERO;
    int admitted = 0;
    int rejected = 0;
    int closed = 0;
    Map<Long, Position> positions = new HashMap<>();
    Set<Long> instruments = new HashSet<>();
    Set<Long> uncertain = new HashSet<>();
    var ordered =
        events.stream()
            .sorted(
                Comparator.comparing(Event::at)
                    .thenComparing(Event::entry)
                    .thenComparing(Event::score, Comparator.reverseOrder())
                    .thenComparingInt(Event::rank)
                    .thenComparingLong(Event::recommendationId))
            .toList();
    Map<Instant, List<Event>> byTime = new HashMap<>();
    for (var event : ordered) {
      byTime.computeIfAbsent(event.at(), ignored -> new java.util.ArrayList<>()).add(event);
    }
    Map<Instant, Map<Long, BigDecimal>> prices = new HashMap<>();
    for (var mark : marks) {
      if (mark.price() != null && mark.price().signum() > 0) {
        prices
            .computeIfAbsent(mark.at(), ignored -> new HashMap<>())
            .put(mark.instrumentId(), mark.price());
      }
    }
    var timeline = new java.util.TreeSet<>(boundaries);
    timeline.addAll(byTime.keySet());
    var curve = new java.util.ArrayList<EquityPoint>();
    BigDecimal marketPeak = settings.capital();
    BigDecimal marketDrawdown = BigDecimal.ZERO;
    BigDecimal marketValue = null;
    BigDecimal marketEquity = null;
    boolean completeCurve = true;
    for (Instant at : timeline) {
      for (var event : byTime.getOrDefault(at, List.of())) {
        if (event.entry()) {
          if (positions.size() >= settings.maxPositions()
              || instruments.contains(event.instrumentId())
              || !uncertain.isEmpty()) {
            rejected++;
            continue;
          }
          long qty =
              PositionSizing.wholeShares(
                  event.price().subtract(event.stop()),
                  event.price(),
                  cash.add(reserved),
                  cash,
                  settings.riskFraction(),
                  settings.positionFraction(),
                  value -> fee(settings, value),
                  MC);
          if (qty == 0) {
            rejected++;
            continue;
          }
          BigDecimal value = event.price().multiply(BigDecimal.valueOf(qty));
          BigDecimal fee = fee(settings, value);
          cash = cash.subtract(value).subtract(fee);
          reserved = reserved.add(value);
          costs = costs.add(fee);
          positions.put(
              event.recommendationId(), new Position(event.instrumentId(), qty, value, fee));
          instruments.add(event.instrumentId());
          admitted++;
        } else {
          Position position = positions.get(event.recommendationId());
          if (position == null) continue;
          if (event.price() == null) {
            uncertain.add(event.recommendationId());
            continue;
          }
          BigDecimal value = event.price().multiply(BigDecimal.valueOf(position.quantity()));
          BigDecimal fee = fee(settings, value);
          cash = cash.add(value).subtract(fee);
          reserved = reserved.subtract(position.value());
          costs = costs.add(fee);
          pnl =
              pnl.add(value.subtract(position.value()).subtract(position.buyCost()).subtract(fee));
          positions.remove(event.recommendationId());
          instruments.remove(position.instrument());
          closed++;
        }
        BigDecimal book = cash.add(reserved);
        peak = peak.max(book);
        if (peak.signum() > 0) {
          drawdown =
              drawdown.max(peak.subtract(book).multiply(BigDecimal.valueOf(100)).divide(peak, MC));
        }
      }
      marketValue = uncertain.isEmpty() ? BigDecimal.ZERO : null;
      var current = prices.getOrDefault(at, Map.of());
      if (marketValue != null) {
        for (var position : positions.values()) {
          BigDecimal price = current.get(position.instrument());
          if (price == null) {
            marketValue = null;
            break;
          }
          marketValue = marketValue.add(price.multiply(BigDecimal.valueOf(position.quantity())));
        }
      }
      marketEquity = marketValue == null ? null : cash.add(marketValue);
      curve.add(new EquityPoint(at, marketEquity));
      if (marketEquity == null) {
        completeCurve = false;
      } else {
        marketPeak = marketPeak.max(marketEquity);
        marketDrawdown =
            marketDrawdown.max(
                marketPeak
                    .subtract(marketEquity)
                    .multiply(BigDecimal.valueOf(100))
                    .divide(marketPeak, MC));
      }
    }
    return new Result(
        admitted,
        rejected,
        closed,
        positions.size() - uncertain.size(),
        uncertain.size(),
        cash,
        reserved,
        pnl,
        costs,
        uncertain.isEmpty() ? cash.add(reserved) : null,
        uncertain.isEmpty() ? drawdown.setScale(4, RoundingMode.HALF_UP) : null,
        marketValue,
        marketValue == null ? null : marketValue.subtract(reserved),
        marketEquity,
        completeCurve && !curve.isEmpty() ? marketDrawdown.setScale(4, RoundingMode.HALF_UP) : null,
        List.copyOf(curve));
  }

  private static BigDecimal fee(Settings settings, BigDecimal value) {
    return value
        .multiply(BigDecimal.valueOf(settings.costBps()))
        .movePointLeft(4)
        .setScale(2, RoundingMode.HALF_UP);
  }
}
