package com.auratrade.backtest;

import com.auratrade.backtest.PlanPortfolioSimulator.Trade;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Descriptive diagnostics for the selected setting's out-of-sample closed trades.
 *
 * <p>Feature cohorts describe observed associations, not causal explanations or forecasts.
 */
public final class StrategyFailureAnalyzer {
  private static final MathContext MC = MathContext.DECIMAL64;

  private StrategyFailureAnalyzer() {}

  public record Cohort(
      String label,
      int trades,
      int winners,
      BigDecimal winRate,
      BigDecimal totalNet,
      BigDecimal expectancy) {}

  public record TradeExample(
      String symbol,
      java.time.LocalDate signalDate,
      java.time.LocalDate entryDate,
      BigDecimal entryPrice,
      long quantity,
      java.time.LocalDate exitDate,
      BigDecimal netPnl,
      String outcome,
      String assessment,
      String exitReason,
      int sessionsHeld,
      BigDecimal maePct,
      BigDecimal mfePct,
      BigDecimal plannedStopPrice,
      BigDecimal plannedRiskPerShare,
      BigDecimal actualRiskPerShare,
      BigDecimal stopDistancePct,
      BigDecimal netRealizedR,
      String entryType,
      BigDecimal entryTriggerPrice,
      BigDecimal maxEntryPrice,
      String stopReason,
      BigDecimal plannedRewardRisk,
      SignalFeatures signalFeatures,
      String invalidationRule,
      java.time.LocalDate invalidationObservedDate,
      BigDecimal invalidationLevel,
      BigDecimal invalidationClose,
      BigDecimal finalExitPrice,
      List<PlanPortfolioSimulator.PostExitReturn> postExitReturns) {
    public TradeExample {
      postExitReturns = postExitReturns == null ? List.of() : List.copyOf(postExitReturns);
    }
  }

  public record Report(
      int trades,
      int winners,
      int losers,
      BigDecimal winRate,
      BigDecimal totalNet,
      BigDecimal expectancy,
      BigDecimal profitFactor,
      BigDecimal topFiveWinnerSharePct,
      List<Cohort> byExitReason,
      List<Cohort> byHoldingPeriod,
      List<Cohort> byRsiAtSignal,
      List<Cohort> byVolumeRatioAtSignal,
      List<Cohort> byBreakoutExtensionAtSignal,
      List<Cohort> byMarketRegimeAtSignal,
      List<TradeExample> worstTrades,
      List<TradeExample> bestTrades,
      List<String> interpretationLimits,
      List<Cohort> byInvalidationRule,
      List<ExitPolicyCounterfactualAnalyzer.Result> exitPolicyCounterfactuals,
      List<TradeExample> allTrades) {
    public Report {
      byInvalidationRule = byInvalidationRule == null ? List.of() : List.copyOf(byInvalidationRule);
      exitPolicyCounterfactuals =
          exitPolicyCounterfactuals == null ? List.of() : List.copyOf(exitPolicyCounterfactuals);
      allTrades = allTrades == null ? List.of() : List.copyOf(allTrades);
    }
  }

  public static Report analyze(List<Trade> trades) {
    return analyze(trades, List.of());
  }

