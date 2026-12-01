package com.auratrade.backtest;

import com.auratrade.backtest.PlanPortfolioSimulator.MarketDataIndex;
import com.auratrade.backtest.PlanPortfolioSimulator.Outcome;
import com.auratrade.backtest.PlanPortfolioSimulator.Settings;
import com.auratrade.backtest.PlanPortfolioSimulator.Signal;
import com.auratrade.backtest.PlanPortfolioSimulator.Trade;
import com.auratrade.strategy.PlanExecutor;
import com.auratrade.strategy.PlanExecutor.Bar;
import com.auratrade.strategy.PlanExecutor.Exit;
import com.auratrade.strategy.TradePlan;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Portfolio-level, exit-only counterfactuals for Failure Intelligence.
 *
 * <p>Every policy receives the same timestamped signals, entry rule, initial stop, risk sizing,
 * costs, slippage, ranking and portfolio constraints. Only post-entry exit management changes. The
 * replay is descriptive research and never changes strategy approval or activation.
 */
public final class ExitPolicyCounterfactualAnalyzer {

  private static final MathContext MC = MathContext.DECIMAL64;
  private static final int TIME_EXIT_SESSIONS = 5;

  enum Policy {
    ORIGINAL,
    FIXED_STOP,
    ATR_TRAILING,
    TIME_BASED,
    BREAKOUT_STRUCTURE
  }

  public record Result(
      String policy,
      String description,
      int eligibleSignals,
      int closedTrades,
      int winners,
      BigDecimal winRate,
      BigDecimal totalNet,
      BigDecimal expectancy,
      BigDecimal profitFactor,
      BigDecimal maxDrawdownPct,
      BigDecimal oosStartEquity,
      BigDecimal finalEquity,
      BigDecimal averageOpenPositions,
      int maxOpenPositions,
      int positionLimit,
      int openAtEnd,
      int matchedTrades,
      int matchedClosedTrades,
      int matchedOpenAtEnd,
      BigDecimal matchedTotalNet,
      BigDecimal matchedExpectancy,
      BigDecimal matchedProfitFactor) {}

  private ExitPolicyCounterfactualAnalyzer() {}

  static List<Result> analyze(
      List<LocalDate> sessions,
      Map<Long, List<Bar>> bars,
      List<Signal> originalSignals,
      Settings settings,
      MarketDataIndex marketData,
      LocalDate oosStart,
      java.util.function.BiConsumer<Integer, String> progress,
      String runId,
      String settingId) {
    List<Result> results = new ArrayList<>();
    List<LocalDate> oosSessions =
        sessions.stream().filter(date -> !date.isBefore(oosStart)).toList();
    List<Signal> oosSignals =
        originalSignals.stream().filter(signal -> !signal.date().isBefore(oosStart)).toList();
    if (oosSessions.isEmpty()) return List.of();
    int signalCount = oosSignals.size();

    // Isolate the OOS period: every policy starts with identical capital and only OOS signals.
    // This intentionally excludes pre-OOS positions rather than carrying different equity paths
    // into the evaluation window.
    Outcome originalOosOutcome =
        PlanPortfolioSimulator.run(
            oosSessions,
            bars,
            oosSignals.stream().map(signal -> withPolicy(signal, Policy.ORIGINAL)).toList(),
            settings,
            marketData,
            runId,
            settingId + ":exit:ORIGINAL");
    List<Trade> matchedBaselineTrades = originalOosOutcome.trades();
    results.add(
        summarize(
            Policy.ORIGINAL,
            signalCount,
            originalOosOutcome.trades(),
            originalOosOutcome,
            oosStart,
            settings.initialCapital(),
            settings.maxPositions(),
            matchedSummary(
                Policy.ORIGINAL, matchedBaselineTrades, oosSignals, bars, oosSessions, settings)));
    for (Policy policy : Policy.values()) {
      if (policy == Policy.ORIGINAL) continue;
      List<Signal> policySignals =
          oosSignals.stream().map(signal -> withPolicy(signal, policy)).toList();
      Outcome outcome =
          PlanPortfolioSimulator.run(
              oosSessions,
              bars,
              policySignals,
              settings,
              marketData,
              runId,
              settingId + ":exit:" + policy.name());
      results.add(
          summarize(
              policy,
              signalCount,
              outcome.trades(),
              outcome,
              oosStart,
              settings.initialCapital(),
              settings.maxPositions(),
              matchedSummary(
                  policy, matchedBaselineTrades, oosSignals, bars, oosSessions, settings)));
      if (progress != null) progress.accept(results.size() - 1, policy.name());
    }
    return List.copyOf(results);
  }

