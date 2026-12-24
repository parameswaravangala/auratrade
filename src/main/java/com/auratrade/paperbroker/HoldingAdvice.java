package com.auratrade.paperbroker;

import com.auratrade.backtest.CostModel;
import com.auratrade.backtest.PositionSizing;
import com.auratrade.marketdata.Candle;
import com.auratrade.paperbroker.PaperRepository.Account;
import com.auratrade.paperbroker.PaperRepository.Position;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * What the news, the price and the account's own limits suggest for one held paper share. Fixed
 * rules over a word-based reading of headlines: a suggestion for a person to check, never an order
 * and not a validated strategy.
 */
final class HoldingAdvice {
  private static final MathContext MC = MathContext.DECIMAL64;

  /** A fall counts as sharp from here, or from this many usual daily moves if that is more. */
  static final BigDecimal SHARP_FALL = new BigDecimal("0.04");

  private static final BigDecimal USUAL_MOVES = new BigDecimal("2.5");

  /** A share already up this much today is not added to. */
  static final BigDecimal ALREADY_RISEN = new BigDecimal("0.05");

  enum Action {
    ADD,
    HOLD,
    REDUCE,
    EXIT,
    REVIEW
  }

  record Story(
      String symbol,
      Instant at,
      String headline,
      String link,
      String source,
      String effect,
      boolean grave) {}

  /**
   * The account as a whole.
   *
   * @param equity cash and holdings at their latest prices, or null when a price is missing
   * @param freeCash cash that no waiting buy order needs
   * @param entriesBlocked why the account takes no new money into shares now, or null
   */
  record Portfolio(
      Account account, BigDecimal equity, BigDecimal freeCash, String entriesBlocked) {}

  /**
   * One held share.
   *
   * @param change today's move as a fraction, or null when there is no live price
   * @param usualMove the standard deviation of its daily moves, or null
   * @param stopReached how the stop was reached, or null
   * @param actedAt when this account last bought or sold it; older news is already in that decision
   */
  record Holding(
      Position position,
      BigDecimal price,
      boolean live,
      BigDecimal change,
      BigDecimal usualMove,
      BigDecimal averageTradedValue,
      String stopReached,
      boolean underReview,
      String waitingSide,
      Instant actedAt,
      List<Story> stories) {}

  record Advice(Action action, long quantity, String reason, Story story) {}

  private HoldingAdvice() {}

  static Advice advise(Portfolio p, Holding h, CostModel costs) {
    long held = h.position().quantity();
    if (h.underReview()) {
      return new Advice(
          Action.REVIEW, 0, "The price change may be a split or bonus. Review it first.", null);
    }
    if ("SELL".equals(h.waitingSide())) {
      return new Advice(Action.HOLD, 0, "An order to sell it is already waiting.", null);
    }
    List<Story> newest =
        h.stories().stream().sorted(Comparator.comparing(Story::at).reversed()).toList();
    Optional<Story> grave = newest.stream().filter(Story::grave).findFirst();
    if (grave.isPresent()) {
      return new Advice(
          Action.EXIT,
          held,
          "Serious bad news about the company. Check the story, then consider selling all.",
          grave.get());
    }
    if (h.stopReached() != null) {
      return new Advice(
          Action.EXIT, held, "It " + h.stopReached() + ", at or below its stop.", null);
    }
    Story latest =
        newest.stream()
            .filter(s -> h.actedAt() == null || s.at().isAfter(h.actedAt()))
            .findFirst()
            .orElse(null);
    long half = (held + 1) / 2;
    if (latest != null && latest.effect().equals("bad")) {
      return new Advice(
          Action.REDUCE, half, "Bad news about the company. Consider selling half.", latest);
    }
    if (h.change() != null && h.change().negate().compareTo(sharp(h.usualMove())) >= 0) {
      return new Advice(
          Action.REDUCE,
          half,
          "Down "
              + percent(h.change())
              + " today, an unusually sharp fall for this share. Consider selling half.",
          latest);
    }
    if (latest == null) {
      return new Advice(Action.HOLD, 0, "No news that changes the picture.", null);
    }
    if (latest.effect().equals("unclear")) {
      return new Advice(
          Action.REVIEW, 0, "News that could go either way. Read it and decide.", latest);
    }
    return add(p, h, costs, latest);
  }

