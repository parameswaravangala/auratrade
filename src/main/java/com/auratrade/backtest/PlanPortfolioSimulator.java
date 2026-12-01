package com.auratrade.backtest;

import com.auratrade.strategy.PlanExecutor;
import com.auratrade.strategy.PlanExecutor.Bar;
import com.auratrade.strategy.PlanExecutor.Exit;
import com.auratrade.strategy.PlanExecutor.Result;
import com.auratrade.strategy.PlanExecutor.Status;
import com.auratrade.strategy.TradePlan;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs {@link TradePlan}s on a portfolio (ADR 0041). Two passes, as in {@link
 * PortfolioSimulationService}:
 *
 * <ol>
 *   <li>Each signal is executed on its own with {@link PlanExecutor}. Signals that never fill are
 *       dropped here.
 *   <li>Day by day, the fills are admitted under the portfolio limits: at most {@code maxPositions}
 *       open, cash for the trade and its buy costs, and a size from the risk budget. On each
 *       session, entries are made first (best score first) and then the exits of the session are
 *       applied, so a stop on the entry day is booked. Exits and buys both fill at the executor's
 *       prices, with slippage against the account.
 * </ol>
 *
 * <p>Limits: a signal rejected for slots or cash is not re-tried later, and no liquidity limit or
 * partial fill is modelled. Money is BigDecimal throughout; quantities are whole shares.
 */
final class PlanPortfolioSimulator {

  private static final Logger log = LoggerFactory.getLogger(PlanPortfolioSimulator.class);

  /** A signal decided at the close of {@code date}. */
  record Signal(
      LocalDate date,
      long instrumentId,
      String symbol,
      TradePlan plan,
      BigDecimal score,
      SignalFeatures features) {
    Signal(LocalDate date, long instrumentId, String symbol, TradePlan plan, BigDecimal score) {
      this(date, instrumentId, symbol, plan, score, null);
    }
  }

  record Settings(
      BigDecimal initialCapital,
      int maxPositions,
      BigDecimal riskPerTrade,
      BigDecimal maxPositionFraction,
      int slippageBps,
      CostModel costs) {}

  /** One closed position, net of costs. */
  record Trade(
      String symbol,
      LocalDate signalDate,
      LocalDate entryDate,
      BigDecimal entryPrice,
      long quantity,
      LocalDate exitDate,
      BigDecimal netPnl,
      int sessionsHeld,
      String finalExitReason,
      SignalFeatures signalFeatures,
      TradeEvidence evidence) {
    Trade(
        String symbol,
        LocalDate signalDate,
        LocalDate entryDate,
        BigDecimal entryPrice,
        long quantity,
        LocalDate exitDate,
        BigDecimal netPnl,
        int sessionsHeld,
        String finalExitReason,
        SignalFeatures signalFeatures) {
      this(
          symbol,
          signalDate,
          entryDate,
          entryPrice,
          quantity,
          exitDate,
          netPnl,
          sessionsHeld,
          finalExitReason,
          signalFeatures,
          null);
    }

    Trade(
        String symbol,
        LocalDate entryDate,
        BigDecimal entryPrice,
        long quantity,
        LocalDate exitDate,
        BigDecimal netPnl) {
      this(
          symbol, entryDate, entryDate, entryPrice, quantity, exitDate, netPnl, 0, "UNKNOWN", null);
    }

    Trade(
        String symbol,
        LocalDate signalDate,
        LocalDate entryDate,
        BigDecimal entryPrice,
        long quantity,
        LocalDate exitDate,
        BigDecimal netPnl,
        int sessionsHeld,
        String finalExitReason) {
      this(
          symbol,
          signalDate,
          entryDate,
          entryPrice,
          quantity,
          exitDate,
          netPnl,
          sessionsHeld,
          finalExitReason,
          null);
    }
  }

  record PostExitReturn(
      int sessions, LocalDate date, BigDecimal close, BigDecimal returnPct, String status) {}

