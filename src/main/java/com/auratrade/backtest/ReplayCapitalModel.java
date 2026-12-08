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
      BigDecimal bookDrawdownPct) {}

  private record Position(long instrument, long quantity, BigDecimal value, BigDecimal buyCost) {}

  private ReplayCapitalModel() {}

  public static Result calculate(Settings settings, List<Event> events) {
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
    for (var event : ordered) {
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
        pnl = pnl.add(value.subtract(position.value()).subtract(position.buyCost()).subtract(fee));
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
        uncertain.isEmpty() ? drawdown.setScale(4, RoundingMode.HALF_UP) : null);
  }

  private static BigDecimal fee(Settings settings, BigDecimal value) {
    return value
        .multiply(BigDecimal.valueOf(settings.costBps()))
        .movePointLeft(4)
        .setScale(2, RoundingMode.HALF_UP);
  }
}
