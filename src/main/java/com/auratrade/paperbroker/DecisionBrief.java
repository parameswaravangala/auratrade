package com.auratrade.paperbroker;

import com.auratrade.backtest.CostModel;
import com.auratrade.marketdata.Candle;
import com.auratrade.paperbroker.PaperRepository.Account;
import com.auratrade.paperbroker.PaperRepository.Order;
import com.auratrade.paperbroker.PaperRepository.Position;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The morning decision brief for one paper account (B-045, B-052): what the next fills do to the
 * account, counting orders already approved and assuming every proposal is approved too, which
 * orders are large against the share's recent traded value, and how far each holding is from its
 * stop. Estimates use the signal-day close; the fill is at the next open, so real values differ.
 * Pure and I/O-free: code computes, a person decides.
 */
public final class DecisionBrief {

  /** Sessions in the average traded value (close x volume), as the screener's liquidity rule. */
  public static final int LIQUIDITY_SESSIONS = 20;

  /**
   * An order above this share of the 20-session average traded value is flagged. Our own display
   * threshold (B-052), not an exchange rule; the order is not changed or blocked.
   */
  public static final BigDecimal LIQUIDITY_WARN_FRACTION = new BigDecimal("0.01");

  private static final MathContext MC = MathContext.DECIMAL64;
  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

  private DecisionBrief() {}

  /** What the brief knows about one share from stored daily bars. Nulls mean no bars. */
  public record Market(LocalDate lastSession, BigDecimal lastClose, BigDecimal avgTradedValue) {
    static final Market NONE = new Market(null, null, null);
  }

  public record OrderLine(
      long orderId,
      String symbol,
      String side,
      String reason,
      long quantity,
      BigDecimal referencePrice,
      BigDecimal value,
      BigDecimal estimatedCosts,
      BigDecimal stopPrice,
      BigDecimal riskToStop,
      BigDecimal riskPctOfEquity,
      BigDecimal avgTradedValue,
      BigDecimal pctOfTradedValue,
      boolean large,
      Instant decideBy,
      /** PROPOSED (waiting for a decision) or APPROVED (decided, waiting to fill). */
      String status) {}

  public record PositionLine(
      String symbol,
      long quantity,
      BigDecimal entryPrice,
      LocalDate entryDate,
      BigDecimal lastClose,
      LocalDate lastSession,
      BigDecimal marketValue,
      BigDecimal unrealisedPnl,
      BigDecimal stopPrice,
      BigDecimal distanceToStopPct,
      int sessionsHeld,
      boolean exitProposed) {}

  public record Totals(
      /** Orders already approved and waiting to fill; they are part of every total below. */
      int approved,
      int buys,
      int sells,
      BigDecimal buyValue,
      BigDecimal sellValue,
      BigDecimal estimatedCosts,
      BigDecimal riskAdded,
      BigDecimal riskAddedPctOfEquity,
      BigDecimal cashAfter,
      BigDecimal investedPctAfter,
      int positionsNow,
      int positionsAfter,
      int maxPositions) {}

  public record Warning(String code, String message) {}

  public record Brief(
      long accountId,
      String accountName,
      LocalDate dataAsOf,
      LocalDate fillDate,
      Instant decideBy,
      BigDecimal cash,
      BigDecimal equity,
      List<OrderLine> orders,
      Totals totals,
      List<PositionLine> positions,
      List<Warning> warnings) {}

  /** Last close and average traded value over the last {@link #LIQUIDITY_SESSIONS} bars. */
  public static Market market(List<Candle> candles) {
    if (candles == null || candles.isEmpty()) {
      return Market.NONE;
    }
    Candle last = candles.getLast();
    List<Candle> window =
        candles.subList(Math.max(0, candles.size() - LIQUIDITY_SESSIONS), candles.size());
    BigDecimal avg = null;
    if (window.size() == LIQUIDITY_SESSIONS) {
      BigDecimal sum = BigDecimal.ZERO;
      for (Candle c : window) {
        sum = sum.add(c.close().multiply(BigDecimal.valueOf(c.volume())));
      }
      avg = sum.divide(BigDecimal.valueOf(LIQUIDITY_SESSIONS), 2, RoundingMode.HALF_UP);
    }
    return new Market(last.tradingDate(), last.close(), avg);
  }

