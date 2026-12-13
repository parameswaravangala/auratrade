package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.CorporateActionPurposeClassifier.Kind;
import com.auratrade.marketdata.CorporateActionPurposeClassifier.Status;
import com.auratrade.marketdata.NsePitSeries.Action;
import com.auratrade.marketdata.NsePitSeries.Result;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Evidence rows for the point-in-time series (OM-27 item 3), in an isolated test database.
 * Synthetic bars only. Each test uses its own instrument, because the evidence table is
 * append-only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class NsePitEvidenceIT extends PostgresIntegrationTest {

  private static final LocalDate CUTOFF = LocalDate.of(2017, 9, 7);
  private static final LocalDate START = LocalDate.of(2017, 9, 4);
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

    assertThat(evidence.record(id, result, NOW)).isTrue();
    assertThat(evidence.record(id, result, NOW)).isFalse();
    assertThat(count(id)).isEqualTo(1);

    var row = evidence.find(id, CUTOFF, NsePitSeries.VERSION, result.inputSha256()).orElseThrow();
    assertThat(row.outcome()).isEqualTo("READY");
    assertThat(row.outputSha256()).isEqualTo(NsePitSeries.outputHash(result));
    assertThat(row.barsUsed()).isEqualTo(4);
    assertThat(row.factors()).contains("2017-09-07|BONUS|0.5");
  }

  @Test
  void aBlockedResultIsRecordedWithItsReasons() {
    long id = newInstrument("INE000T00042");
    Result blocked = blockedResult();

    assertThat(evidence.record(id, blocked, NOW)).isTrue();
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
              (instrument_id, cutoff, version, input_sha256, output_sha256, outcome, block_reasons,
               bars_used, bars_after_cutoff, actions_after_cutoff, factors, recorded_at)
            values (:id, :cutoff, :version, :input, :output, 'READY', '', 4, 0, 0, '', :now)
            """)
        .param("id", id)
        .param("cutoff", CUTOFF)
        .param("version", NsePitSeries.VERSION)
        .param("input", result.inputSha256())
        .param("output", "f".repeat(64))
        .param("now", java.sql.Timestamp.from(NOW))
        .update();

    assertThatThrownBy(() -> evidence.record(id, result, NOW))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("differs");
  }

  @Test
  void storedEvidenceCannotBeUpdatedOrDeleted() {
    long id = newInstrument("INE000T00044");
    evidence.record(id, readyResult(), NOW);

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
  void theOutputHashIsStableForTheSameInputs() {
    assertThat(NsePitSeries.outputHash(readyResult()))
        .isEqualTo(NsePitSeries.outputHash(readyResult()))
        .isNotEqualTo(NsePitSeries.outputHash(blockedResult()));
  }
}
