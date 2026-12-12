package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.strategy.TradePlan;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class PaperPlanSelectionTest {
  private final JsonMapper json = JsonMapper.builder().build();

  @Test
  void restoresEachStoredTrailingRuleAndTheCompletedCloseRule() {
    var rules =
        List.of(
            new TradePlan.TrailingRule.None(),
            new TradePlan.TrailingRule.Ema(21, BigDecimal.ONE),
            new TradePlan.TrailingRule.Atr(14, BigDecimal.TWO, BigDecimal.ONE));
    for (TradePlan.TrailingRule rule : rules) {
      var plan =
          new TradePlan(
              new TradePlan.Entry(
                  TradePlan.EntryType.BUY_STOP,
                  BigDecimal.valueOf(100),
                  BigDecimal.valueOf(103),
                  2),
              BigDecimal.valueOf(95),
              "initial stop",
              List.of(new TradePlan.Target(BigDecimal.TWO, new BigDecimal("0.5"))),
              rule,
              new TradePlan.Invalidation.CloseBelow(BigDecimal.valueOf(98), "close under support"),
              15);
      assertThat(PaperPlanSelection.decode(json, json.writeValueAsString(plan))).isEqualTo(plan);
    }
  }

  @Test
  void authorizationCannotExceedTheProposedRiskOrNotional() {
    var signal = LocalDate.of(2026, 12, 10);
    var order =
        new PaperRepository.Order(
            1,
            2,
            3,
            "FIXTURE",
            "BUY",
            10,
            "ENTRY",
            signal,
            signal.plusDays(1),
            BigDecimal.valueOf(96),
            null,
            null,
            "PROPOSED",
            null,
            null,
            null,
            null,
            null,
            BigDecimal.valueOf(100),
            null,
            null,
            Instant.parse("2026-12-11T03:45:00Z"),
            false,
            null,
            null);
    var widerStop =
        new TradePlan(
            new TradePlan.Entry(
                TradePlan.EntryType.BUY_STOP, BigDecimal.valueOf(100), BigDecimal.valueOf(103), 2),
            BigDecimal.valueOf(95),
            "initial stop",
            List.of(),
            new TradePlan.TrailingRule.None(),
            new TradePlan.Invalidation.None(),
            5);
    assertThat(PaperPlanSelection.maxShares(order, widerStop)).isEqualTo(5);
    var narrowerStop =
        new TradePlan(
            widerStop.entry(),
            BigDecimal.valueOf(99),
            "initial stop",
            List.of(),
            new TradePlan.TrailingRule.None(),
            new TradePlan.Invalidation.None(),
            5);
    assertThat(PaperPlanSelection.maxShares(order, narrowerStop)).isEqualTo(9);
  }
}
