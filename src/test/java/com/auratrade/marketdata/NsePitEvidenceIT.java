package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.CorporateActionPurposeClassifier.Kind;
import com.auratrade.marketdata.CorporateActionPurposeClassifier.Status;
import com.auratrade.marketdata.NsePitEvidence.Provenance;
import com.auratrade.marketdata.NsePitSeries.Action;
import com.auratrade.marketdata.NsePitSeries.AppliedFactor;
import com.auratrade.marketdata.NsePitSeries.Result;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Evidence rows for the point-in-time series (OM-27 item 3), in an isolated test database.
 * Synthetic bars only. Each test uses its own instrument. Evidence rows are append-only; the
 * cleanup after each test is the only place that clears them, through the test-only TRUNCATE
 * allowance.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class NsePitEvidenceIT extends PostgresIntegrationTest {

  private static final LocalDate CUTOFF = LocalDate.of(2017, 9, 7);
  private static final LocalDate START = LocalDate.of(2017, 9, 4);
  private static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");

  @Autowired JdbcClient jdbc;
  @Autowired NsePitEvidence evidence;
  @Autowired TradingCalendar calendar;
  @Autowired PlatformTransactionManager transactions;

  @AfterEach
  void clearEvidenceForIsolation() {
    new TransactionTemplate(transactions)
        .executeWithoutResult(status -> {
          jdbc.sql("select set_config('auratrade.evidence_truncate_allowed', 'on', true)")
              .query(String.class)
              .single();
          jdbc.sql("truncate nse_pit_evidence").update();
        });
  }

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

  private Result readyResult() {
    Action bonus =
        new Action(
            LocalDate.of(2017, 9, 7),
            LocalDate.of(2017, 8, 20),
            Kind.BONUS,
            Status.CLASSIFIED,
            new BigDecimal("0.5"),
            null,
            "",
            "synthetic-bonus");
    return NsePitSeries.build(bars(), List.of(bonus), CUTOFF, START, calendar);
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

  private static Result copy(
      Result r, String version, List<String> reasons, List<AppliedFactor> factors) {
    return new Result(
        version,
        r.outcome(),
        reasons,
        r.cutoff(),
        r.execution(),
        r.research(),
        r.totalReturn(),
        factors,
        r.barsAfterCutoff(),
        r.actionsAfterCutoff(),
        r.inputSha256());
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

    assertThat(evidence.record(id, result, Optional.of(START), Provenance.SYNTHETIC, NOW)).isTrue();
    assertThat(evidence.record(id, result, Optional.of(START), Provenance.SYNTHETIC, NOW))
        .isFalse();
    assertThat(count(id)).isEqualTo(1);

    var row = evidence.find(id, CUTOFF, NsePitSeries.VERSION, result.inputSha256()).orElseThrow();
    assertThat(row.outcome()).isEqualTo("READY");
    assertThat(row.outputSha256()).isEqualTo(NsePitSeries.outputHash(result));
    assertThat(row.barsUsed()).isEqualTo(4);
    assertThat(row.factors()).contains("2017-09-07|BONUS|0.5");
    assertThat(row.expectedStart()).contains(START);
  }

  @Test
  void everyRowIsStructuralUncertifiedWithItsProvenanceAndAnUnstatedIntervalIsNotInvented() {
    long id = newInstrument("INE000T00045");
    Result result = readyResult();

    evidence.record(id, result, Optional.empty(), Provenance.UNKNOWN, NOW);
    var row = evidence.find(id, CUTOFF, NsePitSeries.VERSION, result.inputSha256()).orElseThrow();
    assertThat(row.classification()).isEqualTo("STRUCTURAL_UNCERTIFIED");
    assertThat(row.provenance()).isEqualTo("UNKNOWN");
    assertThat(row.expectedStart()).isEmpty();
  }

  @Test
  void aBlockedResultIsRecordedWithItsReasons() {
    long id = newInstrument("INE000T00042");
    Result blocked = blockedResult();

    assertThat(evidence.record(id, blocked, Optional.of(START), Provenance.SYNTHETIC, NOW))
        .isTrue();
    var row = evidence.find(id, CUTOFF, NsePitSeries.VERSION, blocked.inputSha256()).orElseThrow();
    assertThat(row.outcome()).isEqualTo("BLOCKED");
    assertThat(row.blockReasons()).contains("RIGHTS");
  }

  @Test
  void aDifferentOutputForTheSameInputsIsRefusedNotOverwritten() {
    long id = newInstrument("INE000T00043");
    Result result = readyResult();
    // Simulate a defective earlier row for the same key with another output hash.
    jdbc.sql(
            """
            insert into nse_pit_evidence
              (instrument_id, cutoff, version, input_sha256, output_sha256, outcome,
               classification, provenance, block_reasons, bars_used, bars_after_cutoff,
               actions_after_cutoff, factors, recorded_at)
            values (:id, :cutoff, :version, :input, :output, 'READY', 'STRUCTURAL_UNCERTIFIED',
                    'SYNTHETIC', '', 4, 0, 0, '', :now)
            """)
        .param("id", id)
        .param("cutoff", CUTOFF)
        .param("version", NsePitSeries.VERSION)
        .param("input", result.inputSha256())
        .param("output", "f".repeat(64))
        .param("now", Timestamp.from(NOW))
        .update();

    assertThatThrownBy(
            () -> evidence.record(id, result, Optional.of(START), Provenance.SYNTHETIC, NOW))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("differs");
  }

  @Test
  void sameSeriesWithDifferentFactorsIsADifferentOutputAndIsRefused() {
    long id = newInstrument("INE000T00046");
    Result result = readyResult();
    Result withoutFactors = copy(result, result.version(), List.of(), List.of());

    assertThat(NsePitSeries.outputHash(withoutFactors))
        .isNotEqualTo(NsePitSeries.outputHash(result));
    evidence.record(id, result, Optional.of(START), Provenance.SYNTHETIC, NOW);
    assertThatThrownBy(() ->
            evidence.record(id, withoutFactors, Optional.of(START), Provenance.SYNTHETIC, NOW))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("differs");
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
                copy(result, result.version(), result.blockReasons(), List.of(halfScaled))))
        .isEqualTo(NsePitSeries.outputHash(result));
  }

  @Test
  void blockReasonsCannotImitateEachOtherWhenConcatenated() {
    Result blocked = blockedResult();

    assertThat(NsePitSeries.outputHash(copy(blocked, blocked.version(), List.of("ab"), List.of())))
        .isNotEqualTo(
            NsePitSeries.outputHash(
                copy(blocked, blocked.version(), List.of("a", "b"), List.of())));
  }

  @Test
  void laterBarsAndActionsDoNotChangeTheOutputDigest() {
    List<Candle> withLater = new ArrayList<>(bars());
    withLater.add(bar(LocalDate.of(2017, 9, 8), "505", 300));
    Result plain = readyResult();
    Result later =
        NsePitSeries.build(
            withLater,
            List.of(
                new Action(
                    LocalDate.of(2017, 9, 7),
                    LocalDate.of(2017, 8, 20),
                    Kind.BONUS,
                    Status.CLASSIFIED,
                    new BigDecimal("0.5"),
                    null,
                    "",
                    "synthetic-bonus"),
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
    assertThat(NsePitSeries.outputHash(later)).isEqualTo(NsePitSeries.outputHash(plain));
  }

  @Test
  void aProvenanceIsRequiredAndAResultWithForgedMetadataIsRefused() {
    long id = newInstrument("INE000T00047");
    Result ready = readyResult();

    assertThatThrownBy(() -> evidence.record(id, ready, Optional.of(START), null, NOW))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            evidence.record(
                id,
                copy(ready, "nse-pit-v1", ready.blockReasons(), ready.factors()),
                Optional.of(START),
                Provenance.SYNTHETIC,
                NOW))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("not current");
    assertThatThrownBy(() ->
            evidence.record(
                id,
                copy(ready, ready.version(), List.of("forged"), ready.factors()),
                Optional.of(START),
                Provenance.SYNTHETIC,
                NOW))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("READY result");
    assertThat(count(id)).isZero();
  }

  @Test
  void storedEvidenceCannotBeUpdatedOrDeleted() {
    long id = newInstrument("INE000T00044");
    evidence.record(id, readyResult(), Optional.of(START), Provenance.SYNTHETIC, NOW);

    assertThatThrownBy(() ->
            jdbc.sql("update nse_pit_evidence set outcome = 'READY' where instrument_id = :id")
                .param("id", id)
                .update())
        .hasMessageContaining("append-only");
    assertThatThrownBy(() ->
            jdbc.sql("delete from nse_pit_evidence where instrument_id = :id")
                .param("id", id)
                .update())
        .hasMessageContaining("append-only");
    assertThat(count(id)).isEqualTo(1);
  }

  @Test
  void truncateIsRefusedWhileEvidenceExistsEvenWhenCascadedFromInstrument() {
    long id = newInstrument("INE000T00048");
    evidence.record(id, readyResult(), Optional.of(START), Provenance.SYNTHETIC, NOW);

    assertThatThrownBy(() -> jdbc.sql("truncate nse_pit_evidence").update())
        .hasMessageContaining("append-only");
    assertThatThrownBy(() -> jdbc.sql("truncate instrument cascade").update())
        .hasMessageContaining("append-only");
    assertThat(count(id)).isEqualTo(1);
  }

  @Test
  void theOutputHashIsStableForTheSameInputsAndDiffersForABlockedResult() {
    assertThat(NsePitSeries.outputHash(readyResult()))
        .isEqualTo(NsePitSeries.outputHash(readyResult()))
        .isNotEqualTo(NsePitSeries.outputHash(blockedResult()));
  }
}