  public static Report analyze(
      List<Trade> trades, List<ExitPolicyCounterfactualAnalyzer.Result> exitPolicyCounterfactuals) {
    List<Trade> input = List.copyOf(trades);
    int n = input.size();
    int wins = (int) input.stream().filter(t -> t.netPnl().signum() > 0).count();
    int losses = (int) input.stream().filter(t -> t.netPnl().signum() < 0).count();
    BigDecimal total = input.stream().map(Trade::netPnl).reduce(BigDecimal.ZERO, BigDecimal::add);
    BigDecimal grossWins =
        input.stream()
            .map(Trade::netPnl)
            .filter(v -> v.signum() > 0)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    BigDecimal grossLosses =
        input.stream()
            .map(Trade::netPnl)
            .filter(v -> v.signum() < 0)
            .map(BigDecimal::negate)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    BigDecimal expectancy = n == 0 ? BigDecimal.ZERO : total.divide(BigDecimal.valueOf(n), MC);
    BigDecimal winRate =
        n == 0 ? BigDecimal.ZERO : BigDecimal.valueOf(wins).divide(BigDecimal.valueOf(n), MC);
    BigDecimal pf = grossLosses.signum() == 0 ? BigDecimal.ZERO : grossWins.divide(grossLosses, MC);
    BigDecimal topFive =
        input.stream()
            .map(Trade::netPnl)
            .filter(v -> v.signum() > 0)
            .sorted(Comparator.reverseOrder())
            .limit(5)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    BigDecimal topShare =
        grossWins.signum() == 0
            ? BigDecimal.ZERO
            : topFive.multiply(BigDecimal.valueOf(100)).divide(grossWins, MC);

    List<Cohort> exits =
        grouped(input, t -> t.finalExitReason() == null ? "UNKNOWN" : t.finalExitReason());
    List<Cohort> holding =
        grouped(
                input,
                t -> {
                  int days = t.sessionsHeld();
                  if (days <= 3) return "0–3 sessions";
                  if (days <= 7) return "4–7 sessions";
                  if (days <= 15) return "8–15 sessions";
                  return "16+ sessions";
                })
            .stream()
            .sorted(Comparator.comparingInt(c -> holdingPeriodOrder(c.label())))
            .toList();
    List<Cohort> byRsi =
        grouped(
            input,
            t ->
                bucket(
                    t.signalFeatures() == null ? null : t.signalFeatures().rsi14(),
                    "RSI unavailable",
                    "RSI < 40",
                    "RSI 40–60",
                    "RSI 60–70",
                    "RSI > 70",
                    new BigDecimal("40"),
                    new BigDecimal("60"),
                    new BigDecimal("70")));
    List<Cohort> byVolume =
        grouped(
            input,
            t ->
                bucket(
                    t.signalFeatures() == null ? null : t.signalFeatures().volumeRatio20(),
                    "Volume ratio unavailable",
                    "Volume < 1x",
                    "Volume 1–1.5x",
                    "Volume 1.5–2x",
                    "Volume > 2x",
                    BigDecimal.ONE,
                    new BigDecimal("1.5"),
                    BigDecimal.valueOf(2)));
    List<Cohort> byExtension =
        grouped(
            input,
            t ->
                bucket(
                    t.signalFeatures() == null ? null : t.signalFeatures().priceVsSma20(),
                    "Extension unavailable",
                    "Below 20DMA",
                    "0–2% above 20DMA",
                    "2–5% above 20DMA",
                    ">5% above 20DMA",
                    BigDecimal.ZERO,
                    new BigDecimal("0.02"),
                    new BigDecimal("0.05")));
    List<Cohort> byRegime =
        grouped(
            input,
            t ->
                t.signalFeatures() == null
                    ? "Regime unavailable"
                    : t.signalFeatures().marketRegime());
    List<TradeExample> worst =
        input.stream()
            .sorted(Comparator.comparing(Trade::netPnl))
            .limit(10)
            .map(StrategyFailureAnalyzer::example)
            .toList();
    List<TradeExample> best =
        input.stream()
            .sorted(Comparator.comparing(Trade::netPnl).reversed())
            .limit(10)
            .map(StrategyFailureAnalyzer::example)
            .toList();
    List<TradeExample> all =
        input.stream()
            .sorted(
                Comparator.comparing(Trade::signalDate)
                    .thenComparing(Trade::symbol)
                    .thenComparing(Trade::entryDate))
            .map(StrategyFailureAnalyzer::example)
            .toList();

    return new Report(
        n,
        wins,
        losses,
        winRate,
        total,
        expectancy,
        pf,
        topShare,
        exits,
        holding,
        byRsi,
        byVolume,
        byExtension,
        byRegime,
        worst,
        best,
        List.of(
            "Feature cohorts describe associations in this sample; they do not establish causation"
                + " or predict future outcomes.",
            "Signal-time OHLCV features are versioned; fundamentals, institutional flows, news and"
                + " sector breadth are not yet captured.",
            "Only closed out-of-sample trades from the preselected setting are included; open"
                + " positions are excluded.",
            "The validation run's data-quality caveats still apply, including survivorship bias and"
                + " unadjusted corporate actions.",
            "MAE and MFE use daily-bar highs and lows from the entry session through exit; intraday"
                + " price order is unknown.",
            "Post-exit returns are raw close-to-final-exit-fill price changes; they exclude fees"
                + " and remain subject to missing bars and corporate-action limitations.",
            "Portfolio-level exit-policy replays use equal OOS starting capital, but admitted"
                + " entries and quantities can differ as equity, cash and slot availability change.",
            "Matched exit-policy metrics use only positions closed by the original OOS portfolio;"
                + " baseline positions still open at the OOS boundary are excluded. Each matched"
                + " position keeps its original entry date and quantity; counterfactual positions"
                + " still open at OOS end are marked to an estimated liquidation value.",
            "Corporate-action adjustment and symbol-history continuity have not been independently"
                + " validated for this comparison; splits, bonuses, dividends or symbol changes"
                + " can distort trade and post-exit returns.",
            "Out-of-sample counterfactuals are exploratory diagnostics. Do not select an exit"
                + " policy based on these OOS results; freeze a hypothesis and validate it on a"
                + " future untouched period.",
            "Exit-policy counterfactuals are diagnostic only, not strategy recommendations or"
                + " approved settings."),
        grouped(
            input.stream().filter(t -> "INVALIDATED".equals(t.finalExitReason())).toList(),
            t ->
                t.evidence() == null || t.evidence().invalidationRule() == null
                    ? "Invalidation rule unavailable"
                    : t.evidence().invalidationRule()),
        exitPolicyCounterfactuals,
        all);
  }

