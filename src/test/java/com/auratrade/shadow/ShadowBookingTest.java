package com.auratrade.shadow;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.backtest.GateRunService.ForwardDay;
import com.auratrade.backtest.GateRunService.ForwardTrade;
import com.auratrade.shadow.ShadowBooking.DriftKind;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class ShadowBookingTest {

  private static final LocalDate D1 = LocalDate.of(2026, 12, 7);
  private static final LocalDate D2 = LocalDate.of(2026, 12, 8);

  private static ForwardTrade trade(String symbol, String entryPrice, String net) {
    return new ForwardTrade(
        symbol,
        D1,
        D2,
        new BigDecimal(entryPrice),
        100,
        D2.plusDays(10),
        "STOP",
        6,
        new BigDecimal(net));
  }

  private static ForwardDay day(LocalDate d, String equity, int positions) {
    return new ForwardDay(d, new BigDecimal(equity), positions);
  }

  @Test
  void aFirstReplayBooksEverything() {
    var plan =
        ShadowBooking.reconcile(
            List.of(),
            List.of(),
            List.of(trade("AAA", "100.5", "-1200")),
            List.of(day(D1, "1000000", 0), day(D2, "999000", 1)));
    assertThat(plan.newTrades()).hasSize(1);
    assertThat(plan.newDays()).hasSize(2);
    assertThat(plan.drift()).isEmpty();
  }

  @Test
  void anIdenticalReplayBooksNothingEvenWithMorePriceDecimalsThanStored() {
    // The simulator's entry price has more decimals than NUMERIC(18,4) keeps; the stored row reads
    // back rounded. That must not look like a changed trade.
    ForwardTrade stored = trade("AAA", "53.3299", "-1200.00");
    ForwardTrade replayed = trade("AAA", "53.329901625", "-1199.996");
    var plan =
        ShadowBooking.reconcile(
            List.of(stored),
            List.of(day(D1, "1000000.00", 0)),
            List.of(replayed),
            List.of(day(D1, "1000000.004", 0), day(D2, "999000", 1)));
    assertThat(plan.newTrades()).isEmpty();
    assertThat(plan.newDays()).extracting(ForwardDay::date).containsExactly(D2);
    assertThat(plan.drift()).isEmpty();
  }

  @Test
  void aBookedTradeThatReplaysDifferentlyIsDriftAndIsNotRewritten() {
    var plan =
        ShadowBooking.reconcile(
            List.of(trade("AAA", "100.5", "-1200")),
            List.of(),
            List.of(trade("AAA", "100.5", "-900")),
            List.of());
    assertThat(plan.newTrades()).isEmpty();
    assertThat(plan.drift())
        .extracting(ShadowBooking.Drift::kind)
        .containsExactly(DriftKind.TRADE_CHANGED);
  }

  @Test
  void aBookedTradeMissingFromTheReplayIsDrift() {
    var plan =
        ShadowBooking.reconcile(
            List.of(trade("AAA", "100.5", "-1200")), List.of(), List.of(), List.of());
    assertThat(plan.drift())
        .extracting(ShadowBooking.Drift::kind)
        .containsExactly(DriftKind.TRADE_VANISHED);
  }

  @Test
  void equityWithinARupeeIsTheSameButMoreOrOtherPositionsIsDrift() {
    var plan =
        ShadowBooking.reconcile(
            List.of(),
            List.of(day(D1, "1000000.00", 0), day(D2, "999000.00", 1)),
            List.of(),
            List.of(day(D1, "1000000.99", 0), day(D2, "999000.00", 2)));
    assertThat(plan.newDays()).isEmpty();
    assertThat(plan.drift())
        .extracting(ShadowBooking.Drift::kind)
        .containsExactly(DriftKind.EQUITY_CHANGED);
  }

  @Test
  void twoTradesWithTheSameKeyBookTheFirstAndReportTheSecond() {
    var plan =
        ShadowBooking.reconcile(
            List.of(),
            List.of(),
            List.of(trade("AAA", "100.5", "-1200"), trade("AAA", "100.5", "800")),
            List.of());
    assertThat(plan.newTrades()).hasSize(1);
    assertThat(plan.drift()).hasSize(1);
  }
}
