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
import java.util.Optional;
import java.util.Set;

/** Deterministic chronological accounting for modeled replay outcomes, not broker execution. */
public final class ReplayCapitalModel {
  public static final String EXECUTION_POLICY = "BPS_AND_BAR_VOLUME_V1";

  private static final MathContext MC = MathContext.DECIMAL128;

  public record ExecutionAssumptions(
      int costBps, int slippageBps, int spreadBps, BigDecimal participationFraction) {
    public ExecutionAssumptions {
      if (costBps < 0
          || costBps > 1000
          || slippageBps < 0
          || slippageBps > 1000
          || spreadBps < 0
          || spreadBps > 1000
          || participationFraction.signum() <= 0
          || participationFraction.compareTo(BigDecimal.ONE) > 0) {
        throw new IllegalArgumentException("Invalid execution assumptions");
      }
    }
  }

  public record Settings(
      BigDecimal capital,
      BigDecimal riskFraction,
      BigDecimal positionFraction,
      int maxPositions,
      int costBps,
      int slippageBps,
      int spreadBps,
      BigDecimal participationFraction) {
    public Settings {
      if (capital.signum() <= 0
          || capital.compareTo(new BigDecimal("1000000000")) > 0
          || riskFraction.signum() <= 0
          || riskFraction.compareTo(BigDecimal.ONE) > 0
          || positionFraction.signum() <= 0
          || positionFraction.compareTo(BigDecimal.ONE) > 0
          || maxPositions < 1
          || maxPositions > 500) {
        throw new IllegalArgumentException("Invalid portfolio assumptions");
      }
      new ExecutionAssumptions(costBps, slippageBps, spreadBps, participationFraction);
    }

    ExecutionAssumptions execution() {
      return new ExecutionAssumptions(costBps, slippageBps, spreadBps, participationFraction);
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
      BigDecimal score,
      BigDecimal entryCap,
      Long tradedVolume,
      BigDecimal exitFraction) {
    public Event(
        long recommendationId,
        long instrumentId,
        Instant at,
        boolean entry,
        BigDecimal price,
        BigDecimal stop,
        int rank,
        BigDecimal score,
        BigDecimal entryCap,
        Long tradedVolume) {
      this(
          recommendationId,
          instrumentId,
          at,
          entry,
          price,
          stop,
          rank,
          score,
          entryCap,
          tradedVolume,
          null);
    }
  }

  /**
   * Shares already matched in one instrument's minute; exits and re-entries draw on the same bar.
   */
  private record VolumeKey(long instrumentId, Instant at) {}

  public record Mark(long instrumentId, Instant at, BigDecimal price) {}

  public record EquityPoint(Instant at, BigDecimal equity) {}

  public record Result(
      int admitted,
      int rejected,
      int closed,
      int open,
      int ambiguous,
      int liquidityBlockedExits,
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

  private record Position(
      long instrument, long originalQuantity, long quantity, BigDecimal value, BigDecimal buyCost) {
    long exitShares(BigDecimal fraction) {
      return fraction == null
          ? quantity
          : Math.min(quantity, fraction.multiply(BigDecimal.valueOf(originalQuantity)).longValue());
    }

    BigDecimal soldPart(BigDecimal basis, long shares) {
      return shares == quantity
          ? basis
          : basis.multiply(BigDecimal.valueOf(shares)).divide(BigDecimal.valueOf(quantity), MC);
    }
  }

  private ReplayCapitalModel() {}

  public static Result calculate(Settings settings, List<Event> events) {
    return calculate(settings, events, List.of(), List.of());
  }

  public static Result calculate(
      Settings settings, List<Event> events, List<Mark> marks, List<Instant> boundaries) {
    return calculate(settings, events, marks, boundaries, false);
  }

  /**
   * Daily OHLC has no intraday order between different signals. Reserve new entries before using
   * exit proceeds.
   */
  public static Result calculateDaily(
      Settings settings, List<Event> events, List<Mark> marks, List<Instant> boundaries) {
    return calculate(settings, events, marks, boundaries, true);
  }

  private static Result calculate(
      Settings settings,
      List<Event> events,
      List<Mark> marks,
      List<Instant> boundaries,
      boolean entriesFirst) {
    var execution = settings.execution();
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
    Set<Long> liquidityBlocked = new HashSet<>();
    Map<VolumeKey, Long> sharesMatched = new HashMap<>();
    var ordered =
        events.stream()
            .sorted(
                Comparator.comparing(Event::at)
                    .thenComparing(event -> event.entry() != entriesFirst)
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
          BigDecimal entryPrice = modeledPrice(execution, event.price(), true);
          if (event.entryCap() != null && entryPrice.compareTo(event.entryCap()) > 0) {
            rejected++;
            continue;
          }
          long qty =
              PositionSizing.wholeShares(
                  entryPrice.subtract(modeledPrice(execution, event.stop(), false)),
                  entryPrice,
                  cash.add(reserved),
                  cash,
                  settings.riskFraction(),
                  settings.positionFraction(),
                  value -> fee(execution, value),
                  MC);
          VolumeKey key = new VolumeKey(event.instrumentId(), event.at());
          long available = availableShares(execution, event, sharesMatched.get(key));
          qty = Math.min(qty, available);
          if (qty == 0) {
            rejected++;
            continue;
          }
          sharesMatched.merge(key, qty, Long::sum);
          BigDecimal value = entryPrice.multiply(BigDecimal.valueOf(qty));
          BigDecimal fee = fee(execution, value);
          cash = cash.subtract(value).subtract(fee);
          reserved = reserved.add(value);
          costs = costs.add(fee);
          positions.put(
              event.recommendationId(), new Position(event.instrumentId(), qty, qty, value, fee));
          instruments.add(event.instrumentId());
          admitted++;
        } else {
          Position position = positions.get(event.recommendationId());
          if (position == null) continue;
          if (event.price() == null) {
            uncertain.add(event.recommendationId());
            continue;
          }
          VolumeKey key = new VolumeKey(event.instrumentId(), event.at());
          long sold = position.exitShares(event.exitFraction());
          if (sold == 0) continue;
          if (entriesFirst && uncertain.contains(event.recommendationId())) continue;
          if (sold > availableShares(execution, event, sharesMatched.get(key))) {
            uncertain.add(event.recommendationId());
            liquidityBlocked.add(event.recommendationId());
            continue;
          }
          sharesMatched.merge(key, sold, Long::sum);
          BigDecimal value =
              modeledPrice(execution, event.price(), false).multiply(BigDecimal.valueOf(sold));
          BigDecimal fee = fee(execution, value);
          BigDecimal basis = position.soldPart(position.value(), sold);
          BigDecimal buyFee = position.soldPart(position.buyCost(), sold);
          cash = cash.add(value).subtract(fee);
          reserved = reserved.subtract(basis);
          costs = costs.add(fee);
          pnl = pnl.add(value.subtract(basis).subtract(buyFee).subtract(fee));
          if (sold == position.quantity()) {
            positions.remove(event.recommendationId());
            uncertain.remove(event.recommendationId());
            liquidityBlocked.remove(event.recommendationId());
            instruments.remove(position.instrument());
            closed++;
          } else {
            positions.put(
                event.recommendationId(),
                new Position(
                    position.instrument(),
                    position.originalQuantity(),
                    position.quantity() - sold,
                    position.value().subtract(basis),
                    position.buyCost().subtract(buyFee)));
          }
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
        uncertain.size() - liquidityBlocked.size(),
        liquidityBlocked.size(),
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

  public static Optional<BigDecimal> independentNetReturn(
      ExecutionAssumptions assumptions, Event entry, Event exit) {
    if (exit.price() == null
        || maxShares(assumptions, entry) < 1
        || maxShares(assumptions, exit) < 1) {
      return Optional.empty();
    }
    BigDecimal buy = modeledPrice(assumptions, entry.price(), true);
    if (entry.entryCap() != null && buy.compareTo(entry.entryCap()) > 0) return Optional.empty();
    BigDecimal sell = modeledPrice(assumptions, exit.price(), false);
    BigDecimal spent = buy.add(fee(assumptions, buy));
    BigDecimal received = sell.subtract(fee(assumptions, sell));
    return Optional.of(received.subtract(spent).divide(spent, MC).movePointRight(2));
  }

  /**
   * Shares this bar can still absorb. A bar without traded volume is never executable under
   * BPS_AND_BAR_VOLUME_V1, so it returns zero.
   */
  private static long maxShares(ExecutionAssumptions settings, Event event) {
    if (event.tradedVolume() == null) return 0;
    return BigDecimal.valueOf(event.tradedVolume())
        .multiply(settings.participationFraction())
        .longValue();
  }

  private static long availableShares(
      ExecutionAssumptions settings, Event event, Long alreadyMatched) {
    long remaining = maxShares(settings, event) - (alreadyMatched == null ? 0 : alreadyMatched);
    return Math.max(0, remaining);
  }

  private static BigDecimal modeledPrice(
      ExecutionAssumptions settings, BigDecimal price, boolean entry) {
    BigDecimal adjustment =
        BigDecimal.valueOf(settings.slippageBps() * 2L + settings.spreadBps())
            .divide(BigDecimal.valueOf(20_000), MC);
    return price.multiply(
        entry ? BigDecimal.ONE.add(adjustment) : BigDecimal.ONE.subtract(adjustment), MC);
  }

  private static BigDecimal fee(ExecutionAssumptions settings, BigDecimal value) {
    return value
        .multiply(BigDecimal.valueOf(settings.costBps()))
        .movePointLeft(4)
        .setScale(2, RoundingMode.HALF_UP);
  }
}
