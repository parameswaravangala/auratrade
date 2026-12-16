package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/**
 * Schema guards for historical-only identities (OM-27 Option A, V79). Synthetic rows only.
 *
 * <p>Each test runs in its own transaction, rolled back afterwards. A refused statement aborts its
 * transaction, so every refusal runs inside a savepoint that is rolled back.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
class HistoricalIdentityScopeIT extends PostgresIntegrationTest {

  private static final String HIST_ISIN = "INE000HIST01";
  private static final String HIST_ISIN_2 = "INE000HIST02";
  private static final String LIVE_ISIN = "INE000LIVE01";

  @Autowired JdbcClient jdbc;

  private void insertLive(String isin, String symbol, String lastSeen) {
    jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'EQ', :symbol, 'EQ', 'EQ', 'SYNTHETIC', :isin, 0.05, 1,
                    '2014-01-01', cast(:lastSeen as date))
            """)
        .param("symbol", symbol)
        .param("isin", isin)
        .param("lastSeen", lastSeen)
        .update();
  }

  private void insertHistorical(String isin) {
    jdbc.sql(
            """
            insert into instrument (exchange, isin, identity_scope)
            values ('NSE', :isin, 'HISTORICAL_ONLY')
            """)
        .param("isin", isin)
        .update();
  }

  /**
   * Runs a statement that must be refused. The refusal aborts the transaction, so it runs inside a
   * savepoint that is rolled back, which keeps the base class cleanup working.
   */
  private void refusedWith(Runnable statement, String message) {
    jdbc.sql("savepoint refusal").update();
    try {
      assertThatThrownBy(statement::run).hasMessageContaining(message);
    } finally {
      jdbc.sql("rollback to savepoint refusal").update();
    }
  }

  private long idOf(String isin) {
    return jdbc.sql("select id from instrument where exchange = 'NSE' and isin = :isin")
        .param("isin", isin)
        .query(Long.class)
        .single();
  }

  private long newArchive() {
    jdbc.sql(
            """
            insert into nse_bhavcopy_archive (trading_date, file_name, file_sha256, file_bytes,
                                              data_rows, first_ingested_at)
            values ('2014-02-03', 'synthetic.csv.zip',
                    '0000000000000000000000000000000000000000000000000000000000000001',
                    1, 1, now())
            """)
        .update();
    return jdbc.sql("select id from nse_bhavcopy_archive where trading_date = '2014-02-03'")
        .query(Long.class)
        .single();
  }

  @Test
  void liveRowsKeepEveryRequiredField() {
    insertLive(LIVE_ISIN, "SYNLIVE1", "2026-12-13");

    assertThat(
            jdbc.sql("select identity_scope from instrument where isin = :isin")
                .param("isin", LIVE_ISIN)
                .query(String.class)
                .single())
        .isEqualTo("LIVE_MASTER");
  }

  @Test
  void liveRowWithoutMasterFieldsIsRefused() {
    refusedWith(
        () ->
            jdbc.sql(
                    """
                    insert into instrument (exchange, isin, identity_scope)
                    values ('NSE', :isin, 'LIVE_MASTER')
                    """)
                .param("isin", HIST_ISIN_2)
                .update(),
        "ck_instrument_scope_fields");
  }

  @Test
  void historicalRowWithUnknownMasterFieldsIsAccepted() {
    insertHistorical(HIST_ISIN);

    assertThat(
            jdbc.sql(
                    """
                    select count(*) from instrument
                    where isin = :isin and identity_scope = 'HISTORICAL_ONLY'
                      and first_seen_on is null and last_seen_on is null and series is null
                    """)
                .param("isin", HIST_ISIN)
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }

  @Test
  void historicalRowWithMasterDatesIsRefused() {
    refusedWith(
        () ->
            jdbc.sql(
                    """
                    insert into instrument (exchange, isin, identity_scope, first_seen_on,
                                            last_seen_on)
                    values ('NSE', :isin, 'HISTORICAL_ONLY', '2014-01-01', '2014-01-01')
                    """)
                .param("isin", HIST_ISIN_2)
                .update(),
        "ck_instrument_scope_fields");
  }

  @Test
  void liveLoaderUpsertCannotChangeAHistoricalRow() {
    insertHistorical(HIST_ISIN);

    // The live loader's ON CONFLICT ... DO UPDATE on (exchange, isin) must fail, not overwrite.
    refusedWith(
        () ->
            jdbc.sql(
                    """
                    insert into instrument (exchange, segment, trading_symbol, series,
                                            instrument_type, name, isin, tick_size, lot_size,
                                            first_seen_on, last_seen_on)
                    values ('NSE', 'EQ', 'SYNHIST1', 'EQ', 'EQ', 'SYNTHETIC', :isin, 0.05, 1,
                            '2026-12-13', '2026-12-13')
                    on conflict (exchange, isin) where isin is not null do update set
                      trading_symbol = excluded.trading_symbol,
                      last_seen_on = excluded.last_seen_on
                    """)
                .param("isin", HIST_ISIN)
                .update(),
        "HISTORICAL_ONLY");
  }

  @Test
  void explicitPromotionMayChangeAHistoricalRow() {
    insertHistorical(HIST_ISIN);
    long id = idOf(HIST_ISIN);

    jdbc.sql("select set_config('auratrade.promote_instrument', 'on', true)").query().singleRow();
    jdbc.sql(
            """
            update instrument
            set identity_scope = 'LIVE_MASTER', segment = 'EQ', trading_symbol = 'SYNPROM1',
                series = 'EQ', instrument_type = 'EQ', tick_size = 0.05, lot_size = 1,
                first_seen_on = '2026-12-13', last_seen_on = '2026-12-13'
            where id = :id
            """)
        .param("id", id)
        .update();

    assertThat(
            jdbc.sql("select identity_scope from instrument where id = :id")
                .param("id", id)
                .query(String.class)
                .single())
        .isEqualTo("LIVE_MASTER");
  }

  @Test
  void liveRowCannotBeDemotedToHistorical() {
    insertLive(LIVE_ISIN, "SYNLIVE2", "2026-12-13");
    long id = idOf(LIVE_ISIN);

    refusedWith(
        () ->
            jdbc.sql("update instrument set identity_scope = 'HISTORICAL_ONLY' where id = :id")
                .param("id", id)
                .update(),
        "cannot be demoted");
  }

  @Test
  void observationsKeepEverySeriesOnTheSameDate() {
    insertHistorical(HIST_ISIN);
    long archive = newArchive();
    long id = idOf(HIST_ISIN);

    jdbc.sql(
            """
            insert into historical_identity_observation
              (archive_id, instrument_id, isin, series, symbol, row_count)
            values (:archive, :id, :isin, 'EQ', 'SYNOBS1', 1),
                   (:archive, :id, :isin, 'BE', 'SYNOBS1', 1)
            """)
        .param("archive", archive)
        .param("id", id)
        .param("isin", HIST_ISIN)
        .update();

    assertThat(
            jdbc.sql("select count(*) from historical_identity_observation where archive_id = :a")
                .param("a", archive)
                .query(Long.class)
                .single())
        .isEqualTo(2L);
  }

  @Test
  void observationsAreAppendOnly() {
    insertHistorical(HIST_ISIN);
    long archive = newArchive();
    long id = idOf(HIST_ISIN);
    jdbc.sql(
            """
            insert into historical_identity_observation
              (archive_id, instrument_id, isin, series, symbol, row_count)
            values (:archive, :id, :isin, 'EQ', 'SYNOBS2', 1)
            """)
        .param("archive", archive)
        .param("id", id)
        .param("isin", HIST_ISIN)
        .update();

    refusedWith(
        () ->
            jdbc.sql("delete from historical_identity_observation where archive_id = :a")
                .param("a", archive)
                .update(),
        "append-only");
  }

  @Test
  void liveViewIgnoresHistoricalRowsAndUsesOnlyLiveDates() {
    insertLive(LIVE_ISIN, "SYNLIVE3", "2026-12-13");
    insertHistorical(HIST_ISIN);

    assertThat(
            jdbc.sql("select count(*) from instrument_live where isin = :isin")
                .param("isin", HIST_ISIN)
                .query(Long.class)
                .single())
        .isZero();
    assertThat(
            jdbc.sql("select count(*) from instrument_live where isin = :isin")
                .param("isin", LIVE_ISIN)
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }

  @Test
  void anObservationCannotBeBoundToAnotherIsinsInstrument() {
    insertHistorical(HIST_ISIN);
    insertHistorical(HIST_ISIN_2);
    long archive = newArchive();
    long idOfFirst = idOf(HIST_ISIN);

    refusedWith(
        () ->
            jdbc.sql(
                    """
                    insert into historical_identity_observation
                      (archive_id, instrument_id, isin, series, symbol, row_count)
                    values (:archive, :id, :otherIsin, 'EQ', 'SYNWRONG', 1)
                    """)
                .param("archive", archive)
                .param("id", idOfFirst)
                .param("otherIsin", HIST_ISIN_2)
                .update(),
        "fk_historical_observation_instrument_exchange_isin");
  }

  @Test
  void anObservationCannotBindToTheSameIsinOnAnotherExchange() {
    insertHistorical(HIST_ISIN);
    jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('BSE', 'EQ', 'SYNBSE', 'A', 'EQ', 'SYNTHETIC', :isin, 0.05, 1,
                    '2014-01-01', '2026-12-13')
            """)
        .param("isin", HIST_ISIN)
        .update();
    long archive = newArchive();
    long bseId =
        jdbc.sql("select id from instrument where exchange = 'BSE' and isin = :isin")
            .param("isin", HIST_ISIN)
            .query(Long.class)
            .single();

    refusedWith(
        () ->
            jdbc.sql(
                    """
                    insert into historical_identity_observation
                      (archive_id, instrument_id, isin, series, symbol, row_count)
                    values (:archive, :id, :isin, 'EQ', 'SYNBSE', 1)
                    """)
                .param("archive", archive)
                .param("id", bseId)
                .param("isin", HIST_ISIN)
                .update(),
        "fk_historical_observation_instrument_exchange_isin");
  }

  @Test
  void aHistoricalRowCannotCarrySeriesOrSegment() {
    refusedWith(
        () ->
            jdbc.sql(
                    """
                    insert into instrument (exchange, isin, series, identity_scope)
                    values ('NSE', :isin, 'EQ', 'HISTORICAL_ONLY')
                    """)
                .param("isin", HIST_ISIN)
                .update(),
        "ck_instrument_scope_fields");
  }

  @Test
  void promotionCannotRebindTheIsin() {
    insertHistorical(HIST_ISIN);
    long id = idOf(HIST_ISIN);
    jdbc.sql("select set_config('auratrade.promote_instrument', 'on', true)").query().singleRow();

    refusedWith(
        () ->
            jdbc.sql(
                    """
                    update instrument
                    set isin = :other, identity_scope = 'LIVE_MASTER', segment = 'EQ',
                        trading_symbol = 'SYNREBIND', series = 'EQ', instrument_type = 'EQ',
                        tick_size = 0.05, lot_size = 1,
                        first_seen_on = '2026-12-13', last_seen_on = '2026-12-13'
                    where id = :id
                    """)
                .param("other", HIST_ISIN_2)
                .param("id", id)
                .update(),
        "identity key (exchange, isin) cannot change");
  }
}
