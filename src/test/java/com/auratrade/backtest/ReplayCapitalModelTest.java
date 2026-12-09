package com.auratrade.backtest;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReplayCapitalModelTest {
  private static BigDecimal p(String value) {
    return new BigDecimal(value);
  }

  private static ReplayCapitalModel.Event event(long id, int minute, boolean entry, String price) {
    return new ReplayCapitalModel.Event(
        id,
        id,
        Instant.EPOCH.plusSeconds(minute * 60L),
        entry,
        price == null ? null : p(price),
        p("90"),
        1,
        p("90"));
  }

  @Test
  void enforcesSlotsAndAccountsForRoundTripCosts() {
    var settings = new ReplayCapitalModel.Settings(p("10000"), p("0.01"), p("0.2"), 1, 10);
    var result =
        ReplayCapitalModel.calculate(
            settings,
            List.of(event(1, 1, true, "100"), event(2, 2, true, "100"), event(1, 3, false, "110")));
    assertThat(result.admitted()).isEqualTo(1);
    assertThat(result.rejected()).isEqualTo(1);
    assertThat(result.realizedNetPnl()).isEqualByComparingTo("97.90");
    assertThat(result.cash()).isEqualByComparingTo("10097.90");
  }

  @Test
  void valuesOpenPositionAtMinuteCloseAndMeasuresDrawdown() {
    var settings = new ReplayCapitalModel.Settings(p("10000"), p("0.01"), p("0.2"), 5, 0);
    Instant first = Instant.EPOCH.plusSeconds(60);
    Instant second = first.plusSeconds(60);
    var result =
        ReplayCapitalModel.calculate(
            settings,
            List.of(event(1, 1, true, "100")),
            List.of(
                new ReplayCapitalModel.Mark(1, first, p("100")),
                new ReplayCapitalModel.Mark(1, second, p("95"))),
            List.of(Instant.EPOCH, first, second));
    assertThat(result.marketEquity()).isEqualByComparingTo("9950");
    assertThat(result.unrealizedGrossPnl()).isEqualByComparingTo("-50");
    assertThat(result.marketDrawdownPct()).isEqualByComparingTo("0.5");
    assertThat(result.equityCurve()).hasSize(3);
  }

  @Test
  void ambiguityNeverReleasesCashOrClaimsEquity() {
    var settings = new ReplayCapitalModel.Settings(p("10000"), p("0.01"), p("0.2"), 5, 0);
    var result =
        ReplayCapitalModel.calculate(
            settings,
            List.of(event(1, 1, true, "100"), event(1, 2, false, null), event(2, 3, true, "100")));
    assertThat(result.ambiguous()).isEqualTo(1);
    assertThat(result.rejected()).isEqualTo(1);
    assertThat(result.cash()).isEqualByComparingTo("9000");
    assertThat(result.bookEquity()).isNull();
  }
}