  private static String bucket(
      BigDecimal value,
      String missing,
      String low,
      String middle,
      String high,
      String veryHigh,
      BigDecimal first,
      BigDecimal second,
      BigDecimal third) {
    if (value == null) return missing;
    if (value.compareTo(first) < 0) return low;
    if (value.compareTo(second) < 0) return middle;
    if (value.compareTo(third) < 0) return high;
    return veryHigh;
  }

  private static int holdingPeriodOrder(String label) {
    return switch (label) {
      case "0–3 sessions" -> 0;
      case "4–7 sessions" -> 1;
      case "8–15 sessions" -> 2;
      case "16+ sessions" -> 3;
      default -> 4;
    };
  }

  private static List<Cohort> grouped(List<Trade> trades, Function<Trade, String> key) {
    Map<String, List<Trade>> groups =
        trades.stream().collect(Collectors.groupingBy(key, TreeMap::new, Collectors.toList()));
    return groups.entrySet().stream()
        .map(e -> {
          List<Trade> rows = e.getValue();
          BigDecimal sum =
              rows.stream().map(Trade::netPnl).reduce(BigDecimal.ZERO, BigDecimal::add);
          int winners = (int) rows.stream().filter(t -> t.netPnl().signum() > 0).count();
          return new Cohort(
              e.getKey(),
              rows.size(),
              winners,
              BigDecimal.valueOf(winners).divide(BigDecimal.valueOf(rows.size()), MC),
              sum,
              sum.divide(BigDecimal.valueOf(rows.size()), MC));
        })
        .toList();
  }