  static Signal withPolicy(Signal signal, Policy policy) {
    TradePlan changed = planForPolicy(signal.plan(), policy);
    return new Signal(
        signal.date(),
        signal.instrumentId(),
        signal.symbol(),
        changed,
        signal.score(),
        signal.features());
  }

  static TradePlan planForPolicy(TradePlan original, Policy policy) {
    return switch (policy) {
      case ORIGINAL -> original;
      case FIXED_STOP ->
          new TradePlan(
              original.entry(),
              original.stop(),
              original.stopReason(),
              original.targets(),
              new TradePlan.TrailingRule.None(),
              new TradePlan.Invalidation.None(),
              original.maxHoldSessions());
      case ATR_TRAILING ->
          new TradePlan(
              original.entry(),
              original.stop(),
              original.stopReason(),
              original.targets(),
              new TradePlan.TrailingRule.Atr(14, new BigDecimal("3.0"), BigDecimal.ONE),
              new TradePlan.Invalidation.None(),
              original.maxHoldSessions());
      case TIME_BASED ->
          new TradePlan(
              original.entry(),
              original.stop(),
              original.stopReason(),
              List.of(),
              new TradePlan.TrailingRule.None(),
              new TradePlan.Invalidation.None(),
              TIME_EXIT_SESSIONS);
      case BREAKOUT_STRUCTURE ->
          new TradePlan(
              original.entry(),
              original.stop(),
              original.stopReason(),
              original.targets(),
              new TradePlan.TrailingRule.None(),
              original.invalidation(),
              original.maxHoldSessions());
    };
  }

  private static Result summarize(
      Policy policy,
      int signalCount,
      List<Trade> trades,
      Outcome outcome,
      LocalDate oosStart,
      BigDecimal initialCapital,
      int positionLimit,
      MatchedSummary matched) {
    int count = trades.size();
    int winners = (int) trades.stream().filter(t -> t.netPnl().signum() > 0).count();
    BigDecimal net = trades.stream().map(Trade::netPnl).reduce(BigDecimal.ZERO, BigDecimal::add);
    BigDecimal grossWins =
        trades.stream()
            .map(Trade::netPnl)
            .filter(v -> v.signum() > 0)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    BigDecimal grossLosses =
        trades.stream()
            .map(Trade::netPnl)
            .filter(v -> v.signum() < 0)
            .map(BigDecimal::negate)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    BigDecimal winRate =
        count == 0
            ? BigDecimal.ZERO
            : BigDecimal.valueOf(winners).divide(BigDecimal.valueOf(count), MC);
    BigDecimal expectancy =
        count == 0 ? BigDecimal.ZERO : net.divide(BigDecimal.valueOf(count), MC);
    BigDecimal profitFactor =
        grossLosses.signum() == 0 ? BigDecimal.ZERO : grossWins.divide(grossLosses, MC);

    // OOS replay starts from initialCapital for every policy; no in-sample equity carry-over.
    BigDecimal startEquity = initialCapital;
    BigDecimal finalEquity =
        outcome.days().isEmpty()
            ? initialCapital
            : outcome.days().get(outcome.days().size() - 1).equity();
    BigDecimal peak = startEquity;
    BigDecimal maxDrawdown = BigDecimal.ZERO;
    BigDecimal positionTotal = BigDecimal.ZERO;
    int positionSessions = 0;
    int maxPositions = 0;
    for (PlanPortfolioSimulator.Day day : outcome.days()) {
      if (!day.date().isBefore(oosStart)) {
        peak = peak.max(day.equity());
        if (peak.signum() > 0) {
          BigDecimal drawdown =
              peak.subtract(day.equity()).multiply(BigDecimal.valueOf(100), MC).divide(peak, MC);
          maxDrawdown = maxDrawdown.max(drawdown);
        }
        positionTotal = positionTotal.add(BigDecimal.valueOf(day.positions()));
        positionSessions++;
        maxPositions = Math.max(maxPositions, day.positions());
      }
    }
    BigDecimal averagePositions =
        positionSessions == 0
            ? BigDecimal.ZERO
            : positionTotal.divide(BigDecimal.valueOf(positionSessions), MC);
    return new Result(
        policy.name(),
        description(policy),
        signalCount,
        count,
        winners,
        winRate,
        net,
        expectancy,
        profitFactor,
        maxDrawdown,
        startEquity,
        finalEquity,
        averagePositions,
        maxPositions,
        positionLimit,
        outcome.openAtEnd(),
        matched.trades(),
        matched.closedTrades(),
        matched.openAtEnd(),
        matched.totalNet(),
        matched.expectancy(),
        matched.profitFactor());
  }

