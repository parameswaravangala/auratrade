package com.auratrade.backtest;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.function.UnaryOperator;

/** Shared risk budget, position cap and cash-constrained whole-share sizing. */
public final class PositionSizing {
  private PositionSizing() {}

  public static long wholeShares(
      BigDecimal riskPerShare,
      BigDecimal price,
      BigDecimal equity,
      BigDecimal cash,
      BigDecimal riskFraction,
      BigDecimal positionFraction,
      UnaryOperator<BigDecimal> buyCost,
      MathContext mc) {
    if (riskPerShare.signum() <= 0
        || price.signum() <= 0
        || equity.signum() <= 0
        || cash.signum() <= 0) return 0;
    long byRisk =
        equity
            .multiply(riskFraction, mc)
            .divide(riskPerShare, mc)
            .setScale(0, RoundingMode.DOWN)
            .longValueExact();
    long byCap =
        equity
            .multiply(positionFraction, mc)
            .divide(price, mc)
            .setScale(0, RoundingMode.DOWN)
            .longValueExact();
    long qty = Math.min(byRisk, byCap);
    qty = Math.min(qty, cash.divide(price, mc).setScale(0, RoundingMode.DOWN).longValueExact());
    while (qty > 0) {
      BigDecimal value = price.multiply(BigDecimal.valueOf(qty), mc);
      if (value.add(buyCost.apply(value)).compareTo(cash) <= 0) break;
      qty--;
    }
    return Math.max(qty, 0);
  }
}
