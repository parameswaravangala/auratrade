package com.auratrade.strategy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class StrategyDescriptorTest {

  private static final RegimePolicy INTERNAL = new RegimePolicy.Internal("parameter");

  private static final Map<String, RegimePolicy.Action> BEARISH_BLOCKS =
      Map.of("BEARISH", RegimePolicy.Action.BLOCK);

  private static RegimePolicy.Pinned pinned(String version, Map<String, RegimePolicy.Action> m) {
    return RegimePolicy.Pinned.blockingWhenUnsure("nifty-trend", version, m);
  }

  private static StrategyDescriptor withStyle(TradingStyle style) {
    return new StrategyDescriptor(
        style,
        Timeframe.DAY,
        Cadence.EOD,
        UniverseScope.ALL_EQ,
        Direction.LONG,
        HoldingHorizon.sessions(1, 2),
        INTERNAL);
  }

  private static StylePolicy positionalPolicyWith(Set<Timeframe> timeframes) {
    return new StylePolicy(
        TradingStyle.POSITIONAL,
        timeframes,
        Set.of(Cadence.EOD),
        Set.of(HoldingHorizon.Unit.WEEKS),
        StylePolicy.Expiry.ENTRY_WINDOW);
  }

  private static StrategyDescriptor swing(HoldingHorizon h) {
    return StrategyDescriptor.swingDaily(UniverseScope.ALL_EQ, h, INTERNAL);
  }

  private static StrategyDescriptor of(
      TradingStyle style, Timeframe tf, Cadence cadence, HoldingHorizon h) {
    return new StrategyDescriptor(
        style, tf, cadence, UniverseScope.NIFTY500, Direction.LONG, h, INTERNAL);
  }

  @Test
  void aHorizonNeedsAPositiveMinimumAndAMaximumNotBelowIt() {
    assertThat(HoldingHorizon.sessions(3, 15).toString()).isEqualTo("3-15 SESSIONS");
    assertThat(HoldingHorizon.minutes(1, 1).max()).isEqualTo(1);
    assertThatThrownBy(() -> HoldingHorizon.sessions(0, 5)).hasMessageContaining("at least 1");
    assertThatThrownBy(() -> HoldingHorizon.sessions(10, 5)).hasMessageContaining("below min");
  }

  @Test
  void everyDescriptorFieldIsRequired() {
    assertThatThrownBy(() -> withStyle(null)).isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> swing(null)).isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> StrategyDescriptor.swingDaily(UniverseScope.ALL_EQ, null, null))
        .isInstanceOf(NullPointerException.class);
  }

  @Test
  void anInternalRegimePolicySaysHowTheStrategyHandlesTheRegime() {
    assertThatThrownBy(() -> new RegimePolicy.Internal(" ")).hasMessageContaining("say how");
  }

  @Test
  void aPinnedRegimePolicyNamesAnExactVersionAndBlocksWhenUnsure() {
    var p = pinned("1.0.0", BEARISH_BLOCKS);
    assertThat(p.onUnknown()).isEqualTo(RegimePolicy.Action.BLOCK);
    assertThat(p.onStale()).isEqualTo(RegimePolicy.Action.BLOCK);
    assertThatThrownBy(() -> pinned("latest", BEARISH_BLOCKS)).hasMessageContaining("1.0.0");
    assertThatThrownBy(() -> pinned("1.0.0", Map.of())).hasMessageContaining("at least one");
  }

  @Test
  void onlySwingAndIntradayAreSupportedToday() {
    StylePolicies styles = StylePolicies.standard();
    assertThat(styles.supports(TradingStyle.SWING)).isTrue();
    assertThat(styles.supports(TradingStyle.INTRADAY)).isTrue();
    assertThat(styles.supports(TradingStyle.POSITIONAL)).isFalse();
    assertThat(styles.supports(TradingStyle.LONG_TERM)).isFalse();
    assertThat(
            styles.violations(
                of(
                    TradingStyle.POSITIONAL,
                    Timeframe.DAY,
                    Cadence.EOD,
                    HoldingHorizon.sessions(20, 120))))
        .singleElement()
        .asString()
        .contains("not supported");
  }

  @Test
  void aSwingDescriptorMustUseDailyBarsAfterEndOfDayHeldForSessions() {
    StylePolicies styles = StylePolicies.standard();
    assertThat(styles.violations(swing(HoldingHorizon.sessions(3, 15)))).isEmpty();
    assertThat(
            styles.violations(
                of(
                    TradingStyle.SWING,
                    Timeframe.MINUTE_1,
                    Cadence.ON_CANDLE_CLOSE,
                    HoldingHorizon.minutes(5, 60))))
        .hasSize(3)
        .anyMatch(v -> v.contains("timeframe MINUTE_1"))
        .anyMatch(v -> v.contains("cadence ON_CANDLE_CLOSE"))
        .anyMatch(v -> v.contains("MINUTES"));
  }

  @Test
  void anIntradayDescriptorMustUseMinuteBarsOnEachCandleHeldForMinutes() {
    StylePolicies styles = StylePolicies.standard();
    assertThat(
            styles.violations(
                of(
                    TradingStyle.INTRADAY,
                    Timeframe.MINUTE_1,
                    Cadence.ON_CANDLE_CLOSE,
                    HoldingHorizon.minutes(1, 375))))
        .isEmpty();
    assertThat(
            styles.violations(
                of(
                    TradingStyle.INTRADAY,
                    Timeframe.DAY,
                    Cadence.EOD,
                    HoldingHorizon.sessions(1, 2))))
        .hasSize(3);
  }

  @Test
  void eachStyleHasAtMostOnePolicyAndAPolicyMustAllowSomething() {
    assertThatThrownBy(() -> new StylePolicies(List.of(StylePolicy.swing(), StylePolicy.swing())))
        .hasMessageContaining("two policies");
    assertThatThrownBy(() -> positionalPolicyWith(Set.of())).hasMessageContaining("must allow");
    assertThat(StylePolicy.swing().expiry()).isEqualTo(StylePolicy.Expiry.ENTRY_WINDOW);
    assertThat(StylePolicy.intraday().expiry()).isEqualTo(StylePolicy.Expiry.SAME_SESSION);
  }

  @Test
  void thePlannedIntradayDescriptorsConformAndCoverTheWholeSession() {
    StylePolicies styles = StylePolicies.standard();
    assertThat(IntradayDescriptors.all())
        .extracting(IntradayDescriptors.Planned::ref)
        .containsExactly("opening-range-breakout@1.0.0", "vwap-reclaim@1.0.0");
    for (var p : IntradayDescriptors.all()) {
      assertThat(styles.violations(p.descriptor())).as(p.ref()).isEmpty();
      assertThat(Strategy.ID.matcher(p.id()).matches()).as(p.ref()).isTrue();
      assertThat(p.descriptor().horizon().max()).isEqualTo(IntradayDescriptors.SESSION_MINUTES);
    }
    assertThat(IntradayDescriptors.SESSION_MINUTES).isEqualTo(375);
  }
}