  private record MatchedSummary(
      int trades,
      int closedTrades,
      int openAtEnd,
      BigDecimal totalNet,
      BigDecimal expectancy,
      BigDecimal profitFactor) {}

  private record MatchedKey(String symbol, LocalDate signalDate) {}

  /**
   * Replays only positions admitted by the original OOS portfolio, preserving each original
   * position's quantity. Open counterfactual positions are marked to the common OOS end date.
   */
  private static MatchedSummary matchedSummary(
      Policy policy,
      List<Trade> baselineTrades,
      List<Signal> signals,
      Map<Long, List<Bar>> bars,
      List<LocalDate> oosSessions,
      Settings settings) {
    Map<MatchedKey, Signal> signalByKey = new java.util.HashMap<>();
    for (Signal signal : signals) {
      signalByKey.put(new MatchedKey(signal.symbol(), signal.date()), signal);
    }
    LocalDate oosEnd = oosSessions.get(oosSessions.size() - 1);
    BigDecimal slip =
        BigDecimal.valueOf(settings.slippageBps()).divide(BigDecimal.valueOf(10_000), MC);
    BigDecimal totalNet = BigDecimal.ZERO;
    BigDecimal grossWins = BigDecimal.ZERO;
    BigDecimal grossLosses = BigDecimal.ZERO;
    int matched = 0;
    int closed = 0;
    int open = 0;

    for (Trade baseline : baselineTrades) {
      Signal signal = signalByKey.get(new MatchedKey(baseline.symbol(), baseline.signalDate()));
      if (signal == null) {
        throw new IllegalStateException(
            "Missing source signal for matched trade "
                + baseline.symbol()
                + " on "
                + baseline.signalDate());
      }
      List<Bar> instrumentBars =
          bars.get(signal.instrumentId()).stream()
              .filter(bar -> !bar.date().isAfter(oosEnd))
              .toList();
      int signalIndex = -1;
      for (int i = 0; i < instrumentBars.size(); i++) {
        if (instrumentBars.get(i).date().equals(signal.date())) {
          signalIndex = i;
          break;
        }
      }
      if (signalIndex < 0) {
        throw new IllegalStateException(
            "Missing signal-date bar for matched trade " + baseline.symbol());
      }
      PlanExecutor.Result execution =
          PlanExecutor.execute(withPolicy(signal, policy).plan(), instrumentBars, signalIndex);
      if (execution.status() == PlanExecutor.Status.NOT_FILLED) {
        throw new IllegalStateException(
            "Exit policy changed entry eligibility for "
                + baseline.symbol()
                + " on "
                + baseline.signalDate());
      }
      BigDecimal expectedEntryPrice = execution.entryPrice().multiply(BigDecimal.ONE.add(slip), MC);
      if (!execution.entryDate().orElseThrow().equals(baseline.entryDate())
          || expectedEntryPrice.compareTo(baseline.entryPrice()) != 0) {
        throw new IllegalStateException(
            "Exit policy changed entry fill for "
                + baseline.symbol()
                + " on "
                + baseline.signalDate());
      }

      long quantity = baseline.quantity();
      long remaining = quantity;
      BigDecimal entryValue = baseline.entryPrice().multiply(BigDecimal.valueOf(quantity), MC);
      BigDecimal buyCost = settings.costs().buyCost(entryValue);
      BigDecimal proceeds = BigDecimal.ZERO;
      BigDecimal sellCosts = BigDecimal.ZERO;
      List<Exit> exits = execution.exits();
      for (int i = 0; i < exits.size(); i++) {
        Exit exit = exits.get(i);
        boolean lastClosedExit =
            execution.status() == PlanExecutor.Status.CLOSED && i == exits.size() - 1;
        long sell =
            lastClosedExit
                ? remaining
                : Math.min(
                    remaining,
                    BigDecimal.valueOf(quantity)
                        .multiply(exit.fraction(), MC)
                        .setScale(0, java.math.RoundingMode.DOWN)
                        .longValueExact());
        if (sell <= 0) continue;
        BigDecimal price = exit.price().multiply(BigDecimal.ONE.subtract(slip), MC);
        BigDecimal value = price.multiply(BigDecimal.valueOf(sell), MC);
        proceeds = proceeds.add(value);
        sellCosts = sellCosts.add(settings.costs().sellCost(value));
        remaining -= sell;
      }
      if (remaining > 0) {
        open++;
        Bar lastBar = null;
        for (Bar bar : instrumentBars) {
          if (!bar.date().isAfter(oosEnd)) lastBar = bar;
        }
        if (lastBar != null) {
          BigDecimal mark =
              lastBar
                  .close()
                  .multiply(BigDecimal.ONE.subtract(slip), MC)
                  .multiply(BigDecimal.valueOf(remaining), MC);
          proceeds = proceeds.add(mark);
          sellCosts = sellCosts.add(settings.costs().sellCost(mark));
        }
      } else {
        closed++;
      }
      BigDecimal net = proceeds.subtract(sellCosts).subtract(entryValue).subtract(buyCost);
      totalNet = totalNet.add(net);
      if (net.signum() > 0) grossWins = grossWins.add(net);
      if (net.signum() < 0) grossLosses = grossLosses.add(net.negate());
      matched++;
    }
    BigDecimal expectancy =
        matched == 0 ? BigDecimal.ZERO : totalNet.divide(BigDecimal.valueOf(matched), MC);
    BigDecimal profitFactor =
        grossLosses.signum() == 0 ? BigDecimal.ZERO : grossWins.divide(grossLosses, MC);
    return new MatchedSummary(matched, closed, open, totalNet, expectancy, profitFactor);
  }

  private static String description(Policy policy) {
    return switch (policy) {
      case ORIGINAL ->
          "Original plan: existing stop, targets, trailing, invalidation and time limit";
      case FIXED_STOP -> "Initial stop and original targets; no trailing or setup invalidation";
      case ATR_TRAILING ->
          "Initial stop, original targets and 14-session ATR x 3 trailing after +1R";
      case TIME_BASED -> "Initial stop only; exit all remaining quantity after 5 sessions";
      case BREAKOUT_STRUCTURE ->
          "Initial stop, original targets and close-below-structure invalidation; no trailing";
    };
  }
}
