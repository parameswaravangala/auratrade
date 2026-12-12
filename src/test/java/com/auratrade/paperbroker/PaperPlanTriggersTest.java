package com.auratrade.paperbroker;

import static com.auratrade.paperbroker.PaperPlanTriggers.Observation.LIVE_TRADE;
import static com.auratrade.paperbroker.PaperPlanTriggers.Observation.SESSION_OPEN;
import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.strategy.PlanExecutor.ExitReason;
import com.auratrade.strategy.TradePlan;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class PaperPlanTriggersTest {
  private final TradePlan plan =
      new TradePlan(
          new TradePlan.Entry(TradePlan.EntryType.BUY_STOP, price("100"), price("103"), 2),
          price("95"),
          "support",
          List.of(
              new TradePlan.Target(price("1"), price("0.5")),
              new TradePlan.Target(price("2"), price("0.5"))),
          new TradePlan.TrailingRule.None(),
          new TradePlan.Invalidation.CloseBelow(price("98"), "close below support"),
          10);

  @Test
  void entryUsesTheSelectedObservationAndHonorsTheCapAfterSlippage() {
    assertThat(PaperPlanTriggers.entry(plan.entry(), LIVE_TRADE, price("99"), 10)).isEmpty();
    assertThat(PaperPlanTriggers.entry(plan.entry(), LIVE_TRADE, price("103"), 10)).isEmpty();
    var entry = PaperPlanTriggers.entry(plan.entry(), LIVE_TRADE, price("100"), 10).orElseThrow();
    assertThat(entry).isEqualByComparingTo("100.10");

    var nextOpen =
        new TradePlan.Entry(TradePlan.EntryType.NEXT_OPEN, price("100"), price("103"), 1);
    assertThat(PaperPlanTriggers.entry(nextOpen, LIVE_TRADE, price("101"), 10)).isEmpty();
    assertThat(PaperPlanTriggers.entry(nextOpen, SESSION_OPEN, price("101"), 10)).isPresent();
  }

  @Test
  void stopPricesUseTheObservedGapAndSellOnlyTheRemainingShares() {
    assertThat(PaperPlanTriggers.stop(plan.stop(), LIVE_TRADE, price("95.01"), 10, 3)).isEmpty();
    var stop = PaperPlanTriggers.stop(plan.stop(), SESSION_OPEN, price("92"), 10, 3).orElseThrow();
    assertThat(stop.reason()).isEqualTo(ExitReason.STOP_GAP);
    assertThat(stop.fillPrice()).isEqualByComparingTo("91.908");
    assertThat(stop.quantity()).isEqualTo(3);
  }

  @Test
  void targetsHonorTheirLimitsAndRoundCumulativeQuantity() {
    assertThat(PaperPlanTriggers.target(plan, 0, LIVE_TRADE, price("105"), 10, 5, 5)).isEmpty();
    var first =
        PaperPlanTriggers.target(plan, 0, LIVE_TRADE, price("105.2"), 10, 5, 5).orElseThrow();
    assertThat(first.conditionPrice()).isEqualByComparingTo("105");
    assertThat(first.quantity()).isEqualTo(2);
    var next = PaperPlanTriggers.target(plan, 1, LIVE_TRADE, price("111"), 10, 5, 3).orElseThrow();
    assertThat(next.quantity()).isEqualTo(3);
  }

  @Test
  void dailyInvalidationRequiresTheCloseToBeStrictlyBelowTheLevel() {
    assertThat(PaperPlanTriggers.invalidatedOnClose(plan.invalidation(), price("98"))).isFalse();
    assertThat(PaperPlanTriggers.invalidatedOnClose(plan.invalidation(), price("97.99"))).isTrue();
  }

  private static BigDecimal price(String value) {
    return new BigDecimal(value);
  }
}
