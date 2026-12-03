package com.auratrade.strategy.builtin;

import static com.auratrade.strategy.builtin.OtherStrategiesTest.find;
import static com.auratrade.strategy.builtin.OtherStrategiesTest.flatBenchmark;
import static com.auratrade.strategy.builtin.OtherStrategiesTest.share;
import static com.auratrade.strategy.builtin.OtherStrategiesTest.wave;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.indicators.Indicators;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.strategy.ConditionResult;
import com.auratrade.strategy.EvaluationStatus;
import com.auratrade.strategy.InvalidParametersException;
import com.auratrade.strategy.Outcome;
import com.auratrade.strategy.ParameterSchema;
import com.auratrade.strategy.Strategy;
import com.auratrade.strategy.StrategyContext;
import com.auratrade.strategy.StrategyEvaluation;
import com.auratrade.strategy.StrategyEvaluator;
import com.auratrade.strategy.StrategyVersion;
import com.auratrade.strategy.TradePlan;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Relative strength v2 against its pre-registration: v1's selection and entry, a fixed ATR stop, no
 * target, no trailing stop, holding limit up to 120.
 */
class RelativeStrengthV2Test {

  private final RelativeStrengthV2 v2 = new RelativeStrengthV2();
  private final RelativeStrength v1 = new RelativeStrength();

  private static StrategyEvaluation evaluate(
      Strategy s, Map<String, BigDecimal> params, Series share, Optional<Series> bench) {
    StrategyVersion v = StrategyVersion.of(s, s.version(), params);
    return StrategyEvaluator.evaluate(s, v, share, new StrategyContext(share.lastDate(), bench));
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

  @Test
  void hasItsOwnIdVersionAndV1sLookback() {
    assertThat(v2.id()).isEqualTo("relative-strength-v2");
    assertThat(v2.version()).isEqualTo("2.0.0");
    assertThat(v1.version()).isEqualTo("1.1.0");
    assertThat(v2.lookback(v2.parameterSchema().defaults())).isEqualTo(201);
  }

  @Test
  void schemaDefaultsAndLimitsFollowThePreRegistration() {
    ParameterSchema schema = v2.parameterSchema();
    var d = schema.defaults();
    assertThat(d.decimal("stopAtrMultiple")).isEqualByComparingTo("3");
    assertThat(d.decimal("maxStopDistance")).isEqualByComparingTo("0.15");
    assertThat(d.integer("maxHold")).isEqualTo(120);
    assertThat(d.integer("regimeFilter")).isZero();
    assertThat(d.asMap()).doesNotContainKeys("targetR", "trailAtrMultiple", "stopBuffer");

    schema.validate(
        Map.of("stopAtrMultiple", new BigDecimal("1.5"), "maxHold", BigDecimal.valueOf(5)));
    schema.validate(
        Map.of("stopAtrMultiple", new BigDecimal("4"), "maxHold", BigDecimal.valueOf(120)));
    for (Map<String, BigDecimal> bad :
        List.of(
            Map.of("stopAtrMultiple", new BigDecimal("1.4")),
            Map.of("stopAtrMultiple", new BigDecimal("4.1")),
            Map.of("maxHold", BigDecimal.valueOf(121)),
            Map.of("maxHold", BigDecimal.valueOf(4)),
            Map.of("maxStopDistance", new BigDecimal("0.16")),
            Map.of("trailAtrMultiple", new BigDecimal("2")))) {
      assertThatThrownBy(() -> schema.validate(bad)).isInstanceOf(InvalidParametersException.class);
    }
  }

  @Test
  void planHasAFixedAtrStopNoTargetAndNoTrailingStop() {
    Series share = share(wave(260, 100), 2_000);
    StrategyEvaluation e =
        evaluate(
            v2,
            Map.of("stopAtrMultiple", new BigDecimal("2")),
            share,
            Optional.of(flatBenchmark(260)));

    assertThat(e.status()).isEqualTo(EvaluationStatus.PASSED);
    TradePlan plan = e.plan().orElseThrow();
    BigDecimal trigger = plan.entry().trigger();
    assertThat(plan.stop())
        .isEqualByComparingTo(
            trigger.subtract(new BigDecimal("2").multiply(atr14(share), MathContext.DECIMAL64)));
    assertThat(plan.targets()).isEmpty();
    assertThat(plan.trailing()).isEqualTo(new TradePlan.TrailingRule.None());
    assertThat(plan.invalidation()).isEqualTo(new TradePlan.Invalidation.None());
    assertThat(plan.maxHoldSessions()).isEqualTo(120);
  }

  @Test
  void entryIsV1sEntry() {
    Series share = share(wave(260, 100), 2_000);
    Optional<Series> bench = Optional.of(flatBenchmark(260));
    TradePlan p1 = evaluate(v1, Map.of(), share, bench).plan().orElseThrow();
    TradePlan p2 = evaluate(v2, Map.of(), share, bench).plan().orElseThrow();
    assertThat(p2.entry()).isEqualTo(p1.entry());
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1})
  void selectionConditionsAreV1sApartFromTheStopCheck(int regime) {
    Series share = share(wave(260, 100), 2_000);
    Map<String, BigDecimal> params = Map.of("regimeFilter", BigDecimal.valueOf(regime));
    for (Optional<Series> bench :
        List.of(Optional.of(flatBenchmark(260)), Optional.<Series>empty())) {
      List<ConditionResult> c1 = evaluate(v1, params, share, bench).conditions();
      List<ConditionResult> c2 = evaluate(v2, params, share, bench).conditions();
      assertThat(c2)
          .extracting(ConditionResult::id)
          .isEqualTo(c1.stream().map(ConditionResult::id).toList());
      assertThat(c2.stream().filter(c -> !c.id().equals("stop_distance")).toList())
          .isEqualTo(c1.stream().filter(c -> !c.id().equals("stop_distance")).toList());
    }
  }

  @Test
  void aStopWiderThanTheMaximumFailsAndGivesNoPlan() {
    Series share = share(wave(260, 100), 2_000);
    StrategyEvaluation e =
        evaluate(
            v2,
            Map.of(
                "stopAtrMultiple", new BigDecimal("4"),
                "maxStopDistance", new BigDecimal("0.02")),
            share,
            Optional.of(flatBenchmark(260)));

    ConditionResult stop = find(e.conditions(), "stop_distance");
    assertThat(stop.outcome()).isEqualTo(Outcome.FAIL);
    assertThat(e.status()).isNotEqualTo(EvaluationStatus.PASSED);
    assertThat(e.plan()).isEmpty();
  }
}
