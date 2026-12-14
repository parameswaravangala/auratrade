package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.CorporateActionPurposeClassifier.Kind;
import com.auratrade.marketdata.CorporateActionPurposeClassifier.Status;
import com.auratrade.marketdata.NsePitEvidence.Provenance;
import com.auratrade.marketdata.NsePitSeries.Action;
import com.auratrade.marketdata.NsePitSeries.AppliedFactor;
import com.auratrade.marketdata.NsePitSeries.Outcome;
import com.auratrade.marketdata.NsePitSeries.Result;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/**
 * Evidence rows for the point-in-time series (OM-27 item 3), in an isolated test database.
 *
 * <p>Synthetic bars only. Every test runs in its own transaction, which is rolled back afterwards,
 * so no evidence row survives a test and no test needs the table to be truncated. A refused
 * statement aborts its transaction, so each refusal runs inside a savepoint that is rolled back.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
class NsePitEvidenceIT extends PostgresIntegrationTest {

  private static final LocalDate CUTOFF = LocalDate.of(2017, 9, 7);
  private static final LocalDate START = LocalDate.of(2017, 9, 4);
  private static final LocalDate LATER_START = LocalDate.of(2017, 9, 5);
  private static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");

  @Autowired JdbcClient jdbc;
  @Autowired NsePitEvidence evidence;
  @Autowired TradingCalendar calendar;

  private long newInstrument(String isin) {
    jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'EQ', :symbol, 'EQ', 'EQ', 'SYNTHETIC', :isin, 0.05, 1,
                    '2014-01-01', '2026-12-13')
            """)
        .param("symbol", "EV" + isin.substring(isin.length() - 4))
        .param("isin", isin)
        .update();
    return jdbc.sql("select id from instrument where isin = :isin")
        .param("isin", isin)
        .query(Long.class)
        .single();
  }

  private static Candle bar(LocalDate day, String close, long volume) {
    BigDecimal c = new BigDecimal(close);
    return Candle.daily(day, c, c.add(BigDecimal.ONE), c.subtract(BigDecimal.ONE), c, volume);
  }

  private static List<Candle> bars() {
    return List.of(
        bar(LocalDate.of(2017, 9, 4), "1000", 100),
        bar(LocalDate.of(2017, 9, 5), "1000", 100),
        bar(LocalDate.of(2017, 9, 6), "1000", 100),
        bar(LocalDate.of(2017, 9, 7), "500", 200));
  }

  private static Action bonusAction(String sourceRef, LocalDate observedOn) {
    return new Action(
        LocalDate.of(2017, 9, 7),
        observedOn,
        Kind.BONUS,
        Status.CLASSIFIED,
        new BigDecimal("0.5"),
        null,
        "",
        sourceRef);
  }

  private Result readyResult() {
    return NsePitSeries.build(
        bars(),
        List.of(bonusAction("synthetic-bonus", LocalDate.of(2017, 8, 20))),
        CUTOFF,
        START,
        calendar);
  }

  private Result blockedResult() {
    Action rights =
        new Action(
            LocalDate.of(2017, 9, 7),
            LocalDate.of(2017, 8, 20),
            Kind.RIGHTS,
            Status.QUARANTINED,
            null,
            null,
            "issue price needed",
            "synthetic-rights");
    return NsePitSeries.build(bars(), List.of(rights), CUTOFF, START, calendar);
  }

  /** A copy of a result with some fields replaced; everything else is kept. */
  private static Result copy(
      Result r,
      String version,
      List<String> reasons,
      List<Candle> execution,
      Optional<List<Candle>> research,
      List<AppliedFactor> factors) {
    return new Result(
        version,
        r.outcome(),
        reasons,
        r.cutoff(),
        r.expectedStart(),
        execution,
        research,
        r.totalReturn(),
        factors,
        r.barsAfterCutoff(),
        r.actionsAfterCutoff(),
        r.inputSha256());
  }

  /** The same result with another expected start (the input hash is kept, as a replay would). */
  private static Result withExpectedStart(Result r, LocalDate expectedStart) {
    return new Result(
        r.version(),
        r.outcome(),
        r.blockReasons(),
        r.cutoff(),
        expectedStart,
        r.execution(),
        r.research(),
        r.totalReturn(),
        r.factors(),
        r.barsAfterCutoff(),
        r.actionsAfterCutoff(),
        r.inputSha256());
  }

  private static AppliedFactor factor(LocalDate exDate, Kind kind, String price, String quantity) {
    return new AppliedFactor(
        exDate, kind, new BigDecimal(price), quantity == null ? null : new BigDecimal(quantity));
  }

  /**
   * Runs a statement that must be refused. The refusal aborts the transaction, so it runs inside a
   * savepoint that is rolled back, which keeps the rest of the test (and the base class cleanup)
   * working.
   */
  private void refused(Runnable statement, String message) {
    jdbc.sql("savepoint refusal").update();
    try {
      assertThatThrownBy(statement::run).hasMessageContaining(message);
    } finally {
      jdbc.sql("rollback to savepoint refusal").update();
    }
  }

  private long count(long instrumentId) {
    return jdbc.sql("select count(*) from nse_pit_evidence where instrument_id = :id")
        .param("id", instrumentId)
        .query(Long.class)
        .single();
  }

  @Test
  void aComputationIsRecordedOnceAndAnIdenticalRepeatIsANoOp() {
    long id = newInstrument("INE000T00041");
    Result result = readyResult();

    assertThat(evidence.record(id, result, Provenance.SYNTHETIC, NOW)).isTrue();
    assertThat(evidence.record(id, result, Provenance.SYNTHETIC, NOW)).isFalse();
    assertThat(count(id)).isEqualTo(1);

    var row =
        evidence
            .find(id, CUTOFF, NsePitSeries.VERSION, result.inputSha256(), Provenance.SYNTHETIC)
            .orElseThrow();
    assertThat(row.outcome()).isEqualTo("READY");
    assertThat(row.classification()).isEqualTo("STRUCTURAL_UNCERTIFIED");
    assertThat(row.outputSha256()).isEqualTo(NsePitSeries.outputHash(result));
    assertThat(row.barsUsed()).isEqualTo(4);
    assertThat(row.factors()).contains("2017-09-07|BONUS|0.5");
    assertThat(row.expectedStart()).isEqualTo(START);
  }

  @Test
  void theExpectedStartIsTakenFromTheResultSoAnotherIntervalIsAnotherIdentity() {
    long id = newInstrument("INE000T00049");
    Result fromStart = readyResult();
    Result fromLaterStart =
        NsePitSeries.build(
            bars(),
            List.of(bonusAction("synthetic-bonus", LocalDate.of(2017, 8, 20))),
            CUTOFF,
            LATER_START,
            calendar);

    assertThat(fromLaterStart.inputSha256()).isNotEqualTo(fromStart.inputSha256());
    evidence.record(id, fromStart, Provenance.SYNTHETIC, NOW);
    evidence.record(id, fromLaterStart, Provenance.SYNTHETIC, NOW);
    assertThat(count(id)).isEqualTo(2);
    assertThat(
            evidence
                .find(
                    id,
                    CUTOFF,
                    NsePitSeries.VERSION,
                    fromLaterStart.inputSha256(),
                    Provenance.SYNTHETIC)
                .orElseThrow()
                .expectedStart())
        .isEqualTo(LATER_START);
  }

  @Test
  void theSameInputsWithAnotherProvenanceAreASeparateObservationNotAConflict() {
    long id = newInstrument("INE000T00045");
    Result result = readyResult();

    assertThat(evidence.record(id, result, Provenance.SYNTHETIC, NOW)).isTrue();
    assertThat(evidence.record(id, result, Provenance.ACTUAL, NOW)).isTrue();
    assertThat(evidence.record(id, result, Provenance.UNKNOWN, NOW)).isTrue();
    assertThat(count(id)).isEqualTo(3);
    assertThat(
            evidence
                .find(id, CUTOFF, NsePitSeries.VERSION, result.inputSha256(), Provenance.ACTUAL)
                .orElseThrow()
                .provenance())
        .isEqualTo("ACTUAL");
  }

  @Test
  void aBlockedResultIsRecordedWithItsReasons() {
    long id = newInstrument("INE000T00042");
    Result blocked = blockedResult();

    assertThat(evidence.record(id, blocked, Provenance.SYNTHETIC, NOW)).isTrue();
    var row =
        evidence
            .find(id, CUTOFF, NsePitSeries.VERSION, blocked.inputSha256(), Provenance.SYNTHETIC)
            .orElseThrow();
    assertThat(row.outcome()).isEqualTo("BLOCKED");
    assertThat(row.blockReasons()).contains("RIGHTS");
  }

  @Test
  void aDifferentOutputForTheSameIdentityIsRefusedNotOverwritten() {
    long id = newInstrument("INE000T00043");
    Result result = readyResult();
    // Simulate a defective earlier row for the same identity with another output hash.
    jdbc.sql(
            """
            insert into nse_pit_evidence
              (instrument_id, cutoff, version, input_sha256, output_sha256, outcome,
               classification, provenance, expected_start, block_reasons, bars_used,
               bars_after_cutoff, actions_after_cutoff, factors, recorded_at)
            values (:id, :cutoff, :version, :input, :output, 'READY', 'STRUCTURAL_UNCERTIFIED',
                    'SYNTHETIC', :start, '', 4, 0, 0, '', :now)
            """)
        .param("id", id)
        .param("cutoff", CUTOFF)
        .param("version", NsePitSeries.VERSION)
        .param("input", result.inputSha256())
        .param("output", "f".repeat(64))
        .param("start", START)
        .param("now", Timestamp.from(NOW))
        .update();

    refused(
        () -> evidence.record(id, result, Provenance.SYNTHETIC, NOW),
        "point-in-time output differs");
  }

  @Test
  void sameSeriesWithDifferentFactorsIsADifferentOutputAndIsRefused() {
    long id = newInstrument("INE000T00046");
    Result result = readyResult();
    Result withoutFactors =
        copy(result, result.version(), List.of(), result.execution(), result.research(), List.of());

    assertThat(NsePitSeries.outputHash(withoutFactors))
        .isNotEqualTo(NsePitSeries.outputHash(result));
    evidence.record(id, result, Provenance.SYNTHETIC, NOW);
    refused(
        () -> evidence.record(id, withoutFactors, Provenance.SYNTHETIC, NOW),
        "point-in-time output differs");
    assertThat(count(id)).isEqualTo(1);
  }

  @Test
  void equivalentNumericScalesGiveTheSameOutputHash() {
    Result result = readyResult();
    AppliedFactor half = result.factors().get(0);
    AppliedFactor halfScaled =
        new AppliedFactor(
            half.exDate(), half.kind(), new BigDecimal("0.50"), new BigDecimal("2.00000000"));

    assertThat(
            NsePitSeries.outputHash(
                copy(
                    result,
                    result.version(),
                    result.blockReasons(),
                    result.execution(),
                    result.research(),
                    List.of(halfScaled))))
        .isEqualTo(NsePitSeries.outputHash(result));
  }

  @Test
  void blockReasonsCannotImitateEachOtherWhenConcatenated() {
    Result blocked = blockedResult();

    assertThat(
            NsePitSeries.outputHash(
                copy(
                    blocked,
                    blocked.version(),
                    List.of("ab"),
                    blocked.execution(),
                    Optional.empty(),
                    List.of())))
        .isNotEqualTo(
            NsePitSeries.outputHash(
                copy(
                    blocked,
                    blocked.version(),
                    List.of("a", "b"),
                    blocked.execution(),
                    Optional.empty(),
                    List.of())));
  }

  @Test
  void laterBarsAndActionsLeaveBothTheInputAndTheOutputHashStable() {
    List<Candle> withLater = new ArrayList<>(bars());
    withLater.add(bar(LocalDate.of(2017, 9, 8), "505", 300));
    Result plain = readyResult();
    Result later =
        NsePitSeries.build(
            withLater,
            List.of(
                bonusAction("synthetic-bonus", LocalDate.of(2017, 8, 20)),
                new Action(
                    LocalDate.of(2017, 9, 12),
                    LocalDate.of(2017, 9, 11),
                    Kind.DIVIDEND,
                    Status.CLASSIFIED,
                    null,
                    new BigDecimal("50"),
                    "",
                    "synthetic-later")),
            CUTOFF,
            START,
            calendar);

    assertThat(later.actionsAfterCutoff()).isEqualTo(1);
    assertThat(later.barsAfterCutoff()).isEqualTo(1);
    assertThat(later.inputSha256()).isEqualTo(plain.inputSha256());
    assertThat(NsePitSeries.outputHash(later)).isEqualTo(NsePitSeries.outputHash(plain));
  }

  @Test
  void aProvenanceIsRequiredAndForgedMetadataIsRefused() {
    long id = newInstrument("INE000T00047");
    Result ready = readyResult();

    assertThatThrownBy(() -> evidence.record(id, ready, null, NOW))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            evidence.record(
                id,
                copy(
                    ready,
                    "nse-pit-v1",
                    List.of(),
                    ready.execution(),
                    ready.research(),
                    ready.factors()),
                Provenance.SYNTHETIC,
                NOW))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("not current");
    assertThatThrownBy(() ->
            evidence.record(
                id,
                copy(
                    ready,
                    ready.version(),
                    List.of("forged"),
                    ready.execution(),
                    ready.research(),
                    ready.factors()),
                Provenance.SYNTHETIC,
                NOW))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("READY result");
    assertThat(count(id)).isZero();
  }

  @Test
  void aMalformedReadyResultWithEmptyOrMisalignedSeriesIsRefused() {
    long id = newInstrument("INE000T00050");
    Result ready = readyResult();
    List<Candle> research = ready.research().get();

    // Empty execution and empty adjusted lists, with a well-formed hash: structurally invalid.
    assertThatThrownBy(() ->
            evidence.record(
                id,
                copy(
                    ready,
                    ready.version(),
                    List.of(),
                    List.of(),
                    Optional.of(List.of()),
                    List.of()),
                Provenance.SYNTHETIC,
                NOW))
        .isInstanceOf(IllegalArgumentException.class);
    // Adjusted series that stops before the cutoff.
    assertThatThrownBy(() ->
            evidence.record(
                id,
                copy(
                    ready,
                    ready.version(),
                    List.of(),
                    ready.execution(),
                    Optional.of(research.subList(0, research.size() - 1)),
                    ready.factors()),
                Provenance.SYNTHETIC,
                NOW))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("length");
    // Adjusted series whose dates lie outside the interval and do not match the execution series.
    List<Candle> shifted = new ArrayList<>(research);
    shifted.set(0, bar(LocalDate.of(2017, 9, 1), "1000", 100));
    assertThatThrownBy(() ->
            evidence.record(
                id,
                copy(
                    ready,
                    ready.version(),
                    List.of(),
                    ready.execution(),
                    Optional.of(shifted),
                    ready.factors()),
                Provenance.SYNTHETIC,
                NOW))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("interval");
    assertThat(count(id)).isZero();
  }

  @Test
  void aStoredRowCannotBeUpdated() {
    long id = newInstrument("INE000T00044");
    evidence.record(id, readyResult(), Provenance.SYNTHETIC, NOW);

    refused(
        () ->
            jdbc.sql("update nse_pit_evidence set outcome = 'READY' where instrument_id = :id")
                .param("id", id)
                .update(),
        "append-only");
  }

  @Test
  void aStoredRowCannotBeDeleted() {
    long id = newInstrument("INE000T00051");
    evidence.record(id, readyResult(), Provenance.SYNTHETIC, NOW);

    refused(
        () ->
            jdbc.sql("delete from nse_pit_evidence where instrument_id = :id")
                .param("id", id)
                .update(),
        "append-only");
  }

  @Test
  void truncateIsRefusedWhileEvidenceExists() {
    long id = newInstrument("INE000T00048");
    evidence.record(id, readyResult(), Provenance.SYNTHETIC, NOW);

    refused(() -> jdbc.sql("truncate nse_pit_evidence").update(), "append-only");
  }

  @Test
  void truncateOfInstrumentWithCascadeIsRefusedWhileEvidenceExists() {
    long id = newInstrument("INE000T00052");
    evidence.record(id, readyResult(), Provenance.SYNTHETIC, NOW);

    refused(() -> jdbc.sql("truncate instrument cascade").update(), "append-only");
  }

  @Test
  void aSessionSettingCannotBypassTheTruncateGuard() {
    long id = newInstrument("INE000T00053");
    evidence.record(id, readyResult(), Provenance.SYNTHETIC, NOW);
    // The former bypass setting is ignored: an ordinary session cannot erase evidence by setting
    // it.
    jdbc.sql("select set_config('auratrade.evidence_truncate_allowed', 'on', true)")
        .query(String.class)
        .single();

    refused(() -> jdbc.sql("truncate nse_pit_evidence").update(), "append-only");
  }

  @Test
  void aReplayWithAnotherExpectedStartIsRefusedInEitherOrder() {
    LocalDate earlier = START.minusDays(1);
    Result original = readyResult();
    Result altered = withExpectedStart(original, earlier);
    assertThat(altered.inputSha256()).isEqualTo(original.inputSha256());

    long first = newInstrument("INE000T00060");
    evidence.record(first, original, Provenance.SYNTHETIC, NOW);
    refused(
        () -> evidence.record(first, altered, Provenance.SYNTHETIC, NOW),
        "point-in-time output differs");

    long second = newInstrument("INE000T00061");
    evidence.record(second, altered, Provenance.SYNTHETIC, NOW);
    refused(
        () -> evidence.record(second, original, Provenance.SYNTHETIC, NOW),
        "point-in-time output differs");
  }

  @Test
  void aStartAfterTheCutoffIsRefusedAtTheBuilderNotRecordedAsBlocked() {
    assertThatThrownBy(
            () -> NsePitSeries.build(bars(), List.of(), CUTOFF, CUTOFF.plusDays(1), calendar))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("after the cutoff");
  }

  @Test
  void aBlockedOutcomeWithARepeatedTradingDateIsRecorded() {
    long id = newInstrument("INE000T00062");
    List<Candle> withSecondStamp = new ArrayList<>(bars());
    // A second bar on 2017-09-07 at 10:00 IST: strictly ascending in time, same trading date.
    withSecondStamp.add(
        new Candle(
            LocalDate.of(2017, 9, 7).atTime(10, 0).atZone(ZoneId.of("Asia/Kolkata")).toInstant(),
            new BigDecimal("500"),
            new BigDecimal("501"),
            new BigDecimal("499"),
            new BigDecimal("500"),
            200));
    Result blocked = NsePitSeries.build(withSecondStamp, List.of(), CUTOFF, START, calendar);
    assertThat(blocked.outcome()).isEqualTo(Outcome.BLOCKED);

    assertThat(evidence.record(id, blocked, Provenance.SYNTHETIC, NOW)).isTrue();
    assertThat(count(id)).isEqualTo(1);
  }

  @Test
  void aBlockReasonWithNewlinesIsEncodedLosslesslyAndRecorded() {
    long id = newInstrument("INE000T00063");
    Action multiLine =
        new Action(
            LocalDate.of(2017, 9, 7),
            LocalDate.of(2017, 8, 20),
            Kind.RIGHTS,
            Status.QUARANTINED,
            null,
            null,
            "line one\nline two",
            "synthetic-multiline");
    Result blocked = NsePitSeries.build(bars(), List.of(multiLine), CUTOFF, START, calendar);
    assertThat(blocked.outcome()).isEqualTo(Outcome.BLOCKED);

    assertThat(evidence.record(id, blocked, Provenance.SYNTHETIC, NOW)).isTrue();
    var row =
        evidence
            .find(id, CUTOFF, NsePitSeries.VERSION, blocked.inputSha256(), Provenance.SYNTHETIC)
            .orElseThrow();
    assertThat(row.blockReasons()).contains("line one\\nline two");
    assertThat(row.blockReasons()).doesNotContain("line one\nline two");
  }

  @Test
  void aMalformedAppliedFactorIsRefusedOnTheFirstInsert() {
    long id = newInstrument("INE000T00064");
    Result ready = readyResult();
    LocalDate exDate = LocalDate.of(2017, 9, 7);

    assertThatThrownBy(() ->
            evidence.record(
                id,
                copy(
                    ready,
                    ready.version(),
                    List.of(),
                    ready.execution(),
                    ready.research(),
                    List.of(factor(exDate, Kind.RIGHTS, "0.5", "2"))),
                Provenance.SYNTHETIC,
                NOW))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("supported kind");
    assertThatThrownBy(() ->
            evidence.record(
                id,
                copy(
                    ready,
                    ready.version(),
                    List.of(),
                    ready.execution(),
                    ready.research(),
                    List.of(factor(exDate.plusDays(1), Kind.BONUS, "0.5", "2"))),
                Provenance.SYNTHETIC,
                NOW))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("after the cutoff");
    assertThatThrownBy(() ->
            evidence.record(
                id,
                copy(
                    ready,
                    ready.version(),
                    List.of(),
                    ready.execution(),
                    ready.research(),
                    List.of(factor(exDate, Kind.BONUS, "0.5", "3"))),
                Provenance.SYNTHETIC,
                NOW))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("reciprocal");
    assertThatThrownBy(() ->
            evidence.record(
                id,
                copy(
                    ready,
                    ready.version(),
                    List.of(),
                    ready.execution(),
                    ready.research(),
                    List.of(factor(exDate, Kind.DIVIDEND, "0.99", "1"))),
                Provenance.SYNTHETIC,
                NOW))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("only dividends");
    assertThat(count(id)).isZero();
  }

  @Test
  void theOutputHashIsStableForTheSameInputsAndDiffersForABlockedResult() {
    assertThat(NsePitSeries.outputHash(readyResult()))
        .isEqualTo(NsePitSeries.outputHash(readyResult()))
        .isNotEqualTo(NsePitSeries.outputHash(blockedResult()));
  }
}
