package com.auratrade.strategy.builtin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.indicators.Indicators;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.strategy.ConditionResult;
import com.auratrade.strategy.EvaluationStatus;
import com.auratrade.strategy.Outcome;
import com.auratrade.strategy.Parameters;
import com.auratrade.strategy.StrategyContext;
import com.auratrade.strategy.StrategyEvaluation;
import com.auratrade.strategy.StrategyEvaluator;
import com.auratrade.strategy.StrategyVersion;
import com.auratrade.strategy.TradePlan;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * RGPR v1 against amendment 1 of its pre-registration. Fixtures are synthetic: a share that drifts
 * up with alternating up and down days, makes its 20-session closing high five sessions before the
 * signal, pulls back four sessions and closes up near its high on 1.5 x volume. NIFTY 50 drifts up
 * slowly with shrinking day-to-day noise, so its latest volatility is its lowest.
 */
class RegimeGatedPullbackReclaimTest {

  private static final MathContext MC = MathContext.DECIMAL64;
  private static final int N = RegimeGatedPullbackReclaim.LOOKBACK;
  private static final LocalDate START = LocalDate.of(2020, 1, 1);

  private final RegimeGatedPullbackReclaim rgpr = new RegimeGatedPullbackReclaim();

  // ---------------------------------------------------------------- fixtures

  /** Shape of the synthetic share. Tests change one field to break one rule. */
  static final class Shape {
    int size = N;
    double up = 1.03;
    double down = 0.98;
    int pullbackDays = 4;
    double pullbackStep = 0.9925;
    double signalMove = 1.008;
    long volume = 1_000_000;
    long signalVolume = 1_500_000;
    boolean zeroRangeSignal = false;
    boolean zeroVolumeHistory = false;
  }

