package com.auratrade.paperbroker;

import static com.auratrade.paperbroker.HoldingAdvice.Action.ADD;
import static com.auratrade.paperbroker.HoldingAdvice.Action.EXIT;
import static com.auratrade.paperbroker.HoldingAdvice.Action.HOLD;
import static com.auratrade.paperbroker.HoldingAdvice.Action.REDUCE;
import static com.auratrade.paperbroker.HoldingAdvice.Action.REVIEW;
import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.backtest.CostModel;
import com.auratrade.marketdata.Candle;
import com.auratrade.paperbroker.HoldingAdvice.Advice;
import com.auratrade.paperbroker.HoldingAdvice.Holding;
import com.auratrade.paperbroker.HoldingAdvice.Portfolio;
import com.auratrade.paperbroker.HoldingAdvice.Story;
import com.auratrade.paperbroker.PaperRepository.Account;
import com.auratrade.paperbroker.PaperRepository.Position;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Made-up shares. Equity 1,000,000; risk 1% (10,000); largest position 20% (200,000). */
class HoldingAdviceTest {
  private static final Instant TEN = Instant.parse("2026-12-07T04:30:00Z");
  private static final Story GOOD = story("good", false, TEN);
  private static final Story BAD = story("bad", false, TEN);
  private static final Story UNCLEAR = story("unclear", false, TEN);
  private static final Story GRAVE = story("bad", true, TEN);

  private static Story story(String effect, boolean grave, Instant at) {
    return new Story("ACME", at, "Synthetic " + effect, null, "NSE", effect, grave);
  }

  private static BigDecimal n(String v) {
    return v == null ? null : new BigDecimal(v);
  }

  private static Portfolio portfolio(String equity, String cash, String blocked) {
    Account a =
        new Account(
            1,
            "a",
            "s",
            n("1000000"),
            n(cash),
            10,
            n("0.01"),
            n("0.20"),
            n("3"),
            15,
            false,
            5,
            "test",
            LocalDate.of(2026, 12, 1),
            true,
            "ACTIVE");
    return new Portfolio(a, n(equity), n(cash), blocked);
  }

  private static final Portfolio ROOMY = portfolio("1000000", "500000", null);

  /** 500 shares, now 100, stop 90: 10 at risk per share. */
  private static Holding holding(
      String change, String usual, String traded, String stop, String waiting, Story... stories) {
    return holding(change, usual, traded, stop, waiting, null, false, stories);
  }

  private static Holding holding(
      String change,
      String usual,
      String traded,
      String stop,
      String waiting,
      Instant acted,
      boolean review,
      Story... stories) {
    return new Holding(
        new Position(1, 7, "ACME", 500, n("95"), LocalDate.of(2026, 12, 3), n("50"), n("90"), 2),
        n("100"),
        change != null,
        n(change),
        n(usual),
        n(traded),
        stop,
        review,
        waiting,
        acted,
        List.of(stories));
  }

  private static Advice advise(Portfolio p, Holding h) {
    return HoldingAdvice.advise(p, h, CostModel.zerodhaDelivery());
  }

  private static void expect(Advice a, HoldingAdvice.Action action, long quantity, String reason) {
    assertThat(a.action()).as(a.reason()).isEqualTo(action);
    assertThat(a.quantity()).as(a.reason()).isEqualTo(quantity);
    assertThat(a.reason()).contains(reason);
  }

  @Test
  void goodNewsSuggestsOnlyWhatRiskCashAndTradingAllow() {
    String busy = "100000000";
    // Risk: 10,000 / 10 = 1,000 shares in all, so 500 more.
    expect(advise(ROOMY, holding("0.01", null, busy, null, null, GOOD)), ADD, 500, "risk and");
    Advice byCash =
        advise(portfolio("1000000", "10000", null), holding("0.01", null, busy, null, null, GOOD));
    expect(byCash, ADD, 99, "the free cash"); // 100 shares would leave nothing for charges
    // 1% of 2,000,000 traded a day is 20,000, or 200 shares.
    expect(advise(ROOMY, holding("0.01", null, "2000000", null, null, GOOD)), ADD, 200, "in a day");
  }

