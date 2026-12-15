package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import java.util.Map;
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
}
