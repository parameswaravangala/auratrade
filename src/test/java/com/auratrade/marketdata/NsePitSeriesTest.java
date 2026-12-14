package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.marketdata.CorporateActionPurposeClassifier.Kind;
import com.auratrade.marketdata.CorporateActionPurposeClassifier.Status;
import com.auratrade.marketdata.NsePitSeries.Action;
import com.auratrade.marketdata.NsePitSeries.Outcome;
import com.auratrade.marketdata.NsePitSeries.Result;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Synthetic bars, actions and calendar only (OM-27 item 3). Prices are invented, not NSE or Upstox
 * data. The calendar is a synthetic one with no holidays and every year of 2017 covered, so the
 * fixtures do not depend on any real exchange holiday list.
 */
class NsePitSeriesTest {

  private static final TradingCalendar CALENDAR =
      new TradingCalendar(Set.of(), Set.of(), Set.of(2017));
  private static final LocalDate EX = LocalDate.of(2017, 9, 7);
  private static final LocalDate OBSERVED = LocalDate.of(2017, 8, 20);

  /** Last bar in the fixture, so every session up to the cutoff has a bar. */
  private static final LocalDate CUTOFF = LocalDate.of(2017, 9, 8);

  private static Candle bar(LocalDate day, String close, long volume) {
    BigDecimal c = new BigDecimal(close);
    return Candle.daily(day, c, c.add(BigDecimal.ONE), c.subtract(BigDecimal.ONE), c, volume);
  }

  /** Sep 4 to Sep 8 2017, raw closes 1000 before the ex-date and 500 from it (a 1:1 bonus). */
  private static List<Candle> bonusBars() {
    return List.of(
        bar(LocalDate.of(2017, 9, 4), "1000", 100),
        bar(LocalDate.of(2017, 9, 5), "1000", 100),
        bar(LocalDate.of(2017, 9, 6), "1000", 100),
        bar(LocalDate.of(2017, 9, 7), "500", 200),
        bar(LocalDate.of(2017, 9, 8), "505", 200));
  }

  private static Action bonus(LocalDate exDate, LocalDate observed, String factor) {
    return new Action(
        exDate,
        observed,
        Kind.BONUS,
        Status.CLASSIFIED,
        factor == null ? null : new BigDecimal(factor),
        null,
        "",
        "synthetic-bonus-" + exDate);
  }

  private static Action dividend(LocalDate exDate, LocalDate observed, String cash, String source) {
    return new Action(
        exDate,
        observed,
        Kind.DIVIDEND,
        Status.CLASSIFIED,
        null,
        cash == null ? null : new BigDecimal(cash),
        "",
        source);
  }

  @Test
  void aKnownBonusAdjustsResearchPricesBeforeExDateAndLeavesExecutionRaw() {
    Result r =
        NsePitSeries.build(bonusBars(), List.of(bonus(EX, OBSERVED, "0.5")), CUTOFF, CALENDAR);

    assertThat(r.outcome()).isEqualTo(Outcome.READY);
    assertThat(r.execution().get(0).close()).isEqualByComparingTo("1000");
    assertThat(r.research().orElseThrow().get(0).close()).isEqualByComparingTo("500.0000");
    assertThat(r.research().orElseThrow().get(0).volume()).isEqualTo(200L);
    assertThat(r.research().orElseThrow().get(3).close()).isEqualByComparingTo("500");
    assertThat(r.factors()).hasSize(1);
    assertThat(r.factors().get(0).quantityFactor()).isEqualByComparingTo("2");
  }

  @Test
  void anActionLearnedAfterTheCutoffIsIgnoredEvenWhenItsExDateIsEarlier() {
    Action late = bonus(EX, LocalDate.of(2017, 9, 15), "0.5");
    Result r = NsePitSeries.build(bonusBars(), List.of(late), CUTOFF, CALENDAR);

    assertThat(r.outcome()).isEqualTo(Outcome.READY);
    assertThat(r.research().orElseThrow().get(0).close()).isEqualByComparingTo("1000");
    assertThat(r.factors()).isEmpty();
    assertThat(r.actionsAfterCutoff()).isEqualTo(1);
  }

