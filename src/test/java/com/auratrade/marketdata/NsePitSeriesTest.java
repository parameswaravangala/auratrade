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
import org.junit.jupiter.api.Test;

/** Synthetic bars and actions only (OM-27 item 3). Prices are invented, not NSE or Upstox data. */
class NsePitSeriesTest {

  private static final LocalDate EX = LocalDate.of(2017, 9, 7);
  private static final LocalDate OBSERVED = LocalDate.of(2017, 8, 20);
  private static final LocalDate CUTOFF = LocalDate.of(2017, 9, 12);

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
        "");
  }

  @Test
  void aKnownBonusAdjustsResearchPricesBeforeExDateAndLeavesExecutionRaw() {
    Result r = NsePitSeries.build(bonusBars(), List.of(bonus(EX, OBSERVED, "0.5")), CUTOFF);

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
    Result r = NsePitSeries.build(bonusBars(), List.of(late), CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.READY);
    assertThat(r.research().orElseThrow().get(0).close()).isEqualByComparingTo("1000");
    assertThat(r.factors()).isEmpty();
    assertThat(r.actionsAfterCutoff()).isEqualTo(1);
  }

  @Test
  void barsAfterTheCutoffAreNeverUsed() {
    Result r = NsePitSeries.build(bonusBars(), List.of(), LocalDate.of(2017, 9, 6));

    assertThat(r.execution()).hasSize(3);
    assertThat(r.research().orElseThrow()).hasSize(3);
    assertThat(r.barsAfterCutoff()).isEqualTo(2);
  }

  @Test
  void aKnownRightsIssueBlocksTheAdjustedSeriesAndKeepsExecution() {
    Action rights =
        new Action(EX, OBSERVED, Kind.RIGHTS, Status.QUARANTINED, null, null, "issue price needed");
    Result r = NsePitSeries.build(bonusBars(), List.of(rights), CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.research()).isEmpty();
    assertThat(r.totalReturn()).isEmpty();
    assertThat(r.execution()).hasSize(5);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("RIGHTS"));
  }

  @Test
  void aQuarantinedBonusBlocksTheSeries() {
    Action quarantined =
        new Action(EX, OBSERVED, Kind.BONUS, Status.QUARANTINED, null, null, "ratio not stated");
    Result r = NsePitSeries.build(bonusBars(), List.of(quarantined), CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("not classified"));
  }

  @Test
  void aFactorThatIsNotBelowOneBlocksTheSeries() {
    Result r = NsePitSeries.build(bonusBars(), List.of(bonus(EX, OBSERVED, "1")), CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("valid price factor"));
  }

  @Test
  void aDividendLeavesResearchUntouchedAndAdjustsOnlyTotalReturn() {
    Action dividend =
        new Action(EX, OBSERVED, Kind.DIVIDEND, Status.CLASSIFIED, null, new BigDecimal("50"), "");
    Result r = NsePitSeries.build(bonusBars(), List.of(dividend), CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.READY);
    // Research: no factor, so the raw close before the ex-date stays 1000.
    assertThat(r.research().orElseThrow().get(0).close()).isEqualByComparingTo("1000");
    // Total return: prev close 1000, cash 50, factor 0.95 applied before the ex-date.
    assertThat(r.totalReturn().orElseThrow().get(0).close()).isEqualByComparingTo("950.0000");
    assertThat(r.totalReturn().orElseThrow().get(3).close()).isEqualByComparingTo("500");
  }

  @Test
  void aDividendWithoutACashAmountBlocksTheSeries() {
    Action dividend = new Action(EX, OBSERVED, Kind.DIVIDEND, Status.CLASSIFIED, null, null, "");
    Result r = NsePitSeries.build(bonusBars(), List.of(dividend), CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("no cash amount"));
  }

  @Test
  void aDividendOnTheSameExDateAsASplitBlocksTheSeries() {
    Action dividend =
        new Action(EX, OBSERVED, Kind.DIVIDEND, Status.CLASSIFIED, null, new BigDecimal("50"), "");
    Result r =
        NsePitSeries.build(bonusBars(), List.of(bonus(EX, OBSERVED, "0.5"), dividend), CUTOFF);

    assertThat(r.outcome()).isEqualTo(Outcome.BLOCKED);
    assertThat(r.blockReasons()).anyMatch(s -> s.contains("share ex-date"));
  }

  @Test
  void theSameInputsGiveTheSameHashAndAChangedActionChangesIt() {
    Result a = NsePitSeries.build(bonusBars(), List.of(bonus(EX, OBSERVED, "0.5")), CUTOFF);
    Result b = NsePitSeries.build(bonusBars(), List.of(bonus(EX, OBSERVED, "0.5")), CUTOFF);
    Result changed = NsePitSeries.build(bonusBars(), List.of(bonus(EX, OBSERVED, "0.4")), CUTOFF);

    assertThat(a.version()).isEqualTo(NsePitSeries.VERSION);
    assertThat(a.inputSha256()).isEqualTo(b.inputSha256()).hasSize(64);
    assertThat(changed.inputSha256()).isNotEqualTo(a.inputSha256());
  }

  @Test
  void aLaterActionDoesNotChangeTheHashOfAnEarlierCutoff() {
    Result before = NsePitSeries.build(bonusBars(), List.of(), CUTOFF);
    Result withLater =
        NsePitSeries.build(
            bonusBars(), List.of(bonus(EX, LocalDate.of(2017, 9, 15), "0.5")), CUTOFF);

    assertThat(withLater.inputSha256()).isEqualTo(before.inputSha256());
  }
}
