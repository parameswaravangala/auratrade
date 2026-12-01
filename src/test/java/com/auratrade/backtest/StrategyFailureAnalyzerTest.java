package com.auratrade.backtest;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.backtest.PlanPortfolioSimulator.Trade;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class StrategyFailureAnalyzerTest {
  @Test
  void reportsExitReasonHoldingPeriodAndPnlConcentrationFromActualTrades() {
    List<Trade> trades =
        List.of(
            trade("AAA", 1, -1000, "STOP"),
            trade("BBB", 4, -500, "STOP_GAP"),
            trade("CCC", 9, 3000, "TARGET"),
            trade("DDD", 18, 1000, "HOLDING_LIMIT"),
            trade("EEE", 2, 500, "TARGET"));
    StrategyFailureAnalyzer.Report report = StrategyFailureAnalyzer.analyze(trades);

    assertThat(report.trades()).isEqualTo(5);
    assertThat(report.winners()).isEqualTo(3);
    assertThat(report.losers()).isEqualTo(2);
    assertThat(report.totalNet()).isEqualByComparingTo("3000");
    assertThat(report.expectancy()).isEqualByComparingTo("600");
    assertThat(report.profitFactor()).isEqualByComparingTo("3");
    assertThat(report.topFiveWinnerSharePct()).isEqualByComparingTo("100");
    assertThat(report.byExitReason())
        .extracting(StrategyFailureAnalyzer.Cohort::label)
        .containsExactly("HOLDING_LIMIT", "STOP", "STOP_GAP", "TARGET");
    assertThat(report.byHoldingPeriod())
        .extracting(StrategyFailureAnalyzer.Cohort::label)
        .containsExactly("0–3 sessions", "4–7 sessions", "8–15 sessions", "16+ sessions");
    assertThat(report.worstTrades())
        .first()
        .extracting(StrategyFailureAnalyzer.TradeExample::symbol)
        .isEqualTo("AAA");
    assertThat(report.bestTrades())
        .first()
        .extracting(StrategyFailureAnalyzer.TradeExample::symbol)
        .isEqualTo("CCC");
    assertThat(report.allTrades()).hasSize(5);
    assertThat(report.allTrades())
        .extracting(StrategyFailureAnalyzer.TradeExample::symbol)
        .containsExactly("AAA", "EEE", "BBB", "CCC", "DDD");
    assertThat(report.allTrades().getFirst().outcome()).isEqualTo("LOSS");
    assertThat(report.allTrades().getFirst().assessment()).contains("STOP");
    assertThat(report.byInvalidationRule()).isEmpty();
  }

  @Test
  void attributesClosedTradesToSignalTimeFeatureCohorts() {
    var features =
        new SignalFeatures(
            SignalFeatures.VERSION,
            LocalDate.of(2025, 1, 1),
            BigDecimal.valueOf(80),
            new BigDecimal("0.08"),
            new BigDecimal("0.15"),
            new BigDecimal("74"),
            new BigDecimal("2.1"),
            new BigDecimal("0.025"),
            new BigDecimal("-0.01"),
            new BigDecimal("0.035"),
            new BigDecimal("0.06"),
            new BigDecimal("0.02"),
            new BigDecimal("0.06"),
            "BULL_ABOVE_SMA200");
    var trade =
        new Trade(
            "AAA",
            LocalDate.of(2025, 1, 1),
            LocalDate.of(2025, 1, 2),
            BigDecimal.TEN,
            10,
            LocalDate.of(2025, 1, 4),
            BigDecimal.valueOf(-100),
            2,
            "STOP",
            features);
    var report = StrategyFailureAnalyzer.analyze(List.of(trade));

    assertThat(report.byRsiAtSignal())
        .singleElement()
        .extracting(StrategyFailureAnalyzer.Cohort::label)
        .isEqualTo("RSI > 70");
    assertThat(report.byVolumeRatioAtSignal())
        .singleElement()
        .extracting(StrategyFailureAnalyzer.Cohort::label)
        .isEqualTo("Volume > 2x");
    assertThat(report.byBreakoutExtensionAtSignal())
        .singleElement()
        .extracting(StrategyFailureAnalyzer.Cohort::label)
        .isEqualTo("2–5% above 20DMA");
    assertThat(report.byMarketRegimeAtSignal())
        .singleElement()
        .extracting(StrategyFailureAnalyzer.Cohort::label)
        .isEqualTo("BULL_ABOVE_SMA200");
  }

  @Test
  void exposesInvalidationExcursionAndPostExitEvidenceWithoutInventingMissingBars() {
    LocalDate entry = LocalDate.of(2025, 1, 2);
    var evidence =
        new PlanPortfolioSimulator.TradeEvidence(
            new BigDecimal("-8.5"),
            new BigDecimal("12.0"),
            entry.plusDays(2),
            new BigDecimal("100"),
            new BigDecimal("98"),
            "Close below breakout base",
            new BigDecimal("97"),
            List.of(
                new PlanPortfolioSimulator.PostExitReturn(
                    1,
                    entry.plusDays(4),
                    new BigDecimal("99"),
                    new BigDecimal("2.06"),
                    "AVAILABLE"),
                new PlanPortfolioSimulator.PostExitReturn(
                    3, null, null, null, "INSUFFICIENT_HISTORY"),
                new PlanPortfolioSimulator.PostExitReturn(
                    5, entry.plusDays(8), null, null, "MISSING_BAR")));
    Trade trade =
        new Trade(
            "AAA",
            entry.minusDays(1),
            entry,
            new BigDecimal("100"),
            10,
            entry.plusDays(3),
            new BigDecimal("-30"),
            3,
            "INVALIDATED",
            null,
            evidence);

    var example = StrategyFailureAnalyzer.analyze(List.of(trade)).worstTrades().getFirst();

    assertThat(example.maePct()).isEqualByComparingTo("-8.5");
    assertThat(example.mfePct()).isEqualByComparingTo("12.0");
    assertThat(example.invalidationRule()).isEqualTo("Close below breakout base");
    assertThat(example.invalidationClose()).isEqualByComparingTo("98");
    assertThat(example.assessment()).contains("close-based invalidation", "2025-01-04");
    assertThat(example.postExitReturns()).hasSize(3);
    assertThat(example.postExitReturns().get(1).status()).isEqualTo("INSUFFICIENT_HISTORY");
    assertThat(example.postExitReturns().get(2).status()).isEqualTo("MISSING_BAR");
    assertThat(StrategyFailureAnalyzer.analyze(List.of(trade)).byInvalidationRule())
        .singleElement()
        .extracting(StrategyFailureAnalyzer.Cohort::label)
        .isEqualTo("Close below breakout base");
  }

  @Test
  void emptyTradeSetReturnsSafeZeroMetricsAndExplicitLimits() {
    StrategyFailureAnalyzer.Report report = StrategyFailureAnalyzer.analyze(List.of());
    assertThat(report.trades()).isZero();
    assertThat(report.expectancy()).isEqualByComparingTo(BigDecimal.ZERO);
    assertThat(report.profitFactor()).isEqualByComparingTo(BigDecimal.ZERO);
    assertThat(report.interpretationLimits()).isNotEmpty();
  }

  private static Trade trade(String symbol, int hold, long pnl, String reason) {
    LocalDate entry = LocalDate.of(2025, 1, 1).plusDays(hold);
    return new Trade(
        symbol,
        entry.minusDays(1),
        entry,
        BigDecimal.TEN,
        10,
        entry.plusDays(hold),
        BigDecimal.valueOf(pnl),
        hold,
        reason);
  }
}