  @Test
  void anActionObservedOnTheCutoffSessionIsNotKnownBecauseTheDecisionIsEndOfDay() {
    Action sameDay = bonus(EX, CUTOFF, "0.5");
    Result r = NsePitSeries.build(bonusBars(), List.of(sameDay), CUTOFF, CALENDAR);

    assertThat(r.outcome()).isEqualTo(Outcome.READY);
    assertThat(r.research().orElseThrow().get(0).close()).isEqualByComparingTo("1000");
    assertThat(r.actionsAfterCutoff()).isEqualTo(1);
  }

  @Test
  void aBonusEffectiveAfterTheCutoffDoesNotAdjustBarsBeforeItsExDate() {
    // Known at the cutoff (observed earlier) but ex-date is later: no earlier bar may move.
    LocalDate cutoff = LocalDate.of(2017, 9, 6);
    Result r =
        NsePitSeries.build(bonusBars(), List.of(bonus(EX, OBSERVED, "0.5")), cutoff, CALENDAR);

    assertThat(r.outcome()).isEqualTo(Outcome.READY);
    assertThat(r.research().orElseThrow().get(0).close()).isEqualByComparingTo("1000");
    assertThat(r.research().orElseThrow().get(2).close()).isEqualByComparingTo("1000");
    assertThat(r.factors()).isEmpty();
    assertThat(r.barsAfterCutoff()).isEqualTo(2);
  }

  @Test
  void aDividendEffectiveAfterTheCutoffDoesNotChangeTotalReturn() {
    LocalDate cutoff = LocalDate.of(2017, 9, 6);
    Result r =
        NsePitSeries.build(
            bonusBars(), List.of(dividend(EX, OBSERVED, "50", "div-future")), cutoff, CALENDAR);

    assertThat(r.outcome()).isEqualTo(Outcome.READY);
    assertThat(r.totalReturn().orElseThrow().get(0).close()).isEqualByComparingTo("1000");
    assertThat(r.factors()).isEmpty();
  }

