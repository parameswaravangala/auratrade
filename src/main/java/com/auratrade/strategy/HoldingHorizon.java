package com.auratrade.strategy;

import java.util.Objects;

/**
 * The holding period a strategy intends, in a unit that suits its style (minutes for intraday,
 * sessions for swing). Descriptive: the strategy's own exit rules decide when a trade ends.
 *
 * @param min shortest intended hold, at least 1
 * @param max longest intended hold, at least {@code min}
 */
public record HoldingHorizon(Unit unit, int min, int max) {

  public enum Unit {
    MINUTES,
    SESSIONS,
    WEEKS,
    MONTHS
  }

  public HoldingHorizon {
    Objects.requireNonNull(unit, "unit");
    if (min < 1) {
      throw new IllegalArgumentException("min must be at least 1: " + min);
    }
    if (max < min) {
      throw new IllegalArgumentException("max " + max + " is below min " + min);
    }
  }

  public static HoldingHorizon sessions(int min, int max) {
    return new HoldingHorizon(Unit.SESSIONS, min, max);
  }

  public static HoldingHorizon minutes(int min, int max) {
    return new HoldingHorizon(Unit.MINUTES, min, max);
  }

  @Override
  public String toString() {
    return min + "-" + max + " " + unit;
  }
}
