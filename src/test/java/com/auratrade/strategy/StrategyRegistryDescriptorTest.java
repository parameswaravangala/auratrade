package com.auratrade.strategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The registry refuses misdescribed strategies at construction (ADR 0086, slice 1). */
class StrategyRegistryDescriptorTest {

  private static StrategyEvaluatorTest.ToyStrategy toyWith(StrategyDescriptor d) {
    var toy = new StrategyEvaluatorTest.ToyStrategy();
    toy.descriptor = d;
    return toy;
  }

  private static StrategyDescriptor positional() {
    return new StrategyDescriptor(
        TradingStyle.POSITIONAL,
        Timeframe.DAY,
        Cadence.EOD,
        UniverseScope.NIFTY500,
        Direction.LONG,
        new HoldingHorizon(HoldingHorizon.Unit.WEEKS, 4, 26),
        new RegimePolicy.Internal("test"));
  }

  @Test
  void aValidSwingStrategyIsAccepted() {
    var toy = new StrategyEvaluatorTest.ToyStrategy();
    assertThat(new StrategyRegistry(List.of(toy)).get("toy-strategy").descriptor().style())
        .isEqualTo(TradingStyle.SWING);
  }

  @Test
  void aStrategyWithoutADescriptorIsRefused() {
    assertThatThrownBy(() -> new StrategyRegistry(List.of(toyWith(null))))
        .hasMessageContaining("toy-strategy@1.0.0: no descriptor");
  }

  @Test
  void anUnsupportedStyleIsRefusedEvenThoughTheEnumHasIt() {
    assertThatThrownBy(() -> new StrategyRegistry(List.of(toyWith(positional()))))
        .hasMessageContaining("style POSITIONAL is not supported");
  }

  @Test
  void aDescriptorThatBreaksItsStylePolicyIsRefusedWithEveryProblem() {
    var bad =
        new StrategyDescriptor(
            TradingStyle.SWING,
            Timeframe.MINUTE_1,
            Cadence.EOD,
            UniverseScope.ALL_EQ,
            Direction.LONG,
            HoldingHorizon.minutes(5, 30),
            new RegimePolicy.Internal("test"));
    assertThatThrownBy(() -> new StrategyRegistry(List.of(toyWith(bad))))
        .hasMessageContaining("timeframe MINUTE_1")
        .hasMessageContaining("MINUTES");
  }

  @Test
  void aPinnedRegimePolicyIsRefusedUntilMethodologiesExist() {
    var pinned =
        StrategyDescriptor.swingDaily(
            UniverseScope.ALL_EQ,
            HoldingHorizon.sessions(3, 15),
            RegimePolicy.Pinned.blockingWhenUnsure(
                "nifty-trend", "1.0.0", Map.of("BEARISH", RegimePolicy.Action.BLOCK)));
    assertThatThrownBy(() -> new StrategyRegistry(List.of(toyWith(pinned))))
        .hasMessageContaining("nifty-trend@1.0.0 is not registered");
  }

  /**
   * Acceptance 7 (Issue #157): a future style needs only its own policy; the registry and the
   * descriptor contract host it unchanged. No production POSITIONAL strategy exists.
   */
  @Test
  void aFutureStyleIsHostedOnceItsPolicyIsRegistered() {
    var positionalPolicy =
        new StylePolicy(
            TradingStyle.POSITIONAL,
            Set.of(Timeframe.DAY),
            Set.of(Cadence.EOD),
            Set.of(HoldingHorizon.Unit.WEEKS),
            StylePolicy.Expiry.ENTRY_WINDOW);
    var styles =
        new StylePolicies(List.of(StylePolicy.swing(), StylePolicy.intraday(), positionalPolicy));
    var toy = toyWith(positional());
    assertThat(new StrategyRegistry(List.of(toy), styles).get("toy-strategy")).isSameAs(toy);
  }
}
