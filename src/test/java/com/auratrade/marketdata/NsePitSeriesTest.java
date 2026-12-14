package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.marketdata.CorporateActionPurposeClassifier.Kind;
import com.auratrade.marketdata.CorporateActionPurposeClassifier.Status;
import com.auratrade.marketdata.NsePitSeries.Action;
import com.auratrade.marketdata.NsePitSeries.Outcome;
import com.auratrade.marketdata.NsePitSeries.Result;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Synthetic bars and actions only (OM-27 item 3). Prices are invented, not NSE or Upstox data. The
 * calendar is the repository's own {@code nse-calendar.csv}, which covers 2014 to 2026; the 2017
 * fixture dates are ordinary sessions in it.
 */
class NsePitSeriesTest {

  private static final TradingCalendar CALENDAR = loadCalendar();
  private static final LocalDate START = LocalDate.of(2017, 9, 4);
  private static final LocalDate EX = LocalDate.of(2017, 9, 7);
  private static final LocalDate OBSERVED = LocalDate.of(2017, 8, 20);

  /** Last bar in the fixture, so every session up to the cutoff has a bar. */
  private static final LocalDate CUTOFF = LocalDate.of(2017, 9, 8);

  private static TradingCalendar loadCalendar() {
    try (InputStreamReader reader =
        new InputStreamReader(
            NsePitSeriesTest.class.getResourceAsStream("/calendar/nse-calendar.csv"),
            StandardCharsets.UTF_8)) {
      return TradingCalendar.fromCsv(reader);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Result run(List<Candle> bars, List<Action> actions, LocalDate cutoff) {
    return NsePitSeries.build(bars, actions, cutoff, START, CALENDAR);
  }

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
    Result r = run(bonusBars(), List.of(bonus(EX, OBSERVED, "0.5")), CUTOFF);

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
    Result r = run(bonusBars(), List.of(late), CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.READY);
    assertThat(r.research().orElseThrow().get(0).close()).isEqualByComparingTo("1000");
    assertThat(r.factors()).isEmpty();
    assertThat(r.actionsAfterCutoff()).isEqualTo(1);
  }

  @Test
  void anActionObservedOnTheCutoffSessionIsNotKnownBecauseTheDecisionIsEndOfDay() {
    Result r = run(bonusBars(), List.of(bonus(EX, CUTOFF, "0.5")), CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.READY);
    assertThat(r.research().orElseThrow().get(0).close()).isEqualByComparingTo("1000");
    assertThat(r.actionsAfterCutoff()).isEqualTo(1);
  }

  @Test
  void aBonusEffectiveAfterTheCutoffDoesNotAdjustBarsBeforeItsExDate() {
    LocalDate cutoff = LocalDate.of(2017, 9, 6);
    Result r = run(bonusBars(), List.of(bonus(EX, OBSERVED, "0.5")), cutoff);

    assertThat(r.outcome()).isEqualTo(Outcome.READY);
    assertThat(r.research().orElseThrow().get(0).close()).isEqualByComparingTo("1000");
    assertThat(r.research().orElseThrow().get(2).close()).isEqualByComparingTo("1000");
    assertThat(r.factors()).isEmpty();
    assertThat(r.barsAfterCutoff()).isEqualTo(2);
  }

  @Test
  void aDividendEffectiveAfterTheCutoffDoesNotChangeTotalReturn() {
    LocalDate cutoff = LocalDate.of(2017, 9, 6);
    Result r = run(bonusBars(), List.of(dividend(EX, OBSERVED, "50", "div-future")), cutoff);

    assertThat(r.outcome()).isEqualTo(Outcome.READY);
    assertThat(r.totalReturn().orElseThrow().get(0).close()).isEqualByComparingTo("1000");
    assertThat(r.factors()).isEmpty();
  }

  @Test
  void aKnownActionWithNoObservationDateBlocksTheSeries() {
    Result r = run(bonusBars(), List.of(bonus(EX, null, "0.5")), CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("provenance unknown"));
    assertThat(r.execution()).hasSize(5);
  }

  @Test
  void anActionWithoutASourceIdentityBlocksTheSeries() {
    Action unnamed =
        new Action(
            EX, OBSERVED, Kind.BONUS, Status.CLASSIFIED, new BigDecimal("0.5"), null, "", null);
    Action blank =
        new Action(
            EX, OBSERVED, Kind.BONUS, Status.CLASSIFIED, new BigDecimal("0.5"), null, "", " ");

    assertThat(run(bonusBars(), List.of(unnamed), CUTOFF).blockReasons())
        .anyMatch(s -> s.contains("no source identity"));
    assertThat(run(bonusBars(), List.of(blank), CUTOFF).outcome()).isEqualTo(Outcome.BLOCKED);
  }

  @Test
  void twoDifferentRevisionsOfOneSourceBlockInsteadOfBeingSummed() {
    Result r =
        run(
            bonusBars(),
            List.of(
                dividend(EX, OBSERVED, "30", "same-source"),
                dividend(EX, OBSERVED, "20", "same-source")),
            CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons())
        .anyMatch(s -> s.contains("conflicting revisions for source same-source"));
  }

  @Test
  void equivalentNumbersWithDifferentScaleAreOneRecord() {
    Result r =
        run(
            bonusBars(),
            List.of(
                dividend(EX, OBSERVED, "50", "div-1"), dividend(EX, OBSERVED, "50.00", "div-1")),
            CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.READY);
    assertThat(r.totalReturn().orElseThrow().get(0).close()).isEqualByComparingTo("950.0000");
    assertThat(r.factors()).hasSize(1);
  }

  @Test
  void barsAfterTheCutoffAreNeverUsed() {
    Result r = run(bonusBars(), List.of(), LocalDate.of(2017, 9, 6));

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
    Result r = run(gapped, List.of(), CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("do not match the trading sessions"));
    assertThat(r.research()).isEmpty();
  }

  @Test
  void missingLeadingHistoryBlocksEvenWhenTheRemainingBarsAreComplete() {
    List<Candle> lateStart = bonusBars().subList(1, 5);
    Result r = run(lateStart, List.of(), CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons())
        .anyMatch(
            s -> s.contains("from 2017-09-04") && s.contains("first difference at 2017-09-04"));
  }

  @Test
  void aCutoffOnANonTradingDayBlocksTheSeries() {
    // 9 Sep 2017 is a Saturday: the bars are complete to the Friday but the cutoff is not a
    // session.
    Result r = run(bonusBars(), List.of(), LocalDate.of(2017, 9, 9));

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("is not a trading session"));
  }

