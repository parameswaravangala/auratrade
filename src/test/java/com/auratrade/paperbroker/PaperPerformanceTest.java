package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.paperbroker.PaperPerformance.Criterion;
import com.auratrade.paperbroker.PaperPerformance.Status;
import com.auratrade.paperbroker.PaperPerformance.Thresholds;
import com.auratrade.paperbroker.PaperRepository.Account;
import com.auratrade.paperbroker.PaperRepository.EquityPoint;
import com.auratrade.paperbroker.PaperRepository.Order;
import com.auratrade.paperbroker.PaperRepository.Trade;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PaperPerformanceTest {

  private static final LocalDate START = LocalDate.of(2026, 11, 26);

  private static Account account() {
    return new Account(
        1,
        "rs-1",
        "relative-strength-leaders",
        new BigDecimal("1000000"),
        new BigDecimal("1000000"),
        10,
        new BigDecimal("0.01"),
        new BigDecimal("0.20"),
        BigDecimal.valueOf(3),
        120,
        true,
        5,
        "criteria",
        START,
        true,
        "ACTIVE");
  }

  private static EquityPoint day(int offset, String equity) {
    return new EquityPoint(START.plusDays(offset), BigDecimal.ZERO, new BigDecimal(equity), 3);
  }

  private static Trade trade(String reason, String net) {
    return new Trade(
        1,
        "S",
        10,
        START,
        BigDecimal.TEN,
        START.plusDays(5),
        BigDecimal.TEN,
        reason,
        4,
        new BigDecimal("30"),
        new BigDecimal(net));
  }

  private static Order order(String status, Instant decidedAt) {
    return new Order(
        1,
        1,
        1,
        "S",
        "BUY",
        10,
        "ENTRY",
        START,
        START.plusDays(1),
        null,
        null,
        null,
        status,
        decidedAt,
        decidedAt == null ? null : "tester",
        null,
        null,
        null,
        null,
        null,
        null,
        Instant.parse("2026-11-27T03:45:00Z"),
        false,
        null,
        null);
  }

  private static Map<LocalDate, BigDecimal> nifty() {
    return Map.of(
        START.minusDays(1),
        new BigDecimal("26000"),
        START,
        new BigDecimal("25000"),
        START.plusDays(1),
        new BigDecimal("25500"),
        START.plusDays(2),
        new BigDecimal("25250"));
  }

  private static Criterion criterion(PaperPerformance.Performance p, String id) {
    return p.criteria().stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow();
  }

  @Test
  void comparesWithNiftyFromTheStartDateClose() {
    var p =
        PaperPerformance.compute(
            account(),
            List.of(day(0, "1000000"), day(1, "1040000"), day(2, "1020000")),
            List.of(),
            List.of(),
            nifty(),
            START.plusDays(3),
            Thresholds.STANDARD);
    var s = p.summary();
    assertThat(s.returnPct()).isEqualByComparingTo("2.00");
    assertThat(s.niftyReturnPct()).isEqualByComparingTo("1.00"); // 25,000 to 25,250
    assertThat(s.excessPct()).isEqualByComparingTo("1.00");
    // Peak 1,040,000 then 1,020,000.
    assertThat(s.maxDrawdownPct()).isEqualByComparingTo("-1.92");
    assertThat(s.currentDrawdownPct()).isEqualByComparingTo("-1.92");
    assertThat(p.curve()).hasSize(3);
    assertThat(p.curve().get(1).accountIndex()).isEqualByComparingTo("104.00");
    assertThat(p.curve().get(1).niftyIndex()).isEqualByComparingTo("102.00");
    assertThat(criterion(p, "beat-nifty").status()).isEqualTo(Status.IN_PROGRESS);
    assertThat(p.eligible()).isFalse();
  }

  @Test
  void anEmptyAccountStartsAtOneHundredWithABaselinePoint() {
    var p =
        PaperPerformance.compute(
            account(), List.of(), List.of(), List.of(), nifty(), START, Thresholds.STANDARD);
    assertThat(p.curve())
        .singleElement()
        .satisfies(c -> {
          assertThat(c.accountIndex()).isEqualByComparingTo("100");
          assertThat(c.niftyIndex()).isEqualByComparingTo("100");
        });
    assertThat(p.trades().closed()).isZero();
    assertThat(p.trades().winRatePct()).isNull();
    assertThat(criterion(p, "decided-before-open").current()).isEqualTo("no orders yet");
  }

  @Test
  void tradeStatisticsSplitWinsLossesAndExitReasons() {
    var stats =
        PaperPerformance.tradeStats(
            List.of(trade("STOP", "-1000"), trade("TIME", "3000"), trade("STOP", "-500")));
    assertThat(stats.closed()).isEqualTo(3);
    assertThat(stats.wins()).isEqualTo(1);
    assertThat(stats.winRatePct()).isEqualByComparingTo("33.33");
    assertThat(stats.averageWin()).isEqualByComparingTo("3000");
    assertThat(stats.averageLoss()).isEqualByComparingTo("-750");
    assertThat(stats.expectancy()).isEqualByComparingTo("500");
    assertThat(stats.profitFactor()).isEqualByComparingTo("2.00");
    assertThat(stats.costs()).isEqualByComparingTo("90");
    assertThat(stats.byExitReason())
        .extracting(PaperPerformance.ReasonStats::reason, PaperPerformance.ReasonStats::trades)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("STOP", 2),
            org.assertj.core.groups.Tuple.tuple("TIME", 1));
  }

  @Test
  void aBreachedDrawdownOrAnExpiredOrderFailsItsCriterionAtOnce() {
    var p =
        PaperPerformance.compute(
            account(),
            List.of(day(0, "1000000"), day(1, "700000")),
            List.of(),
            List.of(
                order("FILLED", Instant.parse("2026-11-26T16:00:00Z")),
                order("EXPIRED", null),
                order("PROPOSED", null)),
            nifty(),
            START.plusDays(2),
            Thresholds.STANDARD);
    assertThat(criterion(p, "drawdown").status()).isEqualTo(Status.NOT_MET);
    var decided = criterion(p, "decided-before-open");
    assertThat(decided.status()).isEqualTo(Status.NOT_MET);
    assertThat(decided.current()).isEqualTo("1 of 2 decided in time, 1 expired or late");
    assertThat(criterion(p, "beat-nifty").status()).isEqualTo(Status.BEHIND);
  }

  @Test
  void theBacktestCriterionIsNeverShownAsMet() {
    var p =
        PaperPerformance.compute(
            account(),
            List.of(day(0, "1000000"), day(400, "1500000")),
            List.of(),
            List.of(),
            Map.of(START, new BigDecimal("25000"), START.plusDays(400), new BigDecimal("26000")),
            START.plusDays(400),
            new Thresholds(12, 0, new BigDecimal("-25")));
    assertThat(criterion(p, "duration").status()).isEqualTo(Status.MET);
    assertThat(criterion(p, "beat-nifty").status()).isEqualTo(Status.MET);
    assertThat(criterion(p, "drawdown").status()).isEqualTo(Status.MET);
    assertThat(criterion(p, "backtest").status()).isEqualTo(Status.NOT_MEASURED);
    assertThat(p.eligible()).isFalse();
  }

  @Test
  void aTradingSettingsChangeRestartsTheGoLiveClockAndSplitsTheResults() {
    // Version 2 starts on day 2: 1,040,000 at the day-1 close is its baseline.
    var p =
        PaperPerformance.computeVersioned(
            account(),
            List.of(day(0, "1000000"), day(1, "1040000"), day(2, "1020000")),
            List.of(trade("STOP", "-500")),
            List.of(),
            nifty(),
            START.plusDays(3),
            Thresholds.STANDARD,
            List.of(
                new PaperPerformance.VersionStart(1, START, "settings at opening"),
                new PaperPerformance.VersionStart(2, START.plusDays(2), "tighter stop"),
                new PaperPerformance.VersionStart(3, START.plusDays(9), "pending")));

    assertThat(p.summary().returnPct()).isEqualByComparingTo("2.00"); // the whole account
    assertThat(p.goLiveFrom()).isEqualTo(START.plusDays(2));
    assertThat(criterion(p, "duration").target())
        .contains(START.plusDays(2).plusMonths(12).toString());
    assertThat(criterion(p, "trades").current()).isEqualTo("0 closed");
    assertThat(p.versions()).hasSize(2);
    var v1 = p.versions().get(0);
    assertThat(v1.until()).isEqualTo(START.plusDays(2));
    assertThat(v1.returnPct()).isEqualByComparingTo("4.00");
    assertThat(v1.closedTrades()).isEqualTo(1);
    var v2 = p.versions().get(1);
    assertThat(v2.until()).isNull();
    assertThat(v2.sessions()).isEqualTo(1);
    assertThat(v2.returnPct()).isEqualByComparingTo("-1.92");
  }

  @Test
  void aVersionReplacedBeforeAResetStartGetsNoWindow() {
    // ADR 0085: the account was reset to start on START; versions 1 and 2 began earlier, and
    // version 2 is the one in effect from the start. Version 1 never traded on this record.
    var p =
        PaperPerformance.computeVersioned(
            account(),
            List.of(day(0, "1000000"), day(1, "1010000"), day(2, "1030000")),
            List.of(),
            List.of(),
            nifty(),
            START.plusDays(3),
            Thresholds.STANDARD,
            List.of(
                new PaperPerformance.VersionStart(1, START.minusDays(10), "settings at opening"),
                new PaperPerformance.VersionStart(2, START.minusDays(3), "radar"),
                new PaperPerformance.VersionStart(3, START.plusDays(2), "tighter stop")));

    assertThat(p.versions()).extracting(v -> v.version()).containsExactly(2, 3);
    assertThat(p.versions().get(0).from()).isEqualTo(START);
    assertThat(p.versions().get(0).until()).isEqualTo(START.plusDays(2));
    assertThat(p.goLiveFrom()).isEqualTo(START.plusDays(2));
  }

  @Test
  void aResetWithOneVersionInEffectReadsAsOneVersion() {
    var p =
        PaperPerformance.computeVersioned(
            account(),
            List.of(day(0, "1000000")),
            List.of(),
            List.of(),
            nifty(),
            START.plusDays(1),
            Thresholds.STANDARD,
            List.of(
                new PaperPerformance.VersionStart(1, START.minusDays(10), "settings at opening"),
                new PaperPerformance.VersionStart(2, START.minusDays(3), "radar")));
    assertThat(p.goLiveFrom()).isEqualTo(START);
    assertThat(p.versions()).isEmpty();
  }

  @Test
  void oneVersionReadsAsBefore() {
    var p =
        PaperPerformance.computeVersioned(
            account(),
            List.of(day(0, "1000000")),
            List.of(),
            List.of(),
            nifty(),
            START.plusDays(1),
            Thresholds.STANDARD,
            List.of(new PaperPerformance.VersionStart(1, START, "settings at opening")));
    assertThat(p.goLiveFrom()).isEqualTo(START);
    assertThat(p.versions()).isEmpty();
  }
}
