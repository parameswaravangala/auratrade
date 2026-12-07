package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.backtest.CostModel;
import com.auratrade.marketdata.Candle;
import com.auratrade.paperbroker.PaperRepository.Account;
import com.auratrade.paperbroker.PaperRepository.Order;
import com.auratrade.paperbroker.PaperRepository.Position;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DecisionBriefTest {

  private static final LocalDate SIGNAL = LocalDate.of(2026, 12, 2);
  private static final LocalDate FILL = LocalDate.of(2026, 12, 3);
  private static final Instant DEADLINE = Instant.parse("2026-12-03T03:45:00Z");

  private static Account account(String cash, int maxPositions) {
    return new Account(
        1,
        "rs-1",
        "relative-strength-leaders",
        new BigDecimal("1000000"),
        new BigDecimal(cash),
        maxPositions,
        new BigDecimal("0.01"),
        new BigDecimal("0.20"),
        BigDecimal.valueOf(3),
        120,
        true,
        5,
        "criteria",
        LocalDate.of(2026, 11, 26),
        true,
        "ACTIVE");
  }

  private static Order order(
      long id, long instrument, String side, long qty, String ref, String stop) {
    return new Order(
        id,
        1,
        instrument,
        "S" + instrument,
        side,
        qty,
        side.equals("BUY") ? "ENTRY" : "STOP",
        SIGNAL,
        FILL,
        stop == null ? null : new BigDecimal(stop),
        null,
        null,
        "PROPOSED",
        null,
        null,
        null,
        null,
        null,
        ref == null ? null : new BigDecimal(ref),
        null,
        null,
        DEADLINE,
        false,
        null,
        null);
  }

  private static Position position(long instrument, long qty, String entry, String stop) {
    return new Position(
        1,
        instrument,
        "S" + instrument,
        qty,
        new BigDecimal(entry),
        LocalDate.of(2026, 11, 27),
        new BigDecimal("20"),
        new BigDecimal(stop),
        4);
  }

  private static DecisionBrief.Market market(String close, String avgTraded) {
    return new DecisionBrief.Market(
        SIGNAL, new BigDecimal(close), avgTraded == null ? null : new BigDecimal(avgTraded));
  }

  @Test
  void totalsAssumeEveryOrderIsApproved() {
    var brief =
        DecisionBrief.compute(
            account("500000", 3),
            List.of(position(10, 100, "1000", "900"), position(11, 50, "2000", "1800")),
            List.of(order(1, 10, "SELL", 100, "950", null), order(2, 12, "BUY", 200, "500", "450")),
            Map.of(
                10L, market("950", "100000000"),
                11L, market("2100", "100000000"),
                12L, market("500", "100000000")),
            CostModel.free(),
            SIGNAL);

    // Equity: 500,000 cash + 100 x 950 + 50 x 2,100.
    assertThat(brief.equity()).isEqualByComparingTo("700000");
    var t = brief.totals();
    assertThat(t.buyValue()).isEqualByComparingTo("100000");
    assertThat(t.sellValue()).isEqualByComparingTo("95000");
    assertThat(t.riskAdded()).isEqualByComparingTo("10000"); // 200 x (500 - 450)
    assertThat(t.riskAddedPctOfEquity()).isEqualByComparingTo("1.43");
    assertThat(t.cashAfter()).isEqualByComparingTo("495000");
    assertThat(t.positionsNow()).isEqualTo(2);
    assertThat(t.positionsAfter()).isEqualTo(2); // one sold, one bought
    assertThat(brief.fillDate()).isEqualTo(FILL);
    assertThat(brief.decideBy()).isEqualTo(DEADLINE);
    assertThat(brief.warnings()).isEmpty();
  }

  private static Order approved(long id, long instrument, long qty, String ref, String stop) {
    Order o = order(id, instrument, "BUY", qty, ref, stop);
    return new Order(
        o.id(),
        o.accountId(),
        o.instrumentId(),
        o.symbol(),
        o.side(),
        o.quantity(),
        o.reason(),
        o.signalDate(),
        o.fillDate(),
        o.stopPrice(),
        o.score(),
        o.detail(),
        "APPROVED",
        Instant.parse("2026-12-02T16:00:00Z"),
        "tester",
        null,
        null,
        null,
        o.referencePrice(),
        qty - 10,
        null,
        Instant.parse("2026-12-03T03:00:00Z"),
        false,
        null,
        null);
  }

  @Test
  void approvedOrdersWaitingToFillStillCountInTheTotals() {
    var brief =
        DecisionBrief.compute(
            account("500000", 5),
            List.of(),
            // 200 approved as 190 shares, plus one still proposed.
            List.of(approved(1, 12, 200, "500", "450"), order(2, 13, "BUY", 100, "100", "90")),
            Map.of(12L, market("500", "100000000"), 13L, market("100", "100000000")),
            CostModel.free(),
            SIGNAL);
    var t = brief.totals();
    assertThat(t.approved()).isEqualTo(1);
    assertThat(t.buys()).isEqualTo(2);
    assertThat(t.buyValue()).isEqualByComparingTo("105000"); // 190 x 500 + 100 x 100
    assertThat(t.cashAfter()).isEqualByComparingTo("395000");
    assertThat(t.positionsAfter()).isEqualTo(2);
    assertThat(brief.orders())
        .extracting(DecisionBrief.OrderLine::status)
        .containsExactly("APPROVED", "PROPOSED");
    // The deadline comes from the order still waiting for a decision, not the approved one.
    assertThat(brief.decideBy()).isEqualTo(DEADLINE);
  }

  @Test
  void onlyApprovedOrdersLeftShowNoDeadlineButKeepTheirTotals() {
    var brief =
        DecisionBrief.compute(
            account("500000", 5),
            List.of(),
            List.of(approved(1, 12, 200, "500", "450")),
            Map.of(12L, market("500", "100000000")),
            CostModel.free(),
            SIGNAL);
    assertThat(brief.decideBy()).isNull();
    assertThat(brief.totals().positionsAfter()).isEqualTo(1);
    assertThat(brief.totals().cashAfter()).isEqualByComparingTo("405000");
  }

  @Test
  void costsComeOutOfCashAfter() {
    var brief =
        DecisionBrief.compute(
            account("500000", 5),
            List.of(),
            List.of(order(2, 12, "BUY", 200, "500", "450")),
            Map.of(12L, market("500", "100000000")),
            CostModel.zerodhaDelivery(),
            SIGNAL);
    var t = brief.totals();
    assertThat(t.estimatedCosts()).isPositive();
    assertThat(t.cashAfter())
        .isEqualByComparingTo(new BigDecimal("400000").subtract(t.estimatedCosts()));
  }

  @Test
  void flagsShortCashAndTooManyPositions() {
    var brief =
        DecisionBrief.compute(
            account("50000", 1),
            List.of(position(10, 10, "1000", "900")),
            List.of(order(2, 12, "BUY", 200, "500", "450")),
            Map.of(10L, market("1000", "100000000"), 12L, market("500", "100000000")),
            CostModel.free(),
            SIGNAL);
    assertThat(brief.warnings())
        .extracting(DecisionBrief.Warning::code)
        .containsExactly("CASH_SHORT", "OVER_SLOTS");
    assertThat(brief.totals().cashAfter()).isEqualByComparingTo("-50000");
  }

  @Test
  void flagsAnOrderLargeAgainstTradedValue() {
    var brief =
        DecisionBrief.compute(
            account("500000", 5),
            List.of(),
            List.of(order(2, 12, "BUY", 200, "500", "450")),
            // 100,000 order against 5,000,000 a day: 2%, above the 1% line.
            Map.of(12L, market("500", "5000000")),
            CostModel.free(),
            SIGNAL);
    var line = brief.orders().getFirst();
    assertThat(line.pctOfTradedValue()).isEqualByComparingTo("2.00");
    assertThat(line.large()).isTrue();
    assertThat(brief.warnings())
        .extracting(DecisionBrief.Warning::code)
        .containsExactly("LARGE_VS_TRADED_VALUE");
  }

  @Test
  void positionsShowDistanceToStopClosestFirstAndMarkProposedExits() {
    var brief =
        DecisionBrief.compute(
            account("500000", 5),
            List.of(position(10, 100, "1000", "900"), position(11, 50, "2000", "1980")),
            List.of(order(1, 11, "SELL", 50, "2000", null)),
            Map.of(10L, market("1000", "100000000"), 11L, market("2000", "100000000")),
            CostModel.free(),
            SIGNAL);
    assertThat(brief.positions())
        .extracting(DecisionBrief.PositionLine::symbol)
        .containsExactly("S11", "S10");
    var first = brief.positions().getFirst();
    assertThat(first.distanceToStopPct()).isEqualByComparingTo("1.00");
    assertThat(first.exitProposed()).isTrue();
    assertThat(first.unrealisedPnl()).isEqualByComparingTo("-20"); // flat, less entry costs
    assertThat(brief.positions().get(1).exitProposed()).isFalse();
  }

  @Test
  void aHoldingWithoutBarsIsValuedAtEntryAndReported() {
    var brief =
        DecisionBrief.compute(
            account("0", 5),
            List.of(position(10, 100, "1000", "900")),
            List.of(),
            Map.of(),
            CostModel.free(),
            SIGNAL);
    assertThat(brief.equity()).isEqualByComparingTo("100000");
    assertThat(brief.positions().getFirst().distanceToStopPct()).isNull();
    assertThat(brief.warnings())
        .extracting(DecisionBrief.Warning::code)
        .containsExactly("NO_CLOSE");
  }

  @Test
  void marketAveragesTheLastTwentyBarsOnly() {
    List<Candle> bars = new ArrayList<>();
    for (int i = 0; i < 25; i++) {
      // The first five bars trade far more; they must not count.
      long volume = i < 5 ? 1_000_000 : 1_000;
      bars.add(
          Candle.daily(
              SIGNAL.minusDays(25 - i),
              BigDecimal.TEN,
              BigDecimal.TEN,
              BigDecimal.TEN,
              BigDecimal.TEN,
              volume));
    }
    var m = DecisionBrief.market(bars);
    assertThat(m.avgTradedValue()).isEqualByComparingTo("10000");
    assertThat(m.lastClose()).isEqualByComparingTo("10");
    assertThat(DecisionBrief.market(bars.subList(0, 19)).avgTradedValue()).isNull();
  }
}
