package com.auratrade.backtest;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.backtest.ExitPolicyCounterfactualAnalyzer.Policy;
import com.auratrade.strategy.TradePlan;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class ExitPolicyCounterfactualAnalyzerTest {

  private static TradePlan originalPlan() {
    return new TradePlan(
        new TradePlan.Entry(
            TradePlan.EntryType.BUY_STOP, new BigDecimal("100"), new BigDecimal("103"), 2),
        new BigDecimal("95"),
        "Initial breakout stop",
        List.of(new TradePlan.Target(new BigDecimal("2"), new BigDecimal("0.5"))),
        new TradePlan.TrailingRule.Ema(9, new BigDecimal("1.2")),
        new TradePlan.Invalidation.CloseBelow(new BigDecimal("98"), "Close below breakout base"),
        15);
  }

  @Test
  void originalPolicyLeavesPlanUnchanged() {
    TradePlan original = originalPlan();

    assertThat(ExitPolicyCounterfactualAnalyzer.planForPolicy(original, Policy.ORIGINAL))
        .isSameAs(original);
  }

  @Test
  void fixedStopPolicyPreservesEntryStopAndTargetsButRemovesOtherExitRules() {
    TradePlan original = originalPlan();
    TradePlan changed = ExitPolicyCounterfactualAnalyzer.planForPolicy(original, Policy.FIXED_STOP);

    assertThat(changed.entry()).isEqualTo(original.entry());
    assertThat(changed.stop()).isEqualByComparingTo(original.stop());
    assertThat(changed.targets()).isEqualTo(original.targets());
    assertThat(changed.trailing()).isInstanceOf(TradePlan.TrailingRule.None.class);
    assertThat(changed.invalidation()).isInstanceOf(TradePlan.Invalidation.None.class);
    assertThat(changed.maxHoldSessions()).isEqualTo(original.maxHoldSessions());
  }

  @Test
  void atrPolicyUsesDeclaredTrailingRuleWithoutChangingEntryRiskOrTargets() {
    TradePlan original = originalPlan();
    TradePlan changed =
        ExitPolicyCounterfactualAnalyzer.planForPolicy(original, Policy.ATR_TRAILING);

    assertThat(changed.entry()).isEqualTo(original.entry());
    assertThat(changed.stop()).isEqualByComparingTo(original.stop());
    assertThat(changed.targets()).isEqualTo(original.targets());
    assertThat(changed.trailing())
        .isEqualTo(new TradePlan.TrailingRule.Atr(14, new BigDecimal("3.0"), BigDecimal.ONE));
    assertThat(changed.invalidation()).isInstanceOf(TradePlan.Invalidation.None.class);
  }

  @Test
  void timePolicyRemovesTargetsAndExitsAfterFiveSessions() {
    TradePlan original = originalPlan();
    TradePlan changed = ExitPolicyCounterfactualAnalyzer.planForPolicy(original, Policy.TIME_BASED);

    assertThat(changed.entry()).isEqualTo(original.entry());
    assertThat(changed.stop()).isEqualByComparingTo(original.stop());
    assertThat(changed.targets()).isEmpty();
    assertThat(changed.trailing()).isInstanceOf(TradePlan.TrailingRule.None.class);
    assertThat(changed.invalidation()).isInstanceOf(TradePlan.Invalidation.None.class);
    assertThat(changed.maxHoldSessions()).isEqualTo(5);
  }

  @Test
  void breakoutStructurePolicyKeepsOnlyStructureInvalidationAmongAdaptiveExitRules() {
    TradePlan original = originalPlan();
    TradePlan changed =
        ExitPolicyCounterfactualAnalyzer.planForPolicy(original, Policy.BREAKOUT_STRUCTURE);

    assertThat(changed.entry()).isEqualTo(original.entry());
    assertThat(changed.stop()).isEqualByComparingTo(original.stop());
    assertThat(changed.targets()).isEqualTo(original.targets());
    assertThat(changed.trailing()).isInstanceOf(TradePlan.TrailingRule.None.class);
    assertThat(changed.invalidation()).isEqualTo(original.invalidation());
    assertThat(changed.maxHoldSessions()).isEqualTo(original.maxHoldSessions());
  }

  @Test
  void outOfSamplePoliciesStartWithEqualCapitalAndReportConfiguredPositionLimit() {
    var sessions = List.of(java.time.LocalDate.of(2024, 1, 2), java.time.LocalDate.of(2024, 1, 3));
    var settings =
        new PlanPortfolioSimulator.Settings(
            new BigDecimal("100000"),
            3,
            new BigDecimal("0.005"),
            new BigDecimal("0.20"),
            0,
            CostModel.free());
    var results =
        ExitPolicyCounterfactualAnalyzer.analyze(
            sessions,
            java.util.Map.of(),
            List.of(),
            settings,
            PlanPortfolioSimulator.index(java.util.Map.of()),
            sessions.get(0),
            null,
            "test-run",
            "test-setting");

    assertThat(results).hasSize(5);
    assertThat(results)
        .allSatisfy(result -> {
          assertThat(result.oosStartEquity()).isEqualByComparingTo("100000");
          assertThat(result.finalEquity()).isEqualByComparingTo("100000");
          assertThat(result.positionLimit()).isEqualTo(3);
          assertThat(result.maxOpenPositions()).isZero();
        });
  }

  @Test
  void matchedComparisonKeepsBaselineEntryCohortAndQuantityAcrossExitPolicies() {
    var d1 = java.time.LocalDate.of(2024, 1, 2);
    var d2 = java.time.LocalDate.of(2024, 1, 3);
    var d3 = java.time.LocalDate.of(2024, 1, 4);
    var sessions = List.of(d1, d2, d3);
    var bars =
        java.util.Map.of(
            1L,
            List.of(
                new com.auratrade.strategy.PlanExecutor.Bar(
                    d1,
                    new BigDecimal("99"),
                    new BigDecimal("101"),
                    new BigDecimal("98"),
                    new BigDecimal("100")),
                new com.auratrade.strategy.PlanExecutor.Bar(
                    d2,
                    new BigDecimal("100"),
                    new BigDecimal("102"),
                    new BigDecimal("99"),
                    new BigDecimal("101")),
                new com.auratrade.strategy.PlanExecutor.Bar(
                    d3,
                    new BigDecimal("102"),
                    new BigDecimal("106"),
                    new BigDecimal("101"),
                    new BigDecimal("105"))));
    var settings =
        new PlanPortfolioSimulator.Settings(
            new BigDecimal("100000"),
            3,
            new BigDecimal("0.005"),
            new BigDecimal("0.20"),
            0,
            CostModel.free());
    var plan =
        new TradePlan(
            new TradePlan.Entry(
                TradePlan.EntryType.NEXT_OPEN, new BigDecimal("100"), new BigDecimal("110"), 1),
            new BigDecimal("90"),
            "Initial stop",
            List.of(),
            new TradePlan.TrailingRule.None(),
            new TradePlan.Invalidation.None(),
            1);
    var signal = new PlanPortfolioSimulator.Signal(d1, 1L, "TEST", plan, BigDecimal.ONE);
    var marketData = PlanPortfolioSimulator.index(bars);
    var baseline =
        PlanPortfolioSimulator.run(sessions, bars, List.of(signal), settings, marketData);
    assertThat(baseline.trades()).hasSize(1);

    var results =
        ExitPolicyCounterfactualAnalyzer.analyze(
            sessions,
            bars,
            List.of(signal),
            settings,
            marketData,
            d1,
            null,
            "matched-test",
            "matched-setting");

    assertThat(results).hasSize(5);
    assertThat(results).allSatisfy(result -> assertThat(result.matchedTrades()).isEqualTo(1));
    assertThat(
            results.stream()
                .filter(result -> result.policy().equals("TIME_BASED"))
                .findFirst()
                .orElseThrow()
                .matchedOpenAtEnd())
        .isEqualTo(1);
    assertThat(
            results.stream()
                .filter(result -> !result.policy().equals("TIME_BASED"))
                .allMatch(result -> result.matchedClosedTrades() == 1))
        .isTrue();
  }
}
