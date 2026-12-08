package com.auratrade.intelligence;

import com.auratrade.strategy.TradePlan;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Pure decision policy for verified, chronological market observations; no fills or persistence.
 */
final class SwingMarketObservationPolicy {
  enum Kind {
    TRADE,
    SESSION_OPEN,
    DAILY_CLOSE
  }

  enum Decision {
    NO_CHANGE,
    TRIGGERED,
    INVALIDATED,
    STALE,
    ABOVE_ENTRY_CAP,
    UNASSESSABLE
  }

  record Observation(Kind kind, Instant time, BigDecimal price, boolean verified) {
    Observation {
      Objects.requireNonNull(kind);
      Objects.requireNonNull(time);
      Objects.requireNonNull(price);
      if (price.signum() <= 0) {
        throw new IllegalArgumentException("nonpositive price");
      }
    }
  }

  private SwingMarketObservationPolicy() {}

  /**
   * Caller must establish instrument/provider identity, uninterrupted chronological coverage,
   * trading-session membership, and point-in-time availability before invoking this policy. A daily
   * close may invalidate but never proves an earlier intraday entry.
   */
  static Decision assess(
      TradePlan plan,
      Instant entryStart,
      Instant validUntil,
      Instant now,
      Duration maximumAge,
      Observation observation,
      boolean completeCoverage) {
    Objects.requireNonNull(plan);
    Objects.requireNonNull(entryStart);
    Objects.requireNonNull(validUntil);
    Objects.requireNonNull(now);
    Objects.requireNonNull(maximumAge);
    if (!entryStart.isBefore(validUntil) || maximumAge.isNegative()) {
      throw new IllegalArgumentException("invalid observation window");
    }
    if (observation == null || !completeCoverage || !observation.verified()) {
      return Decision.STALE;
    }
    Instant time = observation.time();
    if (time.isAfter(now) || time.isBefore(entryStart) || !time.isBefore(validUntil)) {
      return Decision.UNASSESSABLE;
    }
    if (Duration.between(time, now).compareTo(maximumAge) > 0) {
      return Decision.STALE;
    }
    BigDecimal price = observation.price();
    if (observation.kind() == Kind.DAILY_CLOSE) {
      if (plan.invalidation() instanceof TradePlan.Invalidation.CloseBelow rule
          && price.compareTo(rule.level()) < 0) {
        return Decision.INVALIDATED;
      }
      return Decision.NO_CHANGE;
    }
    if (plan.entry().type() == TradePlan.EntryType.NEXT_OPEN) {
      // NEXT_OPEN needs the exact first eligible session open, not a later quote.
      if (observation.kind() != Kind.SESSION_OPEN || !time.equals(entryStart)) {
        return Decision.UNASSESSABLE;
      }
    } else if (price.compareTo(plan.entry().trigger()) < 0) {
      return Decision.NO_CHANGE;
    }
    if (price.compareTo(plan.entry().maxPrice()) > 0) {
      return Decision.ABOVE_ENTRY_CAP;
    }
    if (price.compareTo(plan.stop()) <= 0) {
      return Decision.UNASSESSABLE;
    }
    return Decision.TRIGGERED;
  }
}