  record TradeEvidence(
      BigDecimal maePct,
      BigDecimal mfePct,
      LocalDate invalidationObservedDate,
      BigDecimal invalidationLevel,
      BigDecimal invalidationClose,
      String invalidationRule,
      BigDecimal finalExitPrice,
      List<PostExitReturn> postExitReturns,
      BigDecimal plannedStopPrice,
      BigDecimal plannedRiskPerShare,
      BigDecimal actualRiskPerShare,
      BigDecimal stopDistancePct,
      BigDecimal netRealizedR,
      String entryType,
      BigDecimal entryTriggerPrice,
      BigDecimal maxEntryPrice,
      String stopReason,
      BigDecimal plannedRewardRisk) {
    TradeEvidence(
        BigDecimal maePct,
        BigDecimal mfePct,
        LocalDate invalidationObservedDate,
        BigDecimal invalidationLevel,
        BigDecimal invalidationClose,
        String invalidationRule,
        BigDecimal finalExitPrice,
        List<PostExitReturn> postExitReturns) {
      this(
          maePct,
          mfePct,
          invalidationObservedDate,
          invalidationLevel,
          invalidationClose,
          invalidationRule,
          finalExitPrice,
          postExitReturns,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null);
    }
  }

  record Day(LocalDate date, BigDecimal equity, int positions) {}

  record Outcome(
      List<Trade> trades,
      List<Day> days,
      int rejected,
      int openAtEnd,
      BigDecimal totalCosts,
      BigDecimal finalEquity) {}

  private static final MathContext MC = MathContext.DECIMAL64;
  private static final BigDecimal TEN_THOUSAND = BigDecimal.valueOf(10_000);

  private PlanPortfolioSimulator() {}

  record MarketDataIndex(
      Map<Long, Map<LocalDate, Integer>> indexByDate, Map<Long, Map<LocalDate, Bar>> barByDate) {}

  /** Builds immutable lookup indexes once so parameter-grid runs can reuse them. */
  static MarketDataIndex index(Map<Long, List<Bar>> bars) {
    Map<Long, Map<LocalDate, Integer>> indexByDate = new HashMap<>();
    Map<Long, Map<LocalDate, Bar>> barByDate = new HashMap<>();
    for (var e : bars.entrySet()) {
      Map<LocalDate, Integer> idx = new HashMap<>();
      Map<LocalDate, Bar> byDate = new HashMap<>();
      List<Bar> list = e.getValue();
      for (int i = 0; i < list.size(); i++) {
        idx.put(list.get(i).date(), i);
        byDate.put(list.get(i).date(), list.get(i));
      }
      indexByDate.put(e.getKey(), Map.copyOf(idx));
      barByDate.put(e.getKey(), Map.copyOf(byDate));
    }
    return new MarketDataIndex(Map.copyOf(indexByDate), Map.copyOf(barByDate));
  }

  static Outcome run(
      List<LocalDate> sessions, Map<Long, List<Bar>> bars, List<Signal> signals, Settings s) {
    return run(sessions, bars, signals, s, index(bars));
  }

  static Outcome run(
      List<LocalDate> sessions,
      Map<Long, List<Bar>> bars,
      List<Signal> signals,
      Settings s,
      MarketDataIndex marketData) {
    return run(sessions, bars, signals, s, marketData, "unspecified", "unspecified");
  }