  @Test
  void anEmptySeriesIsNeverReady() {
    Result r = run(List.of(), List.of(), CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("do not match the trading sessions"));
  }

  @Test
  void anUncoveredYearBlocksTheSeries() {
    TradingCalendar other = new TradingCalendar(Set.of(), Set.of(), Set.of(2018));
    Result r = NsePitSeries.build(bonusBars(), List.of(), CUTOFF, START, other);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("does not cover 2017"));
  }

  @Test
  void aKnownRightsIssueBlocksTheAdjustedSeriesAndKeepsExecution() {
    Action rights =
        new Action(
            EX, OBSERVED, Kind.RIGHTS, Status.QUARANTINED, null, null, "issue price needed", "r-1");
    Result r = run(bonusBars(), List.of(rights), CUTOFF);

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
    Result r = run(bonusBars(), List.of(quarantined), CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("not classified"));
  }

  @Test
  void aFactorThatIsNotBelowOneBlocksTheSeries() {
    Result r = run(bonusBars(), List.of(bonus(EX, OBSERVED, "1")), CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("valid price factor"));
  }

  @Test
  void twoDifferentSplitsOnTheSameExDateBlockTheSeries() {
    Result r =
        run(bonusBars(), List.of(bonus(EX, OBSERVED, "0.5"), bonus(EX, OBSERVED, "0.25")), CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("more than one split or bonus"));
  }

  @Test
  void aDividendLeavesResearchUntouchedAndAdjustsOnlyTotalReturn() {
    Result r = run(bonusBars(), List.of(dividend(EX, OBSERVED, "50", "div-1")), CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.READY);
    assertThat(r.research().orElseThrow().get(0).close()).isEqualByComparingTo("1000");
    // Total return: prev close 1000, cash 50, factor 0.95 applied before the ex-date.
    assertThat(r.totalReturn().orElseThrow().get(0).close()).isEqualByComparingTo("950.0000");
    assertThat(r.totalReturn().orElseThrow().get(3).close()).isEqualByComparingTo("500");
  }

  @Test
  void aDividendNeverChangesVolume() {
    Result r = run(bonusBars(), List.of(dividend(EX, OBSERVED, "50", "div-1")), CUTOFF);

    assertThat(r.totalReturn().orElseThrow().get(0).volume()).isEqualTo(100L);
    assertThat(r.totalReturn().orElseThrow().get(0).volume())
        .isEqualTo(r.execution().get(0).volume());
  }

  @Test
  void aSplitAndADividendOnDifferentDatesCompoundWithVolumeScaledOnlyForTheSplit() {
    LocalDate divEx = LocalDate.of(2017, 9, 5);
    Result r =
        run(
            bonusBars(),
            List.of(bonus(EX, OBSERVED, "0.5"), dividend(divEx, OBSERVED, "50", "div-2")),
            CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.READY);
    // Bar on Sep 4 gets the split (x 0.5) and the dividend on Sep 5 (x 0.95): 1000 x 0.5 x 0.95.
    assertThat(r.totalReturn().orElseThrow().get(0).close()).isEqualByComparingTo("475.0000");
    // Volume follows the split only: 100 raw shares are 200 after the 1:1 bonus.
    assertThat(r.research().orElseThrow().get(0).volume()).isEqualTo(200L);
    assertThat(r.totalReturn().orElseThrow().get(0).volume()).isEqualTo(200L);
  }

  @Test
  void sameDateCashDividendsFromDifferentSourcesAggregateAndIdenticalRecordsCountOnce() {
    Action first = dividend(EX, OBSERVED, "30", "div-a");
    Action second = dividend(EX, OBSERVED, "20", "div-b");
    Result aggregated = run(bonusBars(), List.of(first, second), CUTOFF);
    Result duplicated = run(bonusBars(), List.of(first, first), CUTOFF);

    assertThat(aggregated.totalReturn().orElseThrow().get(0).close())
        .isEqualByComparingTo("950.0000");
    assertThat(duplicated.totalReturn().orElseThrow().get(0).close())
        .isEqualByComparingTo("970.0000");
    assertThat(duplicated.factors()).hasSize(1);
  }

  @Test
  void aDividendOnTheFirstBarHasNoPreviousSessionAndBlocks() {
    Result r =
        run(
            bonusBars(),
            List.of(dividend(LocalDate.of(2017, 9, 4), OBSERVED, "50", "div-first")),
            CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("no previous trading session"));
  }

  @Test
  void aDividendWithoutACashAmountBlocksTheSeries() {
    Result r = run(bonusBars(), List.of(dividend(EX, OBSERVED, null, "div-x")), CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("no cash amount"));
  }

  @Test
  void aDividendOnTheSameExDateAsASplitBlocksTheSeries() {
    Result r =
        run(
            bonusBars(),
            List.of(bonus(EX, OBSERVED, "0.5"), dividend(EX, OBSERVED, "50", "div-s")),
            CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("share ex-date"));
  }

  @Test
  void theSameInputsGiveTheSameHashAndAChangedActionChangesIt() {
    Result a = run(bonusBars(), List.of(bonus(EX, OBSERVED, "0.5")), CUTOFF);
    Result b = run(bonusBars(), List.of(bonus(EX, OBSERVED, "0.5")), CUTOFF);
    Result changed = run(bonusBars(), List.of(bonus(EX, OBSERVED, "0.4")), CUTOFF);

    assertThat(a.version()).isEqualTo(NsePitSeries.VERSION);
    assertThat(a.inputSha256()).isEqualTo(b.inputSha256()).hasSize(64);
    assertThat(changed.inputSha256()).isNotEqualTo(a.inputSha256());
  }

  @Test
  void theHashDependsOnSourceAndNotOnTheOrderOfTheInputs() {
    Action one = dividend(EX, OBSERVED, "30", "div-a");
    Action two = dividend(EX, OBSERVED, "20", "div-b");
    Action twoRenamed = dividend(EX, OBSERVED, "20", "div-c");

    Result ab = run(bonusBars(), List.of(one, two), CUTOFF);
    Result ba = run(bonusBars(), List.of(two, one), CUTOFF);
    Result renamed = run(bonusBars(), List.of(one, twoRenamed), CUTOFF);

    assertThat(ba.inputSha256()).isEqualTo(ab.inputSha256());
    assertThat(renamed.inputSha256()).isNotEqualTo(ab.inputSha256());
  }

  @Test
  void theExpectedStartIsPartOfTheHash() {
    Result fromSep4 = run(bonusBars(), List.of(), CUTOFF);
    Result fromSep5 =
        NsePitSeries.build(bonusBars(), List.of(), CUTOFF, LocalDate.of(2017, 9, 5), CALENDAR);

    assertThat(fromSep5.outcome()).isEqualTo(Outcome.READY);
    assertThat(fromSep5.inputSha256()).isNotEqualTo(fromSep4.inputSha256());
  }

  @Test
  void aLaterActionDoesNotChangeTheHashOfAnEarlierCutoff() {
    Result before = run(bonusBars(), List.of(), LocalDate.of(2017, 9, 6));
    Result withLater =
        run(
            bonusBars(),
            List.of(bonus(EX, LocalDate.of(2017, 9, 15), "0.5")),
            LocalDate.of(2017, 9, 6));

    assertThat(withLater.inputSha256()).isEqualTo(before.inputSha256());
  }

  @Test
  void aRejectedActionWithNoSourceChangesTheHashSoBlockedAndReadyInputsDiffer() {
    Action unnamed =
        new Action(
            EX, OBSERVED, Kind.BONUS, Status.CLASSIFIED, new BigDecimal("0.5"), null, "", null);
    Result ready = run(bonusBars(), List.of(), CUTOFF);
    Result blocked = run(bonusBars(), List.of(unnamed), CUTOFF);

    assertThat(ready.outcome()).isEqualTo(Outcome.READY);
    assertThat(blocked.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(blocked.inputSha256()).isNotEqualTo(ready.inputSha256());
  }

  @Test
  void aCalendarThatDoesNotCoverTheIntervalGivesADifferentHashFromTheRepositoryCalendar() {
    TradingCalendar other = new TradingCalendar(Set.of(), Set.of(), Set.of(2018));
    Result blocked = NsePitSeries.build(bonusBars(), List.of(), CUTOFF, START, other);
    Result ready = run(bonusBars(), List.of(), CUTOFF);

    assertThat(blocked.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(blocked.inputSha256()).isNotEqualTo(ready.inputSha256());
  }

  @Test
  void barsBeforeTheExpectedStartAreNotValidatedAndDoNotChangeTheResult() {
    // A Saturday bar and a bar on a non-session date before the expected start must not reach the
    // series or the hash, so they cannot make an otherwise complete series READY or BLOCKED.
    List<Candle> withEarlier =
        new ArrayList<>(
            List.of(
                bar(LocalDate.of(2017, 8, 31), "900", 50),
                bar(LocalDate.of(2017, 9, 2), "950", 60)));
    withEarlier.addAll(bonusBars());
    Result plain = run(bonusBars(), List.of(), CUTOFF);
    Result earlier = run(withEarlier, List.of(), CUTOFF);

    assertThat(earlier.outcome()).isEqualTo(Outcome.READY);
    assertThat(earlier.execution()).hasSize(5);
    assertThat(earlier.execution().get(0).tradingDate()).isEqualTo(START);
    assertThat(earlier.inputSha256()).isEqualTo(plain.inputSha256());
  }
}
