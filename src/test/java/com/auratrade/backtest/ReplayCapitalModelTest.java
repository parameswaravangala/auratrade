package com.auratrade.backtest;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReplayCapitalModelTest {
  private static final long VOLUME = 1_000_000L;

  private static BigDecimal p(String value) {
    return new BigDecimal(value);
  }

  private static ReplayCapitalModel.Settings settings(
      int maxPositions, int costBps, String participation) {
    return new ReplayCapitalModel.Settings(
        p("10000"), p("0.01"), p("0.2"), maxPositions, costBps, 0, 0, p(participation));
  }

  private static ReplayCapitalModel.Event event(long id, int minute, boolean entry, String price) {
    return new ReplayCapitalModel.Event(
        id,
        id,
        Instant.EPOCH.plusSeconds(minute * 60L),
        entry,
        price == null ? null : p(price),
        p("90"),
        1,
        p("90"),
        null,
        VOLUME);
  }

  @Test
  void enforcesSlotsAndAccountsForRoundTripCosts() {
    var settings = settings(1, 10, "1");
    var result =
        ReplayCapitalModel.calculate(
            settings,
            List.of(event(1, 1, true, "100"), event(2, 2, true, "100"), event(1, 3, false, "110")));
    assertThat(result.admitted()).isEqualTo(1);
    assertThat(result.rejected()).isEqualTo(1);
    assertThat(result.realizedNetPnl()).isEqualByComparingTo("97.90");
    assertThat(result.cash()).isEqualByComparingTo("10097.90");
  }

  @Test
  void valuesOpenPositionAtMinuteCloseAndMeasuresDrawdown() {
    var settings = settings(5, 0, "1");
    Instant first = Instant.EPOCH.plusSeconds(60);
    Instant second = first.plusSeconds(60);
    var result =
        ReplayCapitalModel.calculate(
            settings,
            List.of(event(1, 1, true, "100")),
            List.of(
                new ReplayCapitalModel.Mark(1, first, p("100")),
                new ReplayCapitalModel.Mark(1, second, p("95"))),
            List.of(Instant.EPOCH, first, second));
    assertThat(result.marketEquity()).isEqualByComparingTo("9950");
    assertThat(result.unrealizedGrossPnl()).isEqualByComparingTo("-50");
    assertThat(result.marketDrawdownPct()).isEqualByComparingTo("0.5");
    assertThat(result.equityCurve()).hasSize(3);
  }

  @Test
  void ambiguityNeverReleasesCashOrClaimsEquity() {
    var settings = settings(5, 0, "1");
    var result =
        ReplayCapitalModel.calculate(
            settings,
            List.of(event(1, 1, true, "100"), event(1, 2, false, null), event(2, 3, true, "100")));
    assertThat(result.ambiguous()).isEqualTo(1);
    assertThat(result.rejected()).isEqualTo(1);
    assertThat(result.cash()).isEqualByComparingTo("9000");
    assertThat(result.bookEquity()).isNull();
  }

  @Test
  void honorsModeledVolumeAndDoesNotInventAnIlliquidExit() {
    var settings = settings(5, 0, "0.01");
    var entered =
        new ReplayCapitalModel.Event(
            1, 1, Instant.EPOCH, true, p("100"), p("90"), 1, p("90"), p("101"), 250L);
    var exit =
        new ReplayCapitalModel.Event(
            1,
            1,
            Instant.EPOCH.plusSeconds(60),
            false,
            p("110"),
            p("90"),
            1,
            p("90"),
            p("101"),
            199L);
    var blocked = ReplayCapitalModel.calculate(settings, List.of(entered, exit));
    assertThat(blocked.admitted()).isEqualTo(1);
    assertThat(blocked.liquidityBlockedExits()).isEqualTo(1);
    assertThat(blocked.closed()).isZero();
    assertThat(blocked.cash()).isEqualByComparingTo("9800");
    assertThat(blocked.realizedNetPnl()).isZero();
  }

  @Test
  void missingTradedVolumeIsNeverExecutable() {
    var settings = settings(5, 0, "0.01");
    var noEntryVolume =
        new ReplayCapitalModel.Event(
            1, 1, Instant.EPOCH, true, p("100"), p("90"), 1, p("90"), null, null);
    var rejected = ReplayCapitalModel.calculate(settings, List.of(noEntryVolume));
    assertThat(rejected.admitted()).isZero();
    assertThat(rejected.rejected()).isEqualTo(1);

    var entered =
        new ReplayCapitalModel.Event(
            1, 1, Instant.EPOCH, true, p("100"), p("90"), 1, p("90"), null, 1000L);
    var noExitVolume =
        new ReplayCapitalModel.Event(
            1, 1, Instant.EPOCH.plusSeconds(60), false, p("110"), p("90"), 1, p("90"), null, null);
    var stuck = ReplayCapitalModel.calculate(settings, List.of(entered, noExitVolume));
    assertThat(stuck.admitted()).isEqualTo(1);
    assertThat(stuck.liquidityBlockedExits()).isEqualTo(1);
    assertThat(stuck.closed()).isZero();
    assertThat(stuck.realizedNetPnl()).isZero();
    assertThat(stuck.cash()).isEqualByComparingTo("9000");
  }

  @Test
  void sameMinuteExitAndReentryShareOneBarVolumeBudget() {
    // 1% of a 1,000-share bar is 10 shares; the exit uses all of them, so the re-entry gets none.
    var settings = settings(5, 0, "0.01");
    var reentry =
        new ReplayCapitalModel.Event(
            2, 1, Instant.EPOCH.plusSeconds(120), true, p("100"), p("90"), 1, p("90"), null, 1000L);
    var entered =
        new ReplayCapitalModel.Event(
            1, 1, Instant.EPOCH, true, p("100"), p("90"), 1, p("90"), null, 1000L);
    var exit =
        new ReplayCapitalModel.Event(
            1,
            1,
            Instant.EPOCH.plusSeconds(120),
            false,
            p("110"),
            p("90"),
            1,
            p("90"),
            null,
            1000L);
    var result = ReplayCapitalModel.calculate(settings, List.of(entered, exit, reentry));
    assertThat(result.admitted()).isEqualTo(1);
    assertThat(result.closed()).isEqualTo(1);
    assertThat(result.rejected()).isEqualTo(1);
    assertThat(result.open()).isZero();
  }

  @Test
  void includesAdverseSpreadAndSlippageInEntryCapAndNetPnl() {
    var settings =
        new ReplayCapitalModel.Settings(p("10000"), p("0.01"), p("0.2"), 5, 10, 20, 20, p("0.01"));
    var aboveCap =
        new ReplayCapitalModel.Event(
            1, 1, Instant.EPOCH, true, p("100"), p("90"), 1, p("90"), p("100.2"), 200L);
    assertThat(ReplayCapitalModel.calculate(settings, List.of(aboveCap)).rejected()).isEqualTo(1);

    var withinCap =
        new ReplayCapitalModel.Event(
            1, 1, Instant.EPOCH, true, p("100"), p("90"), 1, p("90"), p("101"), 200L);
    var exit =
        new ReplayCapitalModel.Event(
            1,
            1,
            Instant.EPOCH.plusSeconds(60),
            false,
            p("110"),
            p("90"),
            1,
            p("90"),
            p("101"),
            200L);
    var resolved = ReplayCapitalModel.calculate(settings, List.of(withinCap, exit));
    assertThat(resolved.closed()).isEqualTo(1);
    assertThat(resolved.costs()).isEqualByComparingTo("0.42");
    assertThat(resolved.realizedNetPnl()).isEqualByComparingTo("18.32");
    var independent =
        ReplayCapitalModel.independentNetReturn(settings.execution(), withinCap, exit);
    assertThat(independent)
        .hasValueSatisfying(result -> assertThat(result).isBetween(p("9.12"), p("9.13")));
    assertThat(ReplayCapitalModel.independentNetReturn(settings.execution(), aboveCap, exit))
        .isEmpty();
  }
}