  private static Advice add(Portfolio p, Holding h, CostModel costs, Story story) {
    String good = "Good news, but ";
    if (p.entriesBlocked() != null) {
      return hold(good + p.entriesBlocked(), story);
    }
    if (h.waitingSide() != null) {
      return hold(good + "an order to buy more is already waiting.", story);
    }
    if (!h.live() || h.change() == null) {
      return hold(good + "there is no live price to size an addition with.", story);
    }
    if (h.change().compareTo(ALREADY_RISEN) >= 0) {
      return hold(good + "it is already up " + percent(h.change()) + " today.", story);
    }
    if (p.equity() == null) {
      return hold(good + "the account's value is not known: a holding has no price.", story);
    }
    if (h.averageTradedValue() == null) {
      return hold(good + "too little price history to know how easily it trades.", story);
    }
    BigDecimal price = h.price();
    long held = h.position().quantity();
    Account a = p.account();
    // The size the account's risk and position limits allow for the whole holding.
    long allowed =
        PositionSizing.wholeShares(
            price.subtract(h.position().stopPrice()),
            price,
            p.equity(),
            p.equity(),
            a.riskPerTrade(),
            a.maxPosition(),
            v -> BigDecimal.ZERO,
            MC);
    long room = allowed - held;
    if (room <= 0) {
      return hold(good + "the holding is already as large as the account's limits allow.", story);
    }
    long payable =
        PositionSizing.wholeShares(
            price,
            price,
            p.freeCash().max(BigDecimal.ZERO),
            p.freeCash(),
            BigDecimal.ONE,
            BigDecimal.ONE,
            costs::buyCost,
            MC);
    if (payable <= 0) {
      return hold(good + "there is not enough free cash.", story);
    }
    long tradable =
        h.averageTradedValue()
            .multiply(DecisionBrief.LIQUIDITY_WARN_FRACTION, MC)
            .divide(price, MC)
            .setScale(0, RoundingMode.DOWN)
            .longValueExact();
    long quantity = Math.min(room, Math.min(payable, tradable));
    if (quantity <= 0) {
      return hold(good + "the share trades too little to add to safely.", story);
    }
    String limit =
        quantity == room
            ? "the account's risk and position limits"
            : quantity == payable ? "the free cash" : "how much the share trades in a day";
    return new Advice(
        Action.ADD,
        quantity,
        "Good news about the company. Up to " + quantity + " more fits " + limit + ".",
        story);
  }

  private static Advice hold(String why, Story story) {
    return new Advice(Action.HOLD, 0, why, story);
  }

  private static BigDecimal sharp(BigDecimal usualMove) {
    return usualMove == null ? SHARP_FALL : SHARP_FALL.max(usualMove.multiply(USUAL_MOVES, MC));
  }

  /** The standard deviation of daily moves over the bars given, or null for fewer than 20 moves. */
  static BigDecimal usualMove(List<Candle> bars) {
    int n = bars.size() - 1;
    if (n < DecisionBrief.LIQUIDITY_SESSIONS) {
      return null;
    }
    double sum = 0;
    double squares = 0;
    for (int i = 1; i <= n; i++) {
      double move = bars.get(i).close().doubleValue() / bars.get(i - 1).close().doubleValue() - 1;
      sum += move;
      squares += move * move;
    }
    double variance = Math.max(0, (squares - sum * sum / n) / (n - 1));
    return BigDecimal.valueOf(Math.sqrt(variance));
  }

  private static String percent(BigDecimal fraction) {
    return fraction.abs().movePointRight(2).setScale(1, RoundingMode.HALF_UP).toPlainString() + "%";
  }
}