  /**
   * Produces a factual, rule-based explanation from recorded execution events. It deliberately does
   * not claim that any single feature caused the outcome.
   */
  private static String assessment(Trade trade) {
    Trade evidenceTrade = trade;
    var evidence = evidenceTrade.evidence();
    String exit = trade.finalExitReason() == null ? "UNKNOWN" : trade.finalExitReason();
    String stop =
        evidence == null || evidence.plannedStopPrice() == null
            ? "planned stop unavailable"
            : "planned stop " + evidence.plannedStopPrice().toPlainString();
    String excursion =
        evidence == null || evidence.maePct() == null || evidence.mfePct() == null
            ? "MAE/MFE unavailable"
            : "observed MAE "
                + evidence.maePct().toPlainString()
                + "% and MFE "
                + evidence.mfePct().toPlainString()
                + "%";
    String realized =
        evidence == null || evidence.netRealizedR() == null
            ? "net R unavailable"
            : "net result " + evidence.netRealizedR().toPlainString() + "R after costs";
    return switch (exit) {
      case "STOP", "STOP_GAP" ->
          "The position exited by "
              + exit
              + " against the initial risk plan ("
              + stop
              + "). "
              + excursion
              + "; "
              + realized
              + ". Daily OHLC does not establish the intraday order of the high and low.";
      case "INVALIDATED" ->
          "The configured close-based invalidation rule triggered"
              + (evidence == null || evidence.invalidationObservedDate() == null
                  ? ""
                  : " on " + evidence.invalidationObservedDate())
              + (evidence == null || evidence.invalidationLevel() == null
                  ? ""
                  : " at level " + evidence.invalidationLevel().toPlainString())
              + "; the execution model exits on the following session. "
              + excursion
              + "; "
              + realized
              + ".";
      case "HOLDING_LIMIT" ->
          "The remaining position reached its configured maximum holding period and was closed "
              + "at that session's close. Any partial targets before this exit remain reflected in "
              + "the net result. "
              + excursion
              + "; "
              + realized
              + ".";
      case "TARGET", "TARGET_GAP" ->
          "A configured profit target was filled ("
              + exit
              + "). Partial exits, execution "
              + "slippage and transaction costs are reflected in net P&L. "
              + excursion
              + "; "
              + realized
              + ".";
      default ->
          "The final recorded exit reason is "
              + exit
              + ". "
              + stop
              + "; "
              + excursion
              + "; "
              + realized
              + ".";
    };
  }

  private static TradeExample example(Trade t) {
    String outcome = t.netPnl().signum() > 0 ? "PROFIT" : t.netPnl().signum() < 0 ? "LOSS" : "FLAT";
    return new TradeExample(
        t.symbol(),
        t.signalDate(),
        t.entryDate(),
        t.entryPrice(),
        t.quantity(),
        t.exitDate(),
        t.netPnl(),
        outcome,
        assessment(t),
        t.finalExitReason(),
        t.sessionsHeld(),
        t.evidence() == null ? null : t.evidence().maePct(),
        t.evidence() == null ? null : t.evidence().mfePct(),
        t.evidence() == null ? null : t.evidence().plannedStopPrice(),
        t.evidence() == null ? null : t.evidence().plannedRiskPerShare(),
        t.evidence() == null ? null : t.evidence().actualRiskPerShare(),
        t.evidence() == null ? null : t.evidence().stopDistancePct(),
        t.evidence() == null ? null : t.evidence().netRealizedR(),
        t.evidence() == null ? null : t.evidence().entryType(),
        t.evidence() == null ? null : t.evidence().entryTriggerPrice(),
        t.evidence() == null ? null : t.evidence().maxEntryPrice(),
        t.evidence() == null ? null : t.evidence().stopReason(),
        t.evidence() == null ? null : t.evidence().plannedRewardRisk(),
        t.signalFeatures(),
        t.evidence() == null ? null : t.evidence().invalidationRule(),
        t.evidence() == null ? null : t.evidence().invalidationObservedDate(),
        t.evidence() == null ? null : t.evidence().invalidationLevel(),
        t.evidence() == null ? null : t.evidence().invalidationClose(),
        t.evidence() == null ? null : t.evidence().finalExitPrice(),
        t.evidence() == null ? List.of() : t.evidence().postExitReturns());
  }
}