  static Outcome run(
      List<LocalDate> sessions,
      Map<Long, List<Bar>> bars,
      List<Signal> signals,
      Settings s,
      MarketDataIndex marketData,
      String runId,
      String settingId) {
    Map<Long, Map<LocalDate, Integer>> indexByDate = marketData.indexByDate();
    Map<Long, Map<LocalDate, Bar>> barByDate = marketData.barByDate();
    // Pass 1: each signal on its own.
    long executionStarted = System.nanoTime();
    long executorNanos = 0;
    int executorCalls = 0;
    int notFilled = 0;
    List<Candidate> candidates = new ArrayList<>();
    int rejected = 0;
    for (Signal sig : signals) {
      Integer si = indexByDate.getOrDefault(sig.instrumentId(), Map.of()).get(sig.date());
      if (si == null) {
        rejected++;
        continue;
      }
      long oneExecutionStarted = System.nanoTime();
      Result r = PlanExecutor.execute(sig.plan(), bars.get(sig.instrumentId()), si);
      executorNanos += System.nanoTime() - oneExecutionStarted;
      executorCalls++;
      if (r.status() == Status.NOT_FILLED) {
        notFilled++;
        rejected++;
        continue;
      }
      candidates.add(new Candidate(sig, r));
    }
    long executionPhaseNanos = System.nanoTime() - executionStarted;
    log.atInfo()
        .addKeyValue("event", "strategy_validation.plan_execution_completed")
        .addKeyValue("runId", runId)
        .addKeyValue("settingId", settingId)
        .addKeyValue("inputSignals", signals.size())
        .addKeyValue("executorCalls", executorCalls)
        .addKeyValue("notFilled", notFilled)
        .addKeyValue("executableCandidates", candidates.size())
        .addKeyValue("rejectedMissingBar", rejected - notFilled)
        .addKeyValue("executorTotalMs", executorNanos / 1_000_000)
        .addKeyValue(
            "executorAverageMicros", executorCalls == 0 ? 0 : executorNanos / executorCalls / 1_000)
        .addKeyValue("phaseElapsedMs", executionPhaseNanos / 1_000_000)
        .log("Trade-plan execution phase completed");
    long portfolioStarted = System.nanoTime();
    candidates.sort(
        Comparator.comparing((Candidate c) -> c.result().entryDate().orElseThrow())
            .thenComparing(c -> c.signal().score(), Comparator.reverseOrder())
            .thenComparing(c -> c.signal().instrumentId()));

    // Pass 2: the portfolio, day by day.
    BigDecimal slip = BigDecimal.valueOf(s.slippageBps()).divide(TEN_THOUSAND, MC);
    BigDecimal cash = s.initialCapital();
    BigDecimal equityPrev = s.initialCapital();
    BigDecimal totalCosts = BigDecimal.ZERO;
    List<Position> open = new ArrayList<>();
    List<Trade> trades = new ArrayList<>();
    List<Day> days = new ArrayList<>();
    int next = 0;

    for (LocalDate d : sessions) {
      // Entries first, best score first.
      while (next < candidates.size()
          && !candidates.get(next).result().entryDate().orElseThrow().isAfter(d)) {
        Candidate c = candidates.get(next++);
        if (open.size() >= s.maxPositions()) {
          rejected++;
          continue;
        }
        BigDecimal price = c.result().entryPrice().multiply(BigDecimal.ONE.add(slip), MC);
        long qty = sizeFor(c.signal().plan(), price, equityPrev, cash, s);
        if (qty <= 0) {
          rejected++;
          continue;
        }
        BigDecimal value = price.multiply(BigDecimal.valueOf(qty), MC);
        BigDecimal buyCost = s.costs().buyCost(value);
        cash = cash.subtract(value).subtract(buyCost);
        totalCosts = totalCosts.add(buyCost);
        open.add(new Position(c, qty, price, value, buyCost));
      }
      // Exits for this session, then the mark to market at the close.
      for (var it = open.iterator(); it.hasNext(); ) {
        Position p = it.next();
        while (p.nextExit < p.result().exits().size()
            && p.result().exits().get(p.nextExit).date().equals(d)) {
          Exit e = p.result().exits().get(p.nextExit);
          boolean last = p.nextExit == p.result().exits().size() - 1;
          long sell =
              last && p.result().status() == Status.CLOSED
                  ? p.remaining
                  : Math.min(
                      p.remaining,
                      BigDecimal.valueOf(p.qty)
                          .multiply(e.fraction(), MC)
                          .setScale(0, RoundingMode.DOWN)
                          .longValueExact());
          p.nextExit++;
          if (sell <= 0) {
            continue;
          }
          BigDecimal px = e.price().multiply(BigDecimal.ONE.subtract(slip), MC);
          BigDecimal value = px.multiply(BigDecimal.valueOf(sell), MC);
          BigDecimal cost = s.costs().sellCost(value);
          p.lastExitPrice = px;
          cash = cash.add(value).subtract(cost);
          totalCosts = totalCosts.add(cost);
          p.proceeds = p.proceeds.add(value);
          p.sellCosts = p.sellCosts.add(cost);
          p.remaining -= sell;
        }
        Bar today = barByDate.get(p.c.signal().instrumentId()).get(d);
        if (today != null) {
          p.lastClose = today.close();
        }
        if (p.remaining == 0) {
          BigDecimal net =
              p.proceeds.subtract(p.sellCosts).subtract(p.buyValue).subtract(p.buyCost);
          trades.add(
              new Trade(
                  p.c.signal().symbol(),
                  p.c.signal().date(),
                  p.c.result().entryDate().orElseThrow(),
                  p.price,
                  p.qty,
                  d,
                  net,
                  p.result().sessionsHeld(),
                  p.result().exits().get(p.result().exits().size() - 1).reason().name(),
                  p.c.signal().features(),
                  evidence(
                      p,
                      bars.get(p.c.signal().instrumentId()),
                      sessions,
                      barByDate.get(p.c.signal().instrumentId()),
                      d)));
          it.remove();
        }
      }
      BigDecimal equity = cash;
      for (Position p : open) {
        equity = equity.add(p.lastClose.multiply(BigDecimal.valueOf(p.remaining), MC));
      }
      equityPrev = equity;
      days.add(new Day(d, equity, open.size()));
    }
    long portfolioNanos = System.nanoTime() - portfolioStarted;
    log.atInfo()
        .addKeyValue("event", "strategy_validation.portfolio_accounting_completed")
        .addKeyValue("runId", runId)
        .addKeyValue("settingId", settingId)
        .addKeyValue("sessions", sessions.size())
        .addKeyValue("candidates", candidates.size())
        .addKeyValue("tradesClosed", trades.size())
        .addKeyValue("rejectedTotal", rejected)
        .addKeyValue("openAtEnd", open.size())
        .addKeyValue("totalCosts", totalCosts)
        .addKeyValue("finalEquity", equityPrev)
        .addKeyValue("elapsedMs", portfolioNanos / 1_000_000)
        .log("Portfolio day-by-day accounting completed");
    return new Outcome(trades, days, rejected, open.size(), totalCosts, equityPrev);
  }