  /**
   * Builds the brief.
   *
   * @param orders the account's PROPOSED and APPROVED orders (approved ones have not filled yet)
   * @param market per instrument id; a missing entry means no stored bars
   * @param dataAsOf the latest stored daily session, or null
   */
  public static Brief compute(
      Account account,
      List<Position> positions,
      List<Order> orders,
      Map<Long, Market> market,
      CostModel costs,
      LocalDate dataAsOf) {
    List<Warning> warnings = new ArrayList<>();

    // Equity at the last close; a holding without a close is valued at its entry and reported.
    BigDecimal holdings = BigDecimal.ZERO;
    Set<Long> exiting = new HashSet<>();
    for (Order o : orders) {
      if (o.side().equals("SELL")) {
        exiting.add(o.instrumentId());
      }
    }
    List<PositionLine> positionLines = new ArrayList<>();
    for (Position p : positions) {
      Market m = market.getOrDefault(p.instrumentId(), Market.NONE);
      BigDecimal mark = m.lastClose();
      if (mark == null) {
        warnings.add(
            new Warning(
                "NO_CLOSE",
                p.symbol() + " has no stored close; it is valued at its entry price here"));
        mark = p.entryPrice();
      }
      BigDecimal value = mark.multiply(BigDecimal.valueOf(p.quantity()));
      holdings = holdings.add(value);
      BigDecimal pnl =
          m.lastClose() == null
              ? null
              : m.lastClose()
                  .subtract(p.entryPrice())
                  .multiply(BigDecimal.valueOf(p.quantity()))
                  .subtract(p.entryCosts())
                  .setScale(2, RoundingMode.HALF_UP);
      BigDecimal toStop =
          m.lastClose() == null || m.lastClose().signum() <= 0
              ? null
              : pct(m.lastClose().subtract(p.stopPrice()), m.lastClose());
      positionLines.add(
          new PositionLine(
              p.symbol(),
              p.quantity(),
              p.entryPrice(),
              p.entryDate(),
              m.lastClose(),
              m.lastSession(),
              value.setScale(2, RoundingMode.HALF_UP),
              pnl,
              p.stopPrice(),
              toStop,
              p.sessionsHeld(),
              exiting.contains(p.instrumentId())));
    }
    // Closest to the stop first: those need attention.
    positionLines.sort(
        Comparator.comparing(
            PositionLine::distanceToStopPct, Comparator.nullsFirst(Comparator.naturalOrder())));
    BigDecimal equity = account.cash().add(holdings);

    List<OrderLine> orderLines = new ArrayList<>();
    BigDecimal buyValue = BigDecimal.ZERO;
    BigDecimal sellValue = BigDecimal.ZERO;
    BigDecimal costTotal = BigDecimal.ZERO;
    BigDecimal riskAdded = BigDecimal.ZERO;
    int buys = 0;
    Set<Long> sold = new HashSet<>();
    Set<Long> bought = new HashSet<>();
    LocalDate fillDate = null;
    Instant decideBy = null;
    for (Order o : orders) {
      Market m = market.getOrDefault(o.instrumentId(), Market.NONE);
      long qty = o.quantityToTrade();
      BigDecimal price = o.referencePrice() != null ? o.referencePrice() : m.lastClose();
      boolean buy = o.side().equals("BUY");
      BigDecimal value = price == null ? null : price.multiply(BigDecimal.valueOf(qty));
      BigDecimal cost = null;
      BigDecimal risk = null;
      if (value == null) {
        warnings.add(
            new Warning(
                "NO_PRICE",
                o.side() + " " + o.symbol() + " has no reference price; totals leave it out"));
      } else {
        cost = buy ? costs.buyCost(value) : costs.sellCost(value);
        costTotal = costTotal.add(cost);
        if (buy) {
          buyValue = buyValue.add(value);
          if (o.stopPrice() != null) {
            risk =
                price
                    .subtract(o.stopPrice())
                    .max(BigDecimal.ZERO)
                    .multiply(BigDecimal.valueOf(qty));
            riskAdded = riskAdded.add(risk);
          }
        } else {
          sellValue = sellValue.add(value);
        }
      }
      if (buy) {
        buys++;
        bought.add(o.instrumentId());
      } else {
        sold.add(o.instrumentId());
      }
      BigDecimal share =
          value == null || m.avgTradedValue() == null || m.avgTradedValue().signum() <= 0
              ? null
              : value.divide(m.avgTradedValue(), MC);
      boolean large = share != null && share.compareTo(LIQUIDITY_WARN_FRACTION) > 0;
      if (large) {
        warnings.add(
            new Warning(
                "LARGE_VS_TRADED_VALUE",
                o.side()
                    + " "
                    + o.symbol()
                    + " is "
                    + share.multiply(HUNDRED).setScale(1, RoundingMode.HALF_UP).toPlainString()
                    + "% of its 20-session average traded value"));
      } else if (value != null && m.avgTradedValue() == null) {
        warnings.add(
            new Warning(
                "NO_TRADED_VALUE",
                o.symbol() + " has fewer than 20 stored sessions; liquidity not checked"));
      }
      if (fillDate == null || o.fillDate().isBefore(fillDate)) {
        fillDate = o.fillDate();
      }
      // The deadline is for orders still waiting for a decision.
      if (o.status().equals("PROPOSED")
          && o.decideBy() != null
          && (decideBy == null || o.decideBy().isBefore(decideBy))) {
        decideBy = o.decideBy();
      }
      orderLines.add(
          new OrderLine(
              o.id(),
              o.symbol(),
              o.side(),
              o.reason(),
              qty,
              price,
              money(value),
              money(cost),
              o.stopPrice(),
              money(risk),
              risk == null ? null : pct(risk, equity),
              m.avgTradedValue(),
              share == null ? null : share.multiply(HUNDRED).setScale(2, RoundingMode.HALF_UP),
              large,
              o.decideBy(),
              o.status()));
    }

    BigDecimal cashAfter = account.cash().subtract(buyValue).add(sellValue).subtract(costTotal);
    int positionsNow = positions.size();
    Set<Long> held = new HashSet<>();
    positions.forEach(p -> held.add(p.instrumentId()));
    Set<Long> after = new HashSet<>(held);
    after.removeAll(sold);
    after.addAll(bought);
    int positionsAfter = after.size();
    BigDecimal investedAfter = equity.subtract(cashAfter);
    if (cashAfter.signum() < 0) {
      warnings.add(
          new Warning(
              "CASH_SHORT",
              "approving every order leaves cash at "
                  + cashAfter.setScale(0, RoundingMode.HALF_UP).toPlainString()
                  + "; the fills would fail or need fewer shares"));
    }
    if (positionsAfter > account.maxPositions()) {
      warnings.add(
          new Warning(
              "OVER_SLOTS",
              "approving every order holds "
                  + positionsAfter
                  + " positions, above the account's "
                  + account.maxPositions()));
    }
    if (dataAsOf == null) {
      warnings.add(new Warning("NO_DATA", "no stored daily candles; nothing can be checked"));
    }

    Totals totals =
        new Totals(
            (int) orders.stream().filter(o -> o.status().equals("APPROVED")).count(),
            buys,
            orders.size() - buys,
            money(buyValue),
            money(sellValue),
            money(costTotal),
            money(riskAdded),
            pct(riskAdded, equity),
            money(cashAfter),
            pct(investedAfter, equity),
            positionsNow,
            positionsAfter,
            account.maxPositions());
    return new Brief(
        account.id(),
        account.name(),
        dataAsOf,
        fillDate,
        decideBy,
        money(account.cash()),
        money(equity),
        List.copyOf(orderLines),
        totals,
        List.copyOf(positionLines),
        List.copyOf(warnings));
  }

  private static BigDecimal money(BigDecimal v) {
    return v == null ? null : v.setScale(2, RoundingMode.HALF_UP);
  }

  /** {@code part / whole} in percent, two places; null when {@code whole} is not positive. */
  private static BigDecimal pct(BigDecimal part, BigDecimal whole) {
    if (Objects.isNull(whole) || whole.signum() <= 0) {
      return null;
    }
    return part.multiply(HUNDRED).divide(whole, 2, RoundingMode.HALF_UP);
  }
}
