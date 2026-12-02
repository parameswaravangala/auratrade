package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class PriceAdjustmentsTest {

  private static final LocalDate D = LocalDate.of(2025, 3, 3);

  @Test
  void barsBeforeTheExDateAreScaledAndTheRestAreRaw() {
    List<Candle> raw =
        List.of(
            bar(D, "1000", 100), bar(D.plusDays(1), "1010", 200), bar(D.plusDays(2), "505", 400));

    var adjusted =
        PriceAdjustments.apply(
            raw, List.of(new PriceAdjustments.Factor(D.plusDays(2), new BigDecimal("0.5"))));

    assertThat(adjusted.get(0).close()).isEqualByComparingTo("500");
    assertThat(adjusted.get(0).volume()).isEqualTo(200);
    assertThat(adjusted.get(1).close()).isEqualByComparingTo("505");
    assertThat(adjusted.get(1).volume()).isEqualTo(400);
    assertThat(adjusted.get(2)).isSameAs(raw.get(2));
  }

  @Test
  void factorsCompoundForOlderBars() {
    List<Candle> raw =
        List.of(bar(D, "1000", 10), bar(D.plusDays(1), "500", 20), bar(D.plusDays(2), "100", 100));

    var adjusted =
        PriceAdjustments.apply(
            raw,
            List.of(
                new PriceAdjustments.Factor(D.plusDays(1), new BigDecimal("0.5")),
                new PriceAdjustments.Factor(D.plusDays(2), new BigDecimal("0.2"))));

    assertThat(adjusted)
        .extracting(Candle::close)
        .usingElementComparator(BigDecimal::compareTo)
        .containsExactly(new BigDecimal("100"), new BigDecimal("100"), new BigDecimal("100"));
    assertThat(adjusted).extracting(Candle::volume).containsExactly(100L, 100L, 100L);
  }

  @Test
  void turnoverIsPreserved() {
    Candle before = bar(D, "333.33", 3);
    var adjusted =
        PriceAdjustments.apply(
            List.of(before, bar(D.plusDays(1), "111.11", 9)),
            List.of(new PriceAdjustments.Factor(D.plusDays(1), new BigDecimal("0.33333333"))));

    BigDecimal rawTurnover = before.close().multiply(BigDecimal.valueOf(before.volume()));
    BigDecimal adjustedTurnover =
        adjusted.get(0).close().multiply(BigDecimal.valueOf(adjusted.get(0).volume()));
    assertThat(adjustedTurnover)
        .isCloseTo(rawTurnover, org.assertj.core.data.Offset.offset(new BigDecimal("0.01")));
  }

  @Test
  void noFactorsReturnsTheSameList() {
    List<Candle> raw = List.of(bar(D, "10", 1));
    assertThat(PriceAdjustments.apply(raw, List.of())).isSameAs(raw);
  }

  private static Candle bar(LocalDate date, String price, long volume) {
    BigDecimal p = new BigDecimal(price);
    return Candle.daily(date, p, p, p, p, volume);
  }
}
