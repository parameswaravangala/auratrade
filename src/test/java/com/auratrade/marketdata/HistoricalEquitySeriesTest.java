package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class HistoricalEquitySeriesTest {
  @Test
  void onlyKnownEffectiveFactorsAdjustEarlierBars() {
    Instant cutoff = Instant.parse("2026-12-04T04:00:00Z");
    var price = new BigDecimal("100");
    var bar = new Candle(Instant.parse("2026-12-03T04:00:00Z"), price, price, price, price, 100);
    var half = new BigDecimal("0.5");
    var known =
        new SimulationMasterData.AdjustmentObservation(
            1, LocalDate.of(2026, 12, 4), half, "ACTIVE", cutoff, false);
    var late =
        new SimulationMasterData.AdjustmentObservation(
            2, LocalDate.of(2026, 12, 4), half, "ACTIVE", cutoff.plusSeconds(1), false);
    var future =
        new SimulationMasterData.AdjustmentObservation(
            3, LocalDate.of(2026, 12, 7), half, "ACTIVE", cutoff, false);
    var adjusted =
        HistoricalEquitySeries.adjust(List.of(bar), List.of(known, late, future), cutoff);
    assertThat(adjusted.getFirst().close()).isEqualByComparingTo("50");
    assertThat(adjusted.getFirst().volume()).isEqualTo(200);
    assertThat(bar.close()).isEqualByComparingTo("100");
  }
}
