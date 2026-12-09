package com.auratrade.intelligence;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.strategy.TradePlan;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class SwingMarketObservationPolicyTest {
  private static final Instant START = Instant.parse("2026-01-06T03:45:00Z");
  private static final Instant END = Instant.parse("2026-01-06T10:00:00Z");

  @Test
  void buyStopRespectsTriggerAndNoChaseLimit() {
    assertThat(trade("99.99")).isEqualTo(SwingMarketObservationPolicy.Decision.NO_CHANGE);
    assertThat(trade("100")).isEqualTo(SwingMarketObservationPolicy.Decision.TRIGGERED);
    assertThat(trade("103")).isEqualTo(SwingMarketObservationPolicy.Decision.TRIGGERED);
    assertThat(trade("103.01")).isEqualTo(SwingMarketObservationPolicy.Decision.ABOVE_ENTRY_CAP);
  }

  @Test
  void closeBelowInvalidationIsStrictAndCloseNeverProvesEntry() {
    assertThat(close("94.99")).isEqualTo(SwingMarketObservationPolicy.Decision.INVALIDATED);
    assertThat(close("95")).isEqualTo(SwingMarketObservationPolicy.Decision.NO_CHANGE);
    assertThat(close("101")).isEqualTo(SwingMarketObservationPolicy.Decision.NO_CHANGE);
  }

  @Test
  void nextOpenRequiresExactFirstEligibleOpeningObservation() {
    var plan = plan(TradePlan.EntryType.NEXT_OPEN);
    assertThat(
            assess(
                plan,
                observation(SwingMarketObservationPolicy.Kind.SESSION_OPEN, START, "99", true),
                START,
                true))
        .isEqualTo(SwingMarketObservationPolicy.Decision.TRIGGERED);
    assertThat(
            assess(
                plan,
                observation(SwingMarketObservationPolicy.Kind.TRADE, START, "99", true),
                START,
                true))
        .isEqualTo(SwingMarketObservationPolicy.Decision.UNASSESSABLE);
    assertThat(
            assess(
                plan,
                observation(
                    SwingMarketObservationPolicy.Kind.SESSION_OPEN,
                    START.plusSeconds(1),
                    "99",
                    true),
                START.plusSeconds(1),
                true))
        .isEqualTo(SwingMarketObservationPolicy.Decision.UNASSESSABLE);
  }

  @Test
  void missingUnverifiedIncompleteAndOldObservationsAreStale() {
    var plan = plan(TradePlan.EntryType.BUY_STOP);
    var valid = observation(SwingMarketObservationPolicy.Kind.TRADE, START, "101", true);
    assertThat(assess(plan, null, START, true))
        .isEqualTo(SwingMarketObservationPolicy.Decision.STALE);
    assertThat(assess(plan, valid, START, false))
        .isEqualTo(SwingMarketObservationPolicy.Decision.STALE);
    assertThat(assess(plan, valid, START.plusSeconds(121), true))
        .isEqualTo(SwingMarketObservationPolicy.Decision.STALE);
    assertThat(
            assess(
                plan,
                observation(SwingMarketObservationPolicy.Kind.TRADE, START, "101", false),
                START,
                true))
        .isEqualTo(SwingMarketObservationPolicy.Decision.STALE);
  }

  @Test
  void futureBeforeStartAndAtExpiryObservationsAreRejected() {
    var plan = plan(TradePlan.EntryType.BUY_STOP);
    assertThat(
            assess(
                plan,
                observation(
                    SwingMarketObservationPolicy.Kind.TRADE, START.plusSeconds(1), "101", true),
                START,
                true))
        .isEqualTo(SwingMarketObservationPolicy.Decision.UNASSESSABLE);
    assertThat(
            assess(
                plan,
                observation(
                    SwingMarketObservationPolicy.Kind.TRADE, START.minusSeconds(1), "101", true),
                START,
                true))
        .isEqualTo(SwingMarketObservationPolicy.Decision.UNASSESSABLE);
    assertThat(
            assess(
                plan,
                observation(SwingMarketObservationPolicy.Kind.TRADE, END, "101", true),
                END,
                true))
        .isEqualTo(SwingMarketObservationPolicy.Decision.UNASSESSABLE);
  }

  private static SwingMarketObservationPolicy.Decision trade(String price) {
    return assess(
        plan(TradePlan.EntryType.BUY_STOP),
        observation(SwingMarketObservationPolicy.Kind.TRADE, START, price, true),
        START,
        true);
  }

  private static SwingMarketObservationPolicy.Decision close(String price) {
    Instant beforeEnd = END.minusSeconds(1);
    return assess(
        plan(TradePlan.EntryType.BUY_STOP),
        observation(SwingMarketObservationPolicy.Kind.DAILY_CLOSE, beforeEnd, price, true),
        beforeEnd,
        true);
  }

  private static SwingMarketObservationPolicy.Decision assess(
      TradePlan plan,
      SwingMarketObservationPolicy.Observation observation,
      Instant now,
      boolean coverage) {
    return SwingMarketObservationPolicy.assess(
        plan, START, END, now, Duration.ofMinutes(2), observation, coverage);
  }

  private static SwingMarketObservationPolicy.Observation observation(
      SwingMarketObservationPolicy.Kind kind, Instant time, String price, boolean verified) {
    return new SwingMarketObservationPolicy.Observation(
        kind, time, new BigDecimal(price), verified);
  }

  private static TradePlan plan(TradePlan.EntryType type) {
    return new TradePlan(
        new TradePlan.Entry(type, new BigDecimal("100"), new BigDecimal("103"), 1),
        new BigDecimal("90"),
        "fixture",
        List.of(new TradePlan.Target(BigDecimal.ONE, BigDecimal.ONE)),
        new TradePlan.TrailingRule.None(),
        new TradePlan.Invalidation.CloseBelow(new BigDecimal("95"), "fixture"),
        5);
  }
}
