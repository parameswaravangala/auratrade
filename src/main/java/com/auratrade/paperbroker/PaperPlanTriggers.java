package com.auratrade.paperbroker;

import com.auratrade.strategy.PlanExecutor.ExitReason;
import com.auratrade.strategy.TradePlan;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

/**
 * Price rules for a paper plan already authorized by the account. Evidence checks precede these
 * rules.
 */
final class PaperPlanTriggers {
  enum Observation {
    SESSION_OPEN,
    LIVE_TRADE
  }

  record Exit(ExitReason reason, BigDecimal conditionPrice, BigDecimal fillPrice, long quantity) {}

  private PaperPlanTriggers() {}

  static Optional<BigDecimal> entry(
      TradePlan.Entry rule, Observation observation, BigDecimal price, int slippageBps) {
    boolean triggered =
        switch (rule.type()) {
          case NEXT_OPEN -> observation == Observation.SESSION_OPEN;
          case BUY_STOP -> price.compareTo(rule.trigger()) >= 0;
        };
    if (!triggered) {
      return Optional.empty();
    }
    BigDecimal fill = executionPrice(price, slippageBps);
    return fill.compareTo(rule.maxPrice()) <= 0 ? Optional.of(fill) : Optional.empty();
  }

  static Optional<Exit> stop(
      BigDecimal stop,
      Observation observation,
      BigDecimal price,
      int slippageBps,
      long openQuantity) {
    if (openQuantity <= 0 || price.compareTo(stop) > 0) {
      return Optional.empty();
    }
    return Optional.of(
        new Exit(
            observation == Observation.SESSION_OPEN ? ExitReason.STOP_GAP : ExitReason.STOP,
            stop,
            executionPrice(price, -slippageBps),
            openQuantity));
  }

  static Optional<Exit> target(
      TradePlan plan,
      int targetIndex,
      Observation observation,
      BigDecimal price,
      int slippageBps,
      long entryQuantity,
      long openQuantity) {
    var rule = plan.targets().get(targetIndex);
    BigDecimal limit = plan.targetPrice(rule);
    BigDecimal fill = executionPrice(price, -slippageBps);
    if (openQuantity <= 0 || fill.compareTo(limit) < 0) {
      return Optional.empty();
    }
    BigDecimal cumulative = BigDecimal.ZERO;
    long previousQuantity = 0;
    for (int i = 0; i <= targetIndex; i++) {
      cumulative = cumulative.add(plan.targets().get(i).fraction());
      if (i < targetIndex) {
        previousQuantity = shares(entryQuantity, cumulative);
      }
    }
    long quantity = Math.min(openQuantity, shares(entryQuantity, cumulative) - previousQuantity);
    if (quantity <= 0) {
      return Optional.empty();
    }
    return Optional.of(
        new Exit(
            observation == Observation.SESSION_OPEN ? ExitReason.TARGET_GAP : ExitReason.TARGET,
            limit,
            fill,
            quantity));
  }

  static boolean invalidatedOnClose(TradePlan.Invalidation rule, BigDecimal completedClose) {
    return rule instanceof TradePlan.Invalidation.CloseBelow condition
        && completedClose.compareTo(condition.level()) < 0;
  }

  private static long shares(long baseQuantity, BigDecimal fraction) {
    return fraction
        .multiply(BigDecimal.valueOf(baseQuantity))
        .setScale(0, RoundingMode.FLOOR)
        .longValueExact();
  }

  static BigDecimal executionPrice(BigDecimal price, int signedBps) {
    return price
        .multiply(BigDecimal.ONE.add(BigDecimal.valueOf(signedBps).movePointLeft(4)))
        .setScale(4, RoundingMode.HALF_UP);
  }
}
