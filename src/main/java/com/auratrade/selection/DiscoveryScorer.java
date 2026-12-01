package com.auratrade.selection;

import com.auratrade.indicators.Indicators;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Broad opportunity-discovery score, deliberately independent of strategy approval gates.
 *
 * <p>This is a discovery layer, not a trade signal. It uses only OHLCV and an optional benchmark
 * series available as of the requested session. Unavailable fundamental, institutional, news and
 * event-reaction inputs are explicitly reported as unavailable and are not fabricated.
 */
public final class DiscoveryScorer {
  private static final MathContext MC = Indicators.MC;
  private static final BigDecimal ZERO = BigDecimal.ZERO;
  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

  private DiscoveryScorer() {}

  public record Factor(String id, BigDecimal score, BigDecimal weight, String evidence) {}

  public record Result(
      String symbol,
      String name,
      BigDecimal discoveryScore,
      List<String> strategyPatterns,
      List<Factor> availableFactors,
      List<String> unavailableFactors,
      BigDecimal return20d,
      BigDecimal return60d,
      BigDecimal relativeStrength60d,
      BigDecimal volumeRatio20d,
      BigDecimal rsi14,
      BigDecimal distanceFrom52wHigh) {
    public Result {
      strategyPatterns = List.copyOf(strategyPatterns);
      availableFactors = List.copyOf(availableFactors);
      unavailableFactors = List.copyOf(unavailableFactors);
    }
  }

  public static Optional<Result> score(Series share, Optional<Series> benchmark) {
    List<Candle> bars = share.candles();
    if (bars.size() < 202) return Optional.empty();
    List<BigDecimal> closes = bars.stream().map(Candle::close).toList();
    List<BigDecimal> highs = bars.stream().map(Candle::high).toList();
    List<BigDecimal> volumes = bars.stream().map(c -> BigDecimal.valueOf(c.volume())).toList();
    BigDecimal close = closes.get(closes.size() - 1);
    Optional<BigDecimal> r20 = Indicators.change(closes, 20);
    Optional<BigDecimal> r60 = Indicators.change(closes, 60);
    Optional<BigDecimal> rsi = Indicators.rsi(closes, 14);
    Optional<BigDecimal> ema50 = Indicators.ema(closes, 50);
    Optional<BigDecimal> ema200 = Indicators.ema(closes, 200);
    Optional<BigDecimal> vol = Indicators.ratioToAverage(volumes, 20);
    Optional<BigDecimal> high = Indicators.highest(highs, 252, 1);
    Optional<BigDecimal> relative = relativeStrength(share, benchmark, 60);
    Optional<BigDecimal> market = benchmark.flatMap(b -> marketTrend(b));

    List<Factor> factors = new ArrayList<>();
    r20.ifPresent(v ->
        factors.add(
            factor("momentum-20d", momentum(v), "10", "20-session return " + pct(v) + "%")));
    r60.ifPresent(v ->
        factors.add(
            factor("momentum-60d", momentum(v), "15", "60-session return " + pct(v) + "%")));
    if (ema50.isPresent() && ema200.isPresent()) {
      BigDecimal trend = trendScore(close, ema50.get(), ema200.get());
      factors.add(
          factor(
              "trend-alignment",
              trend,
              "20",
              "Close "
                  + close
                  + ", EMA50 "
                  + ema50.get().setScale(2, RoundingMode.HALF_UP)
                  + ", EMA200 "
                  + ema200.get().setScale(2, RoundingMode.HALF_UP)));
    }
    vol.ifPresent(v ->
        factors.add(
            factor(
                "volume-expansion",
                volumeScore(v),
                "15",
                "Volume / prior 20-session average " + v.setScale(2, RoundingMode.HALF_UP) + "x")));
    Optional<BigDecimal> distance = high.map(h -> close.divide(h, MC).subtract(BigDecimal.ONE));
    distance.ifPresent(v ->
        factors.add(
            factor(
                "52w-high-proximity",
                proximityScore(v),
                "15",
                "Close is " + pct(v) + "% vs prior 252-session high")));
    relative.ifPresent(v ->
        factors.add(
            factor(
                "relative-strength-60d",
                momentum(v),
                "15",
                "60-session excess return vs benchmark " + pct(v) + "%")));
    market.ifPresent(v ->
        factors.add(
            factor(
                "market-context",
                v,
                "10",
                "Benchmark trend score " + v.setScale(0, RoundingMode.HALF_UP))));

    BigDecimal weighted = ZERO;
    BigDecimal weights = ZERO;
    for (Factor f : factors) {
      weighted = weighted.add(f.score().multiply(f.weight(), MC), MC);
      weights = weights.add(f.weight());
    }
    if (weights.signum() == 0) return Optional.empty();
    BigDecimal total = weighted.divide(weights, MC).setScale(2, RoundingMode.HALF_UP);

    List<String> patterns = new ArrayList<>();
    if (distance.map(v -> v.compareTo(new BigDecimal("-0.03")) >= 0).orElse(false)
        && vol.map(v -> v.compareTo(new BigDecimal("1.5")) >= 0).orElse(false))
      patterns.add("momentum-breakout");
    if (ema50.isPresent()
        && close.compareTo(ema50.get()) > 0
        && distance
            .map(v ->
                v.compareTo(new BigDecimal("-0.08")) < 0
                    && v.compareTo(new BigDecimal("-0.02")) >= 0)
            .orElse(false)) patterns.add("pullback-continuation");
    if (relative.map(v -> v.signum() > 0).orElse(false))
      patterns.add("relative-strength-leadership");
    if (vol.map(v -> v.compareTo(new BigDecimal("1.5")) >= 0).orElse(false))
      patterns.add("volume-expansion");
    if (distance.map(v -> v.compareTo(new BigDecimal("-0.01")) >= 0).orElse(false))
      patterns.add("52w-high-momentum");
    if (rsi.map(v -> v.compareTo(new BigDecimal("35")) < 0).orElse(false)
        && r20.map(v -> v.signum() > 0).orElse(false)) patterns.add("potential-trend-reversal");

    List<String> unavailable =
        List.of(
            "fundamentals",
            "institutional-flows",
            "company-and-sector-news",
            "historical-event-reaction",
            "sector-relative-strength");
    return Optional.of(
        new Result(
            share.symbol(),
            share.name(),
            total,
            patterns,
            factors,
            unavailable,
            r20.orElse(null),
            r60.orElse(null),
            relative.orElse(null),
            vol.orElse(null),
            rsi.orElse(null),
            distance.orElse(null)));
  }

