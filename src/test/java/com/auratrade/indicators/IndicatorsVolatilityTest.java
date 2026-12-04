package com.auratrade.indicators;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Returns, rolling sample variance and rank counting used by the RGPR market gate. */
class IndicatorsVolatilityTest {

  private static List<BigDecimal> list(String... values) {
    return java.util.Arrays.stream(values).map(BigDecimal::new).toList();
  }

  @Test
  void simpleReturnsAreOldestFirst() {
    List<BigDecimal> r = Indicators.simpleReturns(list("100", "110", "99")).orElseThrow();
    assertThat(r).hasSize(2);
    assertThat(r.get(0)).isEqualByComparingTo("0.1");
    assertThat(r.get(1)).isEqualByComparingTo("-0.1");
  }

  @Test
  void simpleReturnsFailClosedOnTooFewValuesOrANonPositiveDivisor() {
    assertThat(Indicators.simpleReturns(list("100"))).isEmpty();
    assertThat(Indicators.simpleReturns(list("100", "0", "5"))).isEmpty();
  }

  @Test
  void sampleVarianceOfAKnownSet() {
    // 2,4,4,4,5,5,7,9: mean 5, squared deviations sum 32, sample variance 32 / 7.
    List<BigDecimal> v =
        Indicators.rollingSampleVariance(list("2", "4", "4", "4", "5", "5", "7", "9"), 8)
            .orElseThrow();
    assertThat(v).hasSize(1);
    assertThat(v.get(0))
        .isEqualByComparingTo(new BigDecimal(32).divide(new BigDecimal(7), MathContext.DECIMAL64));
  }

  @Test
  void rollingVarianceMatchesATwoPassComputationOnEveryWindow() {
    Random random = new Random(42);
    List<BigDecimal> values = new ArrayList<>();
    for (int i = 0; i < 300; i++) {
      values.add(BigDecimal.valueOf(random.nextGaussian() / 100).round(MathContext.DECIMAL64));
    }
    int n = 20;
    List<BigDecimal> rolling = Indicators.rollingSampleVariance(values, n).orElseThrow();
    assertThat(rolling).hasSize(values.size() - n + 1);
    for (int k = 0; k < rolling.size(); k++) {
      List<BigDecimal> w = values.subList(k, k + n);
      BigDecimal mean =
          w.stream().reduce(BigDecimal.ZERO, BigDecimal::add).divide(BigDecimal.valueOf(n));
      BigDecimal ss = BigDecimal.ZERO;
      for (BigDecimal x : w) {
        ss = ss.add(x.subtract(mean).pow(2));
      }
      BigDecimal expected = ss.divide(BigDecimal.valueOf(n - 1), MathContext.DECIMAL64);
      assertThat(rolling.get(k).subtract(expected).abs())
          .as("window %d", k)
          .isLessThanOrEqualTo(expected.ulp().multiply(BigDecimal.TEN));
    }
  }

  @Test
  void rollingVarianceNeedsAtLeastTwoAndNValues() {
    assertThat(Indicators.rollingSampleVariance(list("1", "2"), 1)).isEmpty();
    assertThat(Indicators.rollingSampleVariance(list("1", "2"), 3)).isEmpty();
    assertThat(Indicators.rollingSampleVariance(list("3", "3", "3"), 3).orElseThrow().get(0))
        .isEqualByComparingTo("0");
  }

  @Test
  void countBelowIsStrict() {
    assertThat(Indicators.countBelow(list("1", "2", "2", "3"), new BigDecimal("2"))).isEqualTo(1);
    assertThat(Indicators.countBelow(List.of(), BigDecimal.ONE)).isZero();
  }
}