  @Test
  void aKnownActionWithNoObservationDateBlocksTheSeries() {
    Action unknown = bonus(EX, null, "0.5");
    Result r = NsePitSeries.build(bonusBars(), List.of(unknown), CUTOFF, CALENDAR);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("provenance unknown"));
    assertThat(r.execution()).hasSize(5);
  }

  @Test
  void barsAfterTheCutoffAreNeverUsed() {
    Result r = NsePitSeries.build(bonusBars(), List.of(), LocalDate.of(2017, 9, 6), CALENDAR);

    assertThat(r.execution()).hasSize(3);
    assertThat(r.research().orElseThrow()).hasSize(3);
    assertThat(r.barsAfterCutoff()).isEqualTo(2);
  }

  @Test
  void aGapInTheSessionsBlocksTheReadyResult() {
    List<Candle> gapped =
        List.of(
            bar(LocalDate.of(2017, 9, 4), "1000", 100),
            bar(LocalDate.of(2017, 9, 6), "1000", 100),
            bar(LocalDate.of(2017, 9, 7), "1000", 100),
            bar(LocalDate.of(2017, 9, 8), "1000", 100));
    Result r = NsePitSeries.build(gapped, List.of(), CUTOFF, CALENDAR);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("do not match the trading sessions"));
    assertThat(r.research()).isEmpty();
  }

  @Test
  void anEmptySeriesIsNeverReady() {
    Result r = NsePitSeries.build(List.of(), List.of(), CUTOFF, CALENDAR);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("no bars"));
  }

  @Test
  void anUncoveredYearBlocksTheSeries() {
    TradingCalendar other = new TradingCalendar(Set.of(), Set.of(), Set.of(2018));
    Result r = NsePitSeries.build(bonusBars(), List.of(), CUTOFF, other);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("does not cover 2017"));
  }

  @Test
  void aKnownRightsIssueBlocksTheAdjustedSeriesAndKeepsExecution() {
    Action rights =
        new Action(
            EX, OBSERVED, Kind.RIGHTS, Status.QUARANTINED, null, null, "issue price needed", "r-1");
    Result r = NsePitSeries.build(bonusBars(), List.of(rights), CUTOFF, CALENDAR);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.research()).isEmpty();
    assertThat(r.totalReturn()).isEmpty();
    assertThat(r.execution()).hasSize(5);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("RIGHTS"));
  }

  @Test
  void aQuarantinedBonusBlocksTheSeries() {
    Action quarantined =
        new Action(
            EX, OBSERVED, Kind.BONUS, Status.QUARANTINED, null, null, "ratio not stated", "q-1");
    Result r = NsePitSeries.build(bonusBars(), List.of(quarantined), CUTOFF, CALENDAR);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("not classified"));
  }

  @Test
  void aFactorThatIsNotBelowOneBlocksTheSeries() {
    Result r = NsePitSeries.build(bonusBars(), List.of(bonus(EX, OBSERVED, "1")), CUTOFF, CALENDAR);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("valid price factor"));
  }

  @Test
  void twoDifferentSplitsOnTheSameExDateBlockTheSeries() {
    Result r =
        NsePitSeries.build(
            bonusBars(),
            List.of(bonus(EX, OBSERVED, "0.5"), bonus(EX, OBSERVED, "0.25")),
            CUTOFF,
            CALENDAR);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("more than one split or bonus"));
  }

  @Test
  void aDividendLeavesResearchUntouchedAndAdjustsOnlyTotalReturn() {
    Result r =
        NsePitSeries.build(
            bonusBars(), List.of(dividend(EX, OBSERVED, "50", "div-1")), CUTOFF, CALENDAR);

    assertThat(r.outcome()).isEqualTo(Outcome.READY);
    assertThat(r.research().orElseThrow().get(0).close()).isEqualByComparingTo("1000");
    // Total return: prev close 1000, cash 50, factor 0.95 applied before the ex-date.
    assertThat(r.totalReturn().orElseThrow().get(0).close()).isEqualByComparingTo("950.0000");
    assertThat(r.totalReturn().orElseThrow().get(3).close()).isEqualByComparingTo("500");
  }

  @Test
  void aDividendNeverChangesVolume() {
    Result r =
        NsePitSeries.build(
            bonusBars(), List.of(dividend(EX, OBSERVED, "50", "div-1")), CUTOFF, CALENDAR);

    assertThat(r.totalReturn().orElseThrow().get(0).volume()).isEqualTo(100L);
    assertThat(r.totalReturn().orElseThrow().get(0).volume())
        .isEqualTo(r.execution().get(0).volume());
  }

  @Test
  void aSplitAndADividendOnDifferentDatesCompoundWithVolumeScaledOnlyForTheSplit() {
    LocalDate divEx = LocalDate.of(2017, 9, 5);
    Result r =
        NsePitSeries.build(
            bonusBars(),
            List.of(bonus(EX, OBSERVED, "0.5"), dividend(divEx, OBSERVED, "50", "div-2")),
            CUTOFF,
            CALENDAR);

    assertThat(r.outcome()).isEqualTo(Outcome.READY);
    // Bar on Sep 4 gets the split (x 0.5) and the dividend on Sep 5 (x 0.95): 1000 x 0.5 x 0.95.
    assertThat(r.totalReturn().orElseThrow().get(0).close()).isEqualByComparingTo("475.0000");
    // Volume follows the split only: 100 raw shares are 200 after the 1:1 bonus.
    assertThat(r.research().orElseThrow().get(0).volume()).isEqualTo(200L);
    assertThat(r.totalReturn().orElseThrow().get(0).volume()).isEqualTo(200L);
  }

  @Test
  void sameDateCashDividendsAggregateAndIdenticalDuplicatesCountOnce() {
    Action first = dividend(EX, OBSERVED, "30", "div-a");
    Action second = dividend(EX, OBSERVED, "20", "div-b");
    Result aggregated = NsePitSeries.build(bonusBars(), List.of(first, second), CUTOFF, CALENDAR);
    Result duplicated = NsePitSeries.build(bonusBars(), List.of(first, first), CUTOFF, CALENDAR);

    assertThat(aggregated.totalReturn().orElseThrow().get(0).close())
        .isEqualByComparingTo("950.0000");
    assertThat(duplicated.totalReturn().orElseThrow().get(0).close())
        .isEqualByComparingTo("970.0000");
    assertThat(duplicated.factors()).hasSize(1);
  }

  @Test
  void aDividendOnTheFirstBarHasNoPreviousSessionAndBlocks() {
    Result r =
        NsePitSeries.build(
            bonusBars(),
            List.of(dividend(LocalDate.of(2017, 9, 4), OBSERVED, "50", "div-first")),
            CUTOFF,
            CALENDAR);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("no previous trading session"));
  }

  @Test
  void aDividendWithoutACashAmountBlocksTheSeries() {
    Result r =
        NsePitSeries.build(
            bonusBars(), List.of(dividend(EX, OBSERVED, null, "div-x")), CUTOFF, CALENDAR);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("no cash amount"));
  }

  @Test
  void aDividendOnTheSameExDateAsASplitBlocksTheSeries() {
    Result r =
        NsePitSeries.build(
            bonusBars(),
            List.of(bonus(EX, OBSERVED, "0.5"), dividend(EX, OBSERVED, "50", "div-s")),
            CUTOFF,
            CALENDAR);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("share ex-date"));
  }

  @Test
  void theSameInputsGiveTheSameHashAndAChangedActionChangesIt() {
    Result a =
        NsePitSeries.build(bonusBars(), List.of(bonus(EX, OBSERVED, "0.5")), CUTOFF, CALENDAR);
    Result b =
        NsePitSeries.build(bonusBars(), List.of(bonus(EX, OBSERVED, "0.5")), CUTOFF, CALENDAR);
    Result changed =
        NsePitSeries.build(bonusBars(), List.of(bonus(EX, OBSERVED, "0.4")), CUTOFF, CALENDAR);

    assertThat(a.version()).isEqualTo(NsePitSeries.VERSION);
    assertThat(a.inputSha256()).isEqualTo(b.inputSha256()).hasSize(64);
    assertThat(changed.inputSha256()).isNotEqualTo(a.inputSha256());
  }

  @Test
  void theHashDependsOnSourceAndReasonAndNotOnTheOrderOfTheInputs() {
    Action one = dividend(EX, OBSERVED, "30", "div-a");
    Action two = dividend(EX, OBSERVED, "20", "div-b");
    Action twoRenamed = dividend(EX, OBSERVED, "20", "div-c");

    Result ab = NsePitSeries.build(bonusBars(), List.of(one, two), CUTOFF, CALENDAR);
    Result ba = NsePitSeries.build(bonusBars(), List.of(two, one), CUTOFF, CALENDAR);
    Result renamed = NsePitSeries.build(bonusBars(), List.of(one, twoRenamed), CUTOFF, CALENDAR);

    assertThat(ba.inputSha256()).isEqualTo(ab.inputSha256());
    assertThat(renamed.inputSha256()).isNotEqualTo(ab.inputSha256());
  }

  @Test
  void aLaterActionDoesNotChangeTheHashOfAnEarlierCutoff() {
    Result before = NsePitSeries.build(bonusBars(), List.of(), LocalDate.of(2017, 9, 6), CALENDAR);
    Result withLater =
        NsePitSeries.build(
            bonusBars(),
            List.of(bonus(EX, LocalDate.of(2017, 9, 15), "0.5")),
            LocalDate.of(2017, 9, 6),
            CALENDAR);

    assertThat(withLater.inputSha256()).isEqualTo(before.inputSha256());
  }
}