  static List<LocalDate> dates(int n) {
    List<LocalDate> out = new ArrayList<>(n);
    LocalDate d = START;
    while (out.size() < n) {
      if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) {
        out.add(d);
      }
      d = d.plusDays(1);
    }
    return out;
  }

  static Series share(Consumer<Shape> change) {
    Shape s = new Shape();
    change.accept(s);
    List<LocalDate> dates = dates(s.size);
    int t = s.size - 1;
    int h = t - 1 - s.pullbackDays;
    List<Candle> out = new ArrayList<>();
    double prev = 100;
    for (int i = 0; i < s.size; i++) {
      double close;
      if (i == 0) {
        close = 100;
      } else if (i <= h) {
        // Up days on the same parity as h, so the high at h is an up day.
        close = prev * (((h - i) % 2 == 0) ? s.up : s.down);
      } else if (i < t) {
        close = prev * s.pullbackStep;
      } else {
        close = prev * s.signalMove;
      }
      double open = prev;
      double hi;
      double lo;
      long vol = s.zeroVolumeHistory ? 0 : s.volume;
      if (i == t) {
        vol = s.signalVolume;
        if (s.zeroRangeSignal) {
          open = close;
          hi = close;
          lo = close;
        } else {
          hi = Math.max(open, close) * 1.001;
          lo = Math.min(open, close) * 0.99;
        }
      } else {
        hi = Math.max(open, close) * 1.003;
        lo = Math.min(open, close) * 0.997;
      }
      out.add(Candle.daily(dates.get(i), bd(open), bd(hi), bd(lo), bd(close), vol));
      prev = close;
    }
    return new Series(1L, "SYN", "Synthetic", out);
  }

  /**
   * NIFTY 50: drift {@code drift} a day with alternating noise whose size moves from {@code
   * noiseStart} to {@code noiseEnd} over the series.
   */
  static Series benchmark(int size, double drift, double noiseStart, double noiseEnd) {
    List<LocalDate> dates = dates(size);
    List<Candle> out = new ArrayList<>();
    double close = 10_000;
    for (int i = 0; i < size; i++) {
      if (i > 0) {
        double noise = noiseStart + (noiseEnd - noiseStart) * i / (size - 1);
        close = close * (1 + drift + (i % 2 == 0 ? noise : -noise));
      }
      BigDecimal c = bd(close);
      out.add(Candle.daily(dates.get(i), c, c, c, c, 0));
    }
    return new Series(2L, "NIFTY", "Nifty 50", out);
  }

  static Series calmBenchmark() {
    return benchmark(N, 0.0005, 0.006, 0.003);
  }

  static BigDecimal bd(double v) {
    return new BigDecimal(v, MC).setScale(4, java.math.RoundingMode.HALF_UP);
  }

  private StrategyEvaluation evaluate(
      Series share, Optional<Series> bench, Map<String, BigDecimal> params) {
    StrategyVersion v = StrategyVersion.of(rgpr, rgpr.version(), params);
    return StrategyEvaluator.evaluate(rgpr, v, share, new StrategyContext(share.lastDate(), bench));
  }

  private StrategyEvaluation evaluate(Series share) {
    return evaluate(share, Optional.of(calmBenchmark()), Map.of());
  }

  private static ConditionResult find(StrategyEvaluation e, String id) {
    return e.conditions().stream()
        .filter(c -> c.id().equals(id))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no condition " + id + " in " + e.conditions()));
  }

  private static Map<String, BigDecimal> params(Object... kv) {
    Map<String, BigDecimal> m = new HashMap<>();
    for (int i = 0; i < kv.length; i += 2) {
      m.put((String) kv[i], new BigDecimal(kv[i + 1].toString()));
    }
    return m;
  }

  private static BigDecimal atr14(Series s) {
    List<Candle> c = s.candles();
    return Indicators.atr(
            c.stream().map(Candle::high).toList(),
            c.stream().map(Candle::low).toList(),
            c.stream().map(Candle::close).toList(),
            14)
        .orElseThrow();
  }

  // ---------------------------------------------------------------- identity and schema

  @Test
  void identityLookbackAndPreRegisteredDefaults() {
    assertThat(rgpr.id()).isEqualTo("regime-gated-pullback-reclaim");
    assertThat(rgpr.version()).isEqualTo("1.0.0");
    Parameters d = rgpr.parameterSchema().defaults();
    assertThat(rgpr.lookback(d)).isEqualTo(550);
    assertThat(d.decimal("targetR")).isEqualByComparingTo("0.75");
    assertThat(d.decimal("stopAtrMultiple")).isEqualByComparingTo("1");
    assertThat(d.integer("maxHold")).isEqualTo(15);
    assertThat(d.integer("regimeGate")).isEqualTo(1);
    assertThat(d.integer("useRelativeStrength")).isEqualTo(1);
    assertThat(d.integer("usePullback")).isEqualTo(1);
    assertThat(d.integer("useDemand")).isEqualTo(1);
  }

  @Test
  void exitGridValuesAreAllowedAndNothingOutsideIt() {
    for (String target : List.of("0.5", "0.75", "1")) {
      for (String stop : List.of("1", "1.25")) {
        for (String hold : List.of("10", "15")) {
          rgpr.parameterSchema()
              .validate(params("targetR", target, "stopAtrMultiple", stop, "maxHold", hold));
        }
      }
    }
    assertThatThrownBy(() -> rgpr.parameterSchema().validate(params("targetR", "1.5")))
        .isInstanceOf(RuntimeException.class);
    assertThatThrownBy(() -> rgpr.parameterSchema().validate(params("maxHold", "30")))
        .isInstanceOf(RuntimeException.class);
  }

  // ---------------------------------------------------------------- the full setup

  @Test
  void theFullSetupPassesEveryConditionInOrder() {
    StrategyEvaluation e = evaluate(share(s -> {}));
    assertThat(e.conditions())
        .as(e.explanation())
        .allSatisfy(
            c -> assertThat(c.outcome()).as(c.id() + " " + c.value()).isEqualTo(Outcome.PASS));
    assertThat(e.status()).isEqualTo(EvaluationStatus.PASSED);
    assertThat(e.conditions().stream().map(ConditionResult::id).toList())
        .containsExactly(
            "regime_nifty_above_sma200",
            "regime_nifty_ema50_above_sma200",
            "regime_volatility_not_top_decile",
            "close_above_ema200",
            "ema50_above_ema200",
            "ema20_not_falling",
            "relative_return_20",
            "pullback_length",
            "pullback_depth_atr",
            "close_not_below_ema50",
            "swing_low_held",
            "close_up",
            "close_location",
            "volume_ratio",
            "rsi14",
            "move_not_abnormal");
    assertThat(find(e, "pullback_length").value()).contains(new BigDecimal("4"));
    assertThat(find(e, "regime_volatility_not_top_decile").value()).contains(BigDecimal.ZERO);
  }

  @Test
  void thePlanIsABuyStopForOneSessionWithTheChaseLimitAndThePreRegisteredExits() {
    Series s = share(x -> {});
    TradePlan plan = evaluate(s).plan().orElseThrow();
    BigDecimal high = s.candles().get(N - 1).high();
    BigDecimal trigger = high.multiply(new BigDecimal("1.001"), MC);
    assertThat(plan.entry().type()).isEqualTo(TradePlan.EntryType.BUY_STOP);
    assertThat(plan.entry().trigger()).isEqualByComparingTo(trigger);
    assertThat(plan.entry().maxPrice())
        .isEqualByComparingTo(high.multiply(new BigDecimal("1.0075"), MC));
    assertThat(plan.entry().validSessions()).isEqualTo(1);
    assertThat(plan.riskPerShare()).isEqualByComparingTo(atr14(s));
    assertThat(plan.targets()).hasSize(1);
    assertThat(plan.targets().get(0).rMultiple()).isEqualByComparingTo("0.75");
    assertThat(plan.targets().get(0).fraction()).isEqualByComparingTo("1");
    assertThat(plan.trailing()).isInstanceOf(TradePlan.TrailingRule.None.class);
    assertThat(plan.maxHoldSessions()).isEqualTo(15);
  }

  @Test
  void exitGridParametersReachThePlan() {
    Series s = share(x -> {});
    TradePlan plan =
        evaluate(
                s,
                Optional.of(calmBenchmark()),
                params("targetR", "1", "stopAtrMultiple", "1.25", "maxHold", "10"))
            .plan()
            .orElseThrow();
    assertThat(plan.riskPerShare())
        .isEqualByComparingTo(atr14(s).multiply(new BigDecimal("1.25"), MC));
    assertThat(plan.targets().get(0).rMultiple()).isEqualByComparingTo("1");
    assertThat(plan.maxHoldSessions()).isEqualTo(10);
  }

  // ---------------------------------------------------------------- market regime

  @Test
  void aFallingMarketShutsTheGate() {
    StrategyEvaluation e =
        evaluate(share(s -> {}), Optional.of(benchmark(N, -0.001, 0.004, 0.004)), Map.of());
    assertThat(find(e, "regime_nifty_above_sma200").outcome()).isEqualTo(Outcome.FAIL);
    assertThat(find(e, "regime_nifty_ema50_above_sma200").outcome()).isEqualTo(Outcome.FAIL);
    assertThat(e.status()).isNotEqualTo(EvaluationStatus.PASSED);
    assertThat(e.plan()).isEmpty();
  }

  @Test
  void topDecileVolatilityShutsTheGate() {
    // Noise grows, so today's 20-session variance is the highest of the 504.
    StrategyEvaluation e =
        evaluate(share(s -> {}), Optional.of(benchmark(N, 0.0005, 0.003, 0.006)), Map.of());
    ConditionResult vol = find(e, "regime_volatility_not_top_decile");
    assertThat(vol.outcome()).isEqualTo(Outcome.FAIL);
    assertThat(vol.value())
        .contains(
            new BigDecimal("503")
                .divide(new BigDecimal("504"), MC)
                .setScale(4, java.math.RoundingMode.HALF_UP)
                .stripTrailingZeros());
    assertThat(e.status()).isNotEqualTo(EvaluationStatus.PASSED);
  }

  @Test
  void theDecileBoundaryIsExact() {
    RgprMarketGate.Reading at =
        new RgprMarketGate.Reading(
            Optional.empty(), Optional.empty(), Optional.of(454), Optional.empty());
    RgprMarketGate.Reading below =
        new RgprMarketGate.Reading(
            Optional.empty(), Optional.empty(), Optional.of(453), Optional.empty());
    assertThat(at.volatilityTopDecile()).contains(true); // 454 / 504 = 0.9008
    assertThat(below.volatilityTopDecile()).contains(false); // 453 / 504 = 0.8988
  }

  @Test
  void withoutACurrentBenchmarkTheGateIsUnknownAndNothingPasses() {
    Series s = share(x -> {});
    StrategyEvaluation none = evaluate(s, Optional.empty(), Map.of());
    assertThat(find(none, "regime_nifty_above_sma200").outcome()).isEqualTo(Outcome.UNKNOWN);
    assertThat(find(none, "relative_return_20").outcome()).isEqualTo(Outcome.UNKNOWN);
    assertThat(none.status()).isNotEqualTo(EvaluationStatus.PASSED);

    // A benchmark that stops a session early is stale, not current.
    Series bench = calmBenchmark();
    Series stale =
        new Series(
            bench.instrumentId(),
            bench.symbol(),
            bench.name(),
            bench.candles().subList(0, bench.candles().size() - 1));
    StrategyEvaluation e = evaluate(s, Optional.of(stale), Map.of());
    assertThat(find(e, "regime_nifty_above_sma200").outcome()).isEqualTo(Outcome.UNKNOWN);
    assertThat(e.status()).isNotEqualTo(EvaluationStatus.PASSED);
  }

  @Test
  void tooLittleIndexHistoryLeavesVolatilityUnknown() {
    Series bench = calmBenchmark();
    int keep = RgprMarketGate.MIN_CLOSES - 1;
    List<Candle> c = bench.candles();
    Series shortBench = new Series(2L, "NIFTY", "Nifty 50", c.subList(c.size() - keep, c.size()));
    StrategyEvaluation e = evaluate(share(s -> {}), Optional.of(shortBench), Map.of());
    assertThat(find(e, "regime_volatility_not_top_decile").outcome()).isEqualTo(Outcome.UNKNOWN);
    assertThat(e.status()).isNotEqualTo(EvaluationStatus.PASSED);
  }

  @Test
  void theRegimeDiagnosticDropsTheGateOnly() {
    StrategyEvaluation e =
        evaluate(
            share(s -> {}),
            Optional.of(benchmark(N, -0.001, 0.004, 0.004)),
            params("regimeGate", "0"));
    assertThat(e.conditions()).noneMatch(c -> c.id().startsWith("regime_"));
    assertThat(e.status()).isEqualTo(EvaluationStatus.PASSED);
  }

  @Test
  void theGateCacheGivesTheSameAnswerAsAFreshComputation() {
    List<BigDecimal> closes = calmBenchmark().candles().stream().map(Candle::close).toList();
    assertThat(RgprMarketGate.read(closes)).isEqualTo(RgprMarketGate.compute(closes));
    assertThat(RgprMarketGate.read(closes)).isEqualTo(RgprMarketGate.compute(closes));
  }

  // ---------------------------------------------------------------- trend

  @Test
  void aDowntrendFailsTheTrend() {
    StrategyEvaluation e =
        evaluate(
            share(s -> {
              s.up = 1.02;
              s.down = 0.975;
            }));
    assertThat(find(e, "close_above_ema200").outcome()).isEqualTo(Outcome.FAIL);
    assertThat(find(e, "ema50_above_ema200").outcome()).isEqualTo(Outcome.FAIL);
    assertThat(e.status()).isNotEqualTo(EvaluationStatus.PASSED);
  }

  @Test
  void aShareLaggingNiftyFailsRelativeStrength() {
    // NIFTY up about 2% a session for the last stretch: the share cannot keep up.
    StrategyEvaluation e =
        evaluate(share(s -> {}), Optional.of(benchmark(N, 0.02, 0.004, 0.003)), Map.of());
    assertThat(find(e, "relative_return_20").outcome()).isEqualTo(Outcome.FAIL);
  }

  // ---------------------------------------------------------------- pullback

  @Test
  void anExcessivePullbackFails() {
    StrategyEvaluation e = evaluate(share(s -> s.pullbackStep = 0.975));
    assertThat(find(e, "pullback_depth_atr").outcome()).isEqualTo(Outcome.FAIL);
    assertThat(e.status()).isNotEqualTo(EvaluationStatus.PASSED);
  }

  @Test
  void aPullbackThatIsTooShortOrTooLongFails() {
    assertThat(find(evaluate(share(s -> s.pullbackDays = 2)), "pullback_length").value())
        .contains(new BigDecimal("2"));
    assertThat(find(evaluate(share(s -> s.pullbackDays = 2)), "pullback_length").outcome())
        .isEqualTo(Outcome.FAIL);
    StrategyEvaluation longOne =
        evaluate(
            share(s -> {
              s.pullbackDays = 8;
              s.pullbackStep = 0.997;
            }));
    assertThat(find(longOne, "pullback_length").outcome()).isEqualTo(Outcome.FAIL);
  }

  @Test
  void aPullbackThroughThePriorSwingLowFails() {
    // A deep, fast pullback against a shallow saw-tooth before the high.
    StrategyEvaluation e =
        evaluate(
            share(s -> {
              s.up = 1.012;
              s.down = 0.996;
              s.pullbackStep = 0.992;
            }));
    assertThat(find(e, "swing_low_held").outcome()).isEqualTo(Outcome.FAIL);
  }

  // ---------------------------------------------------------------- demand

  @Test
  void aDownCloseOnTheSignalSessionFails() {
    StrategyEvaluation e = evaluate(share(s -> s.signalMove = 0.995));
    assertThat(find(e, "close_up").outcome()).isEqualTo(Outcome.FAIL);
  }

  @Test
  void aZeroRangeSignalSessionFailsCloseLocationWithoutAValue() {
    ConditionResult c = find(evaluate(share(s -> s.zeroRangeSignal = true)), "close_location");
    assertThat(c.outcome()).isEqualTo(Outcome.FAIL);
    assertThat(c.value()).isEmpty();
  }

  @Test
  void lowVolumeFailsAndMissingVolumeIsUnknown() {
    assertThat(find(evaluate(share(s -> s.signalVolume = 1_000_000)), "volume_ratio").outcome())
        .isEqualTo(Outcome.FAIL);
    StrategyEvaluation zero = evaluate(share(s -> s.zeroVolumeHistory = true));
    assertThat(find(zero, "volume_ratio").outcome()).isEqualTo(Outcome.UNKNOWN);
    assertThat(zero.status()).isNotEqualTo(EvaluationStatus.PASSED);
  }

  @Test
  void anAbnormalSignalSessionMoveIsExcluded() {
    StrategyEvaluation e = evaluate(share(s -> s.signalMove = 1.12));
    assertThat(find(e, "move_not_abnormal").outcome()).isEqualTo(Outcome.FAIL);
    assertThat(e.status()).isNotEqualTo(EvaluationStatus.PASSED);
  }

  // ---------------------------------------------------------------- history and look-ahead

  @Test
  void insufficientHistoryIsNotEvaluated() {
    StrategyEvaluation e =
        evaluate(
            share(s -> s.size = N - 1),
            Optional.of(benchmark(N - 1, 0.0005, 0.006, 0.003)),
            Map.of());
    assertThat(e.status()).isEqualTo(EvaluationStatus.NOT_EVALUATED);
    assertThat(e.plan()).isEmpty();
  }

  @Test
  void onlyTheLast550CandlesMatter() {
    Series s = share(x -> {});
    // Prepend 200 older candles with very different prices: the fixed window ignores them.
    List<Candle> longer = new ArrayList<>();
    LocalDate first = s.candles().get(0).tradingDate();
    for (int i = 200; i >= 1; i--) {
      BigDecimal p = new BigDecimal("37");
      longer.add(Candle.daily(first.minusDays(i), p, p, p, p, 5));
    }
    longer.addAll(s.candles());
    Series extended = new Series(s.instrumentId(), s.symbol(), s.name(), longer);
    StrategyEvaluation a = evaluate(s);
    StrategyEvaluation b = evaluate(extended);
    assertThat(b.conditions()).isEqualTo(a.conditions());
    assertThat(b.plan()).isEqualTo(a.plan());
  }

  @Test
  void laterCandlesAreRejectedNotRead() {
    Series s = share(x -> {});
    LocalDate earlier = s.candles().get(N - 2).tradingDate();
    StrategyVersion v = StrategyVersion.defaults(rgpr, rgpr.version());
    assertThatThrownBy(() ->
            StrategyEvaluator.evaluate(rgpr, v, s, new StrategyContext(earlier, Optional.empty())))
        .hasMessageContaining("look-ahead");
    assertThatThrownBy(() -> new StrategyContext(earlier, Optional.of(calmBenchmark())))
        .hasMessageContaining("after asOf");
  }

  @Test
  void changingTheFutureDoesNotChangeTodaysDecision() {
    // Two shares of 551 candles that differ only on the last one. Evaluated on the session
    // before it, with the window that ends there, they must give the same decision.
    Series a = share(x -> x.size = N + 1);
    Series b =
        share(x -> {
          x.size = N + 1;
          x.signalMove = 0.9;
        });
    List<Candle> ac = a.candles();
    List<Candle> bc = b.candles();
    assertThat(ac.subList(0, N)).isEqualTo(bc.subList(0, N));
    assertThat(ac.get(N)).isNotEqualTo(bc.get(N));
    Series bench = benchmark(N + 1, 0.0005, 0.006, 0.003);
    Series benchBefore = new Series(2L, "NIFTY", "Nifty 50", bench.candles().subList(0, N));
    StrategyEvaluation ea =
        evaluate(
            new Series(1L, "SYN", "Synthetic", ac.subList(0, N)),
            Optional.of(benchBefore),
            Map.of());
    StrategyEvaluation eb =
        evaluate(
            new Series(1L, "SYN", "Synthetic", bc.subList(0, N)),
            Optional.of(benchBefore),
            Map.of());
    assertThat(ea.status()).isNotEqualTo(EvaluationStatus.NOT_EVALUATED);
    assertThat(eb).isEqualTo(ea);
  }

  // ---------------------------------------------------------------- ablations and ranking

  @Test
  void ablationSwitchesDropWholeLayers() {
    Series s = share(x -> {});
    StrategyEvaluation a1 =
        evaluate(
            s,
            Optional.of(calmBenchmark()),
            params("useRelativeStrength", "0", "usePullback", "0", "useDemand", "0"));
    assertThat(a1.conditions().stream().map(ConditionResult::id).toList())
        .containsExactly(
            "regime_nifty_above_sma200",
            "regime_nifty_ema50_above_sma200",
            "regime_volatility_not_top_decile",
            "close_above_ema200",
            "ema50_above_ema200",
            "ema20_not_falling");
    StrategyEvaluation a3 = evaluate(s, Optional.of(calmBenchmark()), params("useDemand", "0"));
    assertThat(a3.conditions()).noneMatch(c -> c.id().equals("volume_ratio"));
    assertThat(a3.conditions()).anyMatch(c -> c.id().equals("pullback_length"));
    assertThat(a3.conditions()).anyMatch(c -> c.id().equals("relative_return_20"));
  }

  @Test
  void qualityRanksByRelativeReturnInsideZeroToHundred() {
    BigDecimal previous = BigDecimal.ZERO;
    for (String r : List.of("-5", "-0.5", "-0.01", "0", "0.01", "0.2", "3")) {
      BigDecimal q = RegimeGatedPullbackReclaim.quality(Optional.of(new BigDecimal(r)));
      assertThat(q).isGreaterThan(previous).isLessThan(new BigDecimal("100"));
      previous = q;
    }
    assertThat(RegimeGatedPullbackReclaim.quality(Optional.empty())).isEqualByComparingTo("50");
  }
}