  private static Factor factor(String id, BigDecimal score, String weight, String evidence) {
    return new Factor(id, clamp(score), new BigDecimal(weight), evidence);
  }

  private static BigDecimal momentum(BigDecimal ret) {
    return clamp(new BigDecimal("50").add(ret.multiply(new BigDecimal("250"), MC)));
  }

  private static BigDecimal volumeScore(BigDecimal ratio) {
    return clamp(
        ratio
            .subtract(BigDecimal.ONE)
            .multiply(new BigDecimal("50"), MC)
            .add(new BigDecimal("50")));
  }

  private static BigDecimal proximityScore(BigDecimal distance) {
    return clamp(new BigDecimal("100").add(distance.multiply(new BigDecimal("500"), MC)));
  }

  private static BigDecimal trendScore(BigDecimal close, BigDecimal ema50, BigDecimal ema200) {
    if (close.compareTo(ema50) > 0 && ema50.compareTo(ema200) > 0) return HUNDRED;
    if (close.compareTo(ema50) > 0 && close.compareTo(ema200) > 0) return new BigDecimal("80");
    if (close.compareTo(ema50) > 0) return new BigDecimal("65");
    if (close.compareTo(ema200) > 0) return new BigDecimal("35");
    return ZERO;
  }

  private static Optional<BigDecimal> marketTrend(Series benchmark) {
    List<BigDecimal> closes = benchmark.candles().stream().map(Candle::close).toList();
    if (closes.size() < 200) return Optional.empty();
    return Optional.of(
        trendScore(
            closes.get(closes.size() - 1),
            Indicators.ema(closes, 50).orElseThrow(),
            Indicators.ema(closes, 200).orElseThrow()));
  }

  private static Optional<BigDecimal> relativeStrength(
      Series share, Optional<Series> benchmark, int sessions) {
    if (benchmark.isEmpty()) return Optional.empty();
    List<Candle> a = share.candles();
    List<Candle> b = benchmark.get().candles();
    if (a.size() <= sessions || b.size() <= sessions) return Optional.empty();
    Map<java.time.LocalDate, BigDecimal> byDate = new LinkedHashMap<>();
    b.forEach(c -> byDate.put(c.tradingDate(), c.close()));
    Candle start = a.get(a.size() - 1 - sessions);
    Candle end = a.get(a.size() - 1);
    BigDecimal benchStart = byDate.get(start.tradingDate());
    BigDecimal benchEnd = byDate.get(end.tradingDate());
    if (benchStart == null || benchEnd == null || benchStart.signum() <= 0) return Optional.empty();
    BigDecimal shareReturn = end.close().divide(start.close(), MC).subtract(BigDecimal.ONE);
    BigDecimal benchReturn = benchEnd.divide(benchStart, MC).subtract(BigDecimal.ONE);
    return Optional.of(shareReturn.subtract(benchReturn));
  }

  private static BigDecimal clamp(BigDecimal value) {
    return value.max(ZERO).min(HUNDRED).setScale(2, RoundingMode.HALF_UP);
  }

  private static String pct(BigDecimal fraction) {
    return fraction.multiply(HUNDRED).setScale(2, RoundingMode.HALF_UP).toPlainString();
  }
}
