package com.auratrade.backtest;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.backtest.GateGrids.SignalKey;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.strategy.Strategy;
import com.auratrade.strategy.StrategyVersion;
import com.auratrade.strategy.builtin.High52wMomentum;
import com.auratrade.strategy.builtin.MomentumBreakout;
import com.auratrade.strategy.builtin.Pullback20Ema;
import com.auratrade.strategy.builtin.RelativeStrength;
import com.auratrade.strategy.builtin.RelativeStrengthV2;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The single-pass replay used by the gate must give exactly the signals of replaying each setting
 * on its own: same sessions, plans, scores and features, compared with {@code equals} (BigDecimal
 * value and scale).
 */
class StrategyReplayTest {

  private static final LocalDate START = LocalDate.of(2020, 1, 1);
  private static final int SESSIONS = 420;

  /** Vetoes every seventh session, so the guard path is exercised too. */
  private static final StrategyReplay.Guard SOMETIMES =
      (window, asOf, needed) -> asOf.getDayOfYear() % 7 == 0 ? "VETO" : null;

  static Stream<Arguments> strategiesAndSeeds() {
    List<Strategy> strategies =
        List.of(
            new MomentumBreakout(),
            new Pullback20Ema(),
            new RelativeStrength(),
            new High52wMomentum());
    List<Arguments> out = new ArrayList<>();
    for (Strategy s : strategies) {
      for (long seed : new long[] {1, 2}) {
        out.add(Arguments.of(s, seed));
      }
    }
    return out.stream();
  }

  @ParameterizedTest(name = "{0} seed {1}")
  @MethodSource("strategiesAndSeeds")
  void onePassGivesTheSameSignalsAsOneReplayPerSetting(Strategy strategy, long seed) {
    Series share = series(11L, "TOY", seed, 0.0012);
    Series bench = series(2L, "NIFTY", seed + 100, 0.0004);
    Map<LocalDate, Integer> benchIndex = StrategyReplay.indexOf(bench);
    Set<LocalDate> dates = new LinkedHashSet<>();
    share.candles().forEach(c -> dates.add(c.tradingDate()));
    List<StrategyVersion> versions = versions(strategy);

    List<List<PlanPortfolioSimulator.Signal>> together =
        StrategyReplay.signalsForAll(
            share, bench, benchIndex, versions, strategy, dates, SOMETIMES);

    assertThat(together).hasSameSizeAs(versions);
    for (int k = 0; k < versions.size(); k++) {
      List<PlanPortfolioSimulator.Signal> alone =
          StrategyReplay.signals(
              share, bench, benchIndex, versions.get(k), strategy, dates, SOMETIMES);
      assertThat(together.get(k)).as("setting %s", versions.get(k)).isEqualTo(alone);
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("strategiesWithSignals")
  void theSyntheticSeriesProducesSignals(Strategy strategy) {
    // Guards the test above against passing because nothing ever triggers.
    long total = 0;
    for (long seed : new long[] {1, 2}) {
      Series share = series(11L, "TOY", seed, 0.0012);
      Series bench = series(2L, "NIFTY", seed + 100, 0.0004);
      Set<LocalDate> dates = new LinkedHashSet<>();
      share.candles().forEach(c -> dates.add(c.tradingDate()));
      total +=
          StrategyReplay.signalsForAll(
                  share,
                  bench,
                  StrategyReplay.indexOf(bench),
                  versions(strategy),
                  strategy,
                  dates,
                  (w, d, n) -> null)
              .stream()
              .mapToLong(List::size)
              .sum();
    }
    assertThat(total).isPositive();
  }

  static Stream<Strategy> strategiesWithSignals() {
    return Stream.of(
        new MomentumBreakout(),
        new RelativeStrength(),
        new High52wMomentum(),
        new RelativeStrengthV2());
  }

  /** Every signal setting of the strategy's gate grid, built as the gate builds them. */
  private static List<StrategyVersion> versions(Strategy strategy) {
    List<SignalKey> keys =
        GateGrids.forStrategy(strategy.id()).stream().map(GateGrids::signalKey).distinct().toList();
    List<StrategyVersion> out = new ArrayList<>();
    for (SignalKey key : keys) {
      Map<String, BigDecimal> values = new TreeMap<>();
      key.params().forEach((name, text) -> values.put(name, new BigDecimal(text)));
      out.add(StrategyVersion.of(strategy, strategy.version(), values));
    }
    return out;
  }

  /** A made-up random walk with drift on weekdays; never exchange data. */
  private static Series series(long id, String symbol, long seed, double drift) {
    Random random = new Random(seed);
    List<Candle> candles = new ArrayList<>();
    double close = 500;
    LocalDate date = START;
    while (candles.size() < SESSIONS) {
      if (date.getDayOfWeek() != DayOfWeek.SATURDAY && date.getDayOfWeek() != DayOfWeek.SUNDAY) {
        double open = close * (1 + (random.nextDouble() - 0.5) * 0.01);
        close = open * (1 + drift + random.nextGaussian() * 0.015);
        double high = Math.max(open, close) * (1 + random.nextDouble() * 0.01);
        double low = Math.min(open, close) * (1 - random.nextDouble() * 0.01);
        long volume = 100_000 + random.nextInt(900_000) + (random.nextInt(10) == 0 ? 2_000_000 : 0);
        candles.add(Candle.daily(date, price(open), price(high), price(low), price(close), volume));
      }
      date = date.plusDays(1);
    }
    return new Series(id, symbol, symbol + " Ltd", candles);
  }

  private static BigDecimal price(double value) {
    return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
  }
}
