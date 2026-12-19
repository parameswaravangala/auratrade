package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.platform.diagnostics.DatabaseDiagnosticsService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/**
 * Live readers must not see HISTORICAL_ONLY identities (OM-27 Option A reader audit). Synthetic
 * rows only; each test rolls back.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
class LiveReaderIsolationIT extends PostgresIntegrationTest {

  private static final String HIST_ISIN = "INE00HIST991";
  private static final String LIVE_ISIN = "INE00LIVE991";

  @Autowired JdbcClient jdbc;
  @Autowired InstrumentRepository instruments;
  @Autowired CandleSeriesReader candles;

  /**
   * Other suites leave committed index snapshots (NIFTY500) in the shared database, and the
   * constituent assertion counts them. This class is transactional, so the delete is rolled back
   * with each test and never removes another suite's committed rows.
   */
  @BeforeEach
  void noCommittedConstituentsFromOtherSuites() {
    jdbc.sql("delete from index_constituent").update();
  }

  private void insertLive() {
    jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'EQ', 'SYNLIVE9', 'EQ', 'EQ', 'SYNTHETIC', :isin, 0.05, 1,
                    '2014-01-01', '2026-12-13')
            """)
        .param("isin", LIVE_ISIN)
        .update();
  }

  private void insertHistorical() {
    jdbc.sql(
            """
            insert into instrument (exchange, isin, trading_symbol, identity_scope)
            values ('NSE', :isin, 'SYNHIST9', 'HISTORICAL_ONLY')
            """)
        .param("isin", HIST_ISIN)
        .update();
  }

  @Test
  void identityMapForTheLiveLoaderIgnoresHistoricalRows() {
    insertLive();
    insertHistorical();

    Map<String, String> map = instruments.symbolsByIdentity("NSE");

    assertThat(map).containsKey("ISIN|" + LIVE_ISIN);
    assertThat(map).doesNotContainKey("ISIN|" + HIST_ISIN);
  }

  @Test
  void seriesCountsForTheLiveMasterExcludeHistoricalRows() {
    insertLive();
    insertHistorical();

    assertThat(instruments.seriesCounts("NSE"))
        .noneMatch(c -> c.series() == null)
        .anySatisfy(c -> assertThat(c.series()).isEqualTo("EQ"));
  }

  @Test
  void liveRowsKeepTheirOwnIdentityAfterAHistoricalRowExists() {
    insertLive();
    insertHistorical();

    assertThat(
            jdbc.sql("select count(*) from instrument_live where isin in (:live, :hist)")
                .param("live", LIVE_ISIN)
                .param("hist", HIST_ISIN)
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }

  @Test
  void aHistoricalIdentityIsNeverMappedToAProviderKey() {
    insertHistorical();
    List<Instrument> rows =
        List.of(
            new Instrument(
                "NSE",
                "EQ",
                "SYNHIST9",
                "EQ",
                "SYNTHETIC",
                HIST_ISIN,
                null,
                new BigDecimal("0.05"),
                1,
                "NSE_EQ|" + HIST_ISIN));
    jdbc.sql("savepoint refusal").update();
    try {
      assertThatThrownBy(() -> instruments.upsertAll(rows, "UPSTOX", LocalDate.of(2026, 12, 13)))
          .hasMessageContaining("HISTORICAL_ONLY");
    } finally {
      jdbc.sql("rollback to savepoint refusal").update();
    }
    assertThat(
            jdbc.sql(
                    """
                    select count(*) from instrument_provider_key k
                    join instrument i on i.id = k.instrument_id
                    where k.provider = 'UPSTOX' and i.isin = :isin
                    """)
                .param("isin", HIST_ISIN)
                .query(Long.class)
                .single())
        .isZero();
  }

  @Test
  void anIndexConstituentMatchesItsLiveIdentityByIsinNeverByASameSymbolHistoricalRow() {
    // Live share SYNLIVEX (ISIN 9992) is in the index under an older symbol OLDNAME: an ISIN match
    // must still find it. The historical row SYNHIST9 shares a symbol with a constituent but has no
    // live identity, so it must not match.
    insertHistorical();
    jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'EQ', 'SYNLIVEX', 'EQ', 'EQ', 'SYNTHETIC', 'INE00CONS992', 0.05, 1,
                    '2014-01-01', '2026-12-13')
            """)
        .update();
    jdbc.sql(
            """
            insert into index_constituent (index_code, isin, trading_symbol, company_name,
                                           snapshot_date, loaded_at)
            values ('NIFTY500', 'INE00CONS992', 'OLDNAME', 'SYNTHETIC', '2026-12-13', now()),
                   ('NIFTY500', :historical, 'SYNHIST9', 'SYNTHETIC', '2026-12-13', now())
            """)
        .param("historical", HIST_ISIN)
        .update();

    DatabaseDiagnosticsService.Report report =
        new DatabaseDiagnosticsService(jdbc, Clock.systemUTC()).inspect();

    assertThat(report.indexCoverage())
        .filteredOn(c -> "NIFTY500".equals(c.indexCode()))
        .singleElement()
        .satisfies(c -> {
          assertThat(c.constituents()).isEqualTo(2L);
          assertThat(c.matchedInstruments()).isEqualTo(1L);
        });
  }

  @Test
  void aHistoricalSymbolIsNotResolvedToAShareForWatchlistOrPaperBuys() {
    jdbc.sql(
            """
            insert into instrument (exchange, isin, trading_symbol, identity_scope)
            values ('NSE', :isin, 'SYNHISTSYM', 'HISTORICAL_ONLY')
            """)
        .param("isin", HIST_ISIN)
        .update();

    assertThat(candles.shareId("SYNHISTSYM", List.of("EQ", "BE", "SM", "ST", "BZ"))).isEmpty();
  }
}