  /** Whole shares from the risk budget and the position cap, reduced until cash covers costs. */
  static long sizeFor(
      TradePlan plan, BigDecimal price, BigDecimal equity, BigDecimal cash, Settings s) {
    BigDecimal riskPerShare = plan.riskPerShare();
    long byRisk =
        equity
            .multiply(s.riskPerTrade(), MC)
            .divide(riskPerShare, MC)
            .setScale(0, RoundingMode.DOWN)
            .longValueExact();
    long byCap =
        equity
            .multiply(s.maxPositionFraction(), MC)
            .divide(price, MC)
            .setScale(0, RoundingMode.DOWN)
            .longValueExact();
    long qty = Math.min(byRisk, byCap);
    qty = Math.min(qty, cash.divide(price, MC).setScale(0, RoundingMode.DOWN).longValueExact());
    while (qty > 0) {
      BigDecimal value = price.multiply(BigDecimal.valueOf(qty), MC);
      if (value.add(s.costs().buyCost(value)).compareTo(cash) <= 0) {
        break;
      }
      qty--;
    }
    return Math.max(qty, 0);
  }

  private static TradeEvidence evidence(
      Position p,
      List<Bar> bars,
      List<LocalDate> sessions,
      Map<LocalDate, Bar> barsByDate,
      LocalDate exitDate) {
    int entryIndex = -1;
    int exitIndex = -1;
    for (int i = 0; i < bars.size(); i++) {
      if (bars.get(i).date().equals(p.c.result().entryDate().orElseThrow())) entryIndex = i;
      if (bars.get(i).date().equals(exitDate)) exitIndex = i;
    }
    if (entryIndex < 0 || exitIndex < entryIndex) return null;
    String reason = p.c.result().exits().get(p.c.result().exits().size() - 1).reason().name();
    // Include both entry and exit session daily ranges. For an intraday buy-stop fill, the
    // entry-session low/high may partly precede the fill; daily OHLC cannot resolve that ordering.
    // This is deliberately conservative descriptive evidence, not tick-accurate MAE/MFE.
    int firstExcursionIndex = entryIndex;
    // Include the exit-session range; its high/low may occur before or after the exit fill.
    int lastExcursionIndex = exitIndex;
    BigDecimal high = null;
    BigDecimal low = null;
    for (int i = firstExcursionIndex; i <= lastExcursionIndex; i++) {
      high = high == null ? bars.get(i).high() : high.max(bars.get(i).high());
      low = low == null ? bars.get(i).low() : low.min(bars.get(i).low());
    }
    BigDecimal hundred = BigDecimal.valueOf(100);
    BigDecimal mae =
        low == null ? null : low.subtract(p.price).multiply(hundred, MC).divide(p.price, MC);
    BigDecimal mfe =
        high == null ? null : high.subtract(p.price).multiply(hundred, MC).divide(p.price, MC);
    LocalDate invalidationDate = null;
    BigDecimal invalidationLevel = null;
    BigDecimal invalidationClose = null;
    String invalidationRule = null;
    if ("INVALIDATED".equals(reason)
        && p.c.signal().plan().invalidation() instanceof TradePlan.Invalidation.CloseBelow rule
        && exitIndex > entryIndex) {
      Bar triggerBar = bars.get(exitIndex - 1);
      invalidationDate = triggerBar.date();
      invalidationLevel = rule.level();
      invalidationClose = triggerBar.close();
      invalidationRule = rule.reason();
    }
    List<PostExitReturn> forward = new ArrayList<>();
    int exitSessionIndex = sessions.indexOf(exitDate);
    int[] horizons = {1, 3, 5, 10, 15};
    for (int horizon : horizons) {
      int targetSessionIndex = exitSessionIndex + horizon;
      if (exitSessionIndex < 0 || targetSessionIndex >= sessions.size()) {
        forward.add(new PostExitReturn(horizon, null, null, null, "INSUFFICIENT_HISTORY"));
        continue;
      }
      LocalDate targetDate = sessions.get(targetSessionIndex);
      Bar future = barsByDate.get(targetDate);
      if (future == null) {
        forward.add(new PostExitReturn(horizon, targetDate, null, null, "MISSING_BAR"));
        continue;
      }
      BigDecimal pct =
          future
              .close()
              .subtract(p.lastExitPrice)
              .multiply(hundred, MC)
              .divide(p.lastExitPrice, MC);
      forward.add(new PostExitReturn(horizon, targetDate, future.close(), pct, "AVAILABLE"));
    }
    BigDecimal plannedStop = p.c.signal().plan().stop();
    BigDecimal actualRisk = p.price.subtract(plannedStop);
    BigDecimal plannedRisk = p.c.signal().plan().riskPerShare();
    BigDecimal stopDistancePct =
        p.price.signum() <= 0 ? null : actualRisk.multiply(hundred, MC).divide(p.price, MC);
    BigDecimal netPnl = p.proceeds.subtract(p.sellCosts).subtract(p.buyValue).subtract(p.buyCost);
    BigDecimal riskCapital = actualRisk.multiply(BigDecimal.valueOf(p.qty), MC);
    BigDecimal netRealizedR = riskCapital.signum() <= 0 ? null : netPnl.divide(riskCapital, MC);
    TradePlan plan = p.c.signal().plan();
    return new TradeEvidence(
        mae,
        mfe,
        invalidationDate,
        invalidationLevel,
        invalidationClose,
        invalidationRule,
        p.lastExitPrice,
        List.copyOf(forward),
        plannedStop,
        plannedRisk,
        actualRisk,
        stopDistancePct,
        netRealizedR,
        plan.entry().type().name(),
        plan.entry().trigger(),
        plan.entry().maxPrice(),
        plan.stopReason(),
        plan.plannedRewardRisk().orElse(null));
  }

  private record Candidate(Signal signal, Result result) {}

  private static final class Position {
    final Candidate c;
    final long qty;
    final BigDecimal price;
    final BigDecimal buyValue;
    final BigDecimal buyCost;
    long remaining;
    int nextExit;
    BigDecimal proceeds = BigDecimal.ZERO;
    BigDecimal sellCosts = BigDecimal.ZERO;
    BigDecimal lastClose;
    BigDecimal lastExitPrice;

    Position(Candidate c, long qty, BigDecimal price, BigDecimal buyValue, BigDecimal buyCost) {
      this.c = c;
      this.qty = qty;
      this.remaining = qty;
      this.price = price;
      this.buyValue = buyValue;
      this.buyCost = buyCost;
      this.lastClose = price;
    }

    Result result() {
      return c.result();
    }
  }
}