  @Test
  void goodNewsIsNotEnoughByItself() {
    String busy = "100000000";
    Holding fine = holding("0.01", null, busy, null, null, GOOD);
    expect(advise(portfolio("1000000", "0", null), fine), HOLD, 0, "not enough free cash");
    expect(advise(portfolio("1000000", "-5", null), fine), HOLD, 0, "not enough free cash");
    expect(advise(portfolio("500000", "90000", null), fine), HOLD, 0, "already as large");
    expect(advise(portfolio(null, "90000", null), fine), HOLD, 0, "has no price");
    expect(advise(portfolio("1000000", "90000", "it is paused."), fine), HOLD, 0, "it is paused");
    expect(advise(ROOMY, holding("0.05", null, busy, null, null, GOOD)), HOLD, 0, "up 5.0% today");
    expect(advise(ROOMY, holding(null, null, busy, null, null, GOOD)), HOLD, 0, "no live price");
    expect(advise(ROOMY, holding("0", null, null, null, null, GOOD)), HOLD, 0, "price history");
    expect(advise(ROOMY, holding("0", null, "50", null, null, GOOD)), HOLD, 0, "too little");
    expect(advise(ROOMY, holding("0", null, busy, null, "BUY", GOOD)), HOLD, 0, "already waiting");
  }

  @Test
  void badNewsOrAnUnusuallySharpFallSuggestsSellingHalf() {
    expect(advise(ROOMY, holding("0", null, null, null, null, BAD)), REDUCE, 250, "Bad news");
    expect(advise(ROOMY, holding("-0.04", null, null, null, null)), REDUCE, 250, "Down 4.0%");
    expect(advise(ROOMY, holding("-0.039", null, null, null, null)), HOLD, 0, "No news");
    // This share usually moves 3% a day, so 6% down is not unusual for it and 7.5% is.
    expect(advise(ROOMY, holding("-0.06", "0.03", null, null, null)), HOLD, 0, "No news");
    expect(advise(ROOMY, holding("-0.075", "0.03", null, null, null)), REDUCE, 250, "Down 7.5%");
    expect(advise(ROOMY, holding("-0.05", null, "1e8", null, null, GOOD)), REDUCE, 250, "Down");
  }

  @Test
  void seriousNewsOrAReachedStopSuggestsSellingAll() {
    Story laterGood = story("good", false, TEN.plusSeconds(60));
    Advice a = advise(ROOMY, holding("0.01", null, null, null, null, laterGood, GRAVE));
    expect(a, EXIT, 500, "Serious bad news");
    assertThat(a.story()).isEqualTo(GRAVE);
    expect(
        advise(ROOMY, holding("-0.1", null, null, "is at 89.00", null, GOOD)),
        EXIT,
        500,
        "It is at 89.00, at or below its stop.");
  }

  @Test
  void theNewestStoryDecidesAndUnclearNewsIsLeftToAPerson() {
    Story later = story("good", false, TEN.plusSeconds(60));
    expect(advise(ROOMY, holding("0", null, "1e9", null, null, BAD, later)), ADD, 500, "Good news");
    expect(advise(ROOMY, holding("0", null, "1e9", null, null, UNCLEAR)), REVIEW, 0, "either way");
  }

  @Test
  void whatIsAlreadyBeingHandledIsNotSuggestedAgain() {
    expect(advise(ROOMY, holding("0", null, null, null, "SELL", GRAVE)), HOLD, 0, "to sell it");
    Instant after = TEN.plusSeconds(1);
    expect(
        advise(ROOMY, holding("0", null, null, null, null, after, false, BAD)), HOLD, 0, "No news");
    expect(advise(ROOMY, holding("0", null, null, null, null, after, false, GRAVE)), EXIT, 500, "");
    expect(
        advise(ROOMY, holding("-0.5", null, null, "fell", null, null, true, GRAVE)),
        REVIEW,
        0,
        "split or bonus");
  }

  @Test
  void theUsualMoveNeedsTwentyMoves() {
    List<Candle> bars = new ArrayList<>();
    for (int i = 0; i < 21; i++) {
      BigDecimal close = i % 2 == 0 ? n("100") : n("102");
      bars.add(Candle.daily(LocalDate.of(2026, 11, 2).plusDays(i), close, close, close, close, 1));
    }
    assertThat(HoldingAdvice.usualMove(bars).doubleValue()).isBetween(0.019, 0.022);
    assertThat(HoldingAdvice.usualMove(bars.subList(0, 20))).isNull();
    assertThat(HoldingAdvice.usualMove(List.of())).isNull();
  }
}
