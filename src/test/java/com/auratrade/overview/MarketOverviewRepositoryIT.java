package com.auratrade.overview;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;
import java.util.function.IntFunction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Breadth and index reads over a real Postgres with made-up instruments and candles. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class MarketOverviewRepositoryIT extends PostgresIntegrationTest {

  @Autowired JdbcClient jdbc;

  private static final LocalDate START = LocalDate.parse("2026-01-01");
  private static final int DAYS = 60;
  private static final LocalDate LAST = START.plusDays(DAYS - 1);

  private MarketOverviewRepository repository;

  @BeforeEach
  void setUp() {
    jdbc.sql(
            "truncate paper_review, paper_equity, paper_signal_snapshot, paper_trade,"
                + " paper_position, paper_order, paper_account_settings, paper_account_event, paper_account, price_adjustment, candle_quality,"
                + " historical_identity_extraction, historical_identity_observation, nse_bhavcopy_absence, nse_bhavcopy_import_selection, nse_bhavcopy_archive, candle, backfill_item, backfill_request, autonomy_switch_event, paper_account_autonomy, watchlist_item, watchlist, instrument_alias,"
                + " instrument_provider_key, instrument restart identity cascade")
        .update();
    repository = new MarketOverviewRepository(jdbc);
  }

  private long instrument(String symbol, String segment, String series, String isin) {
    return jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', :segment, :symbol, :series, :segment, :symbol, :isin, 0.05, 1,
                    '2026-01-01', '2026-03-01')
            returning id
            """)
        .param("segment", segment)
        .param("symbol", symbol)
        .param("series", series)
        .param("isin", isin)
        .query(Long.class)
        .single();
  }

  private void candles(long id, int days, IntFunction<String> close) {
    for (int i = 0; i < days; i++) {
      BigDecimal c = new BigDecimal(close.apply(i));
      jdbc.sql(
              """
              insert into candle (instrument_id, bar_interval, source, ts, open, high, low, close,
                                  volume, ingested_at)
              values (:id, 'DAY', 'FAKE', :ts, :c, :c, :c, :c, 100, now())
              """)
          .param("id", id)
          .param("ts", Timestamp.from(START.plusDays(i).atStartOfDay(MarketZones.IST).toInstant()))
          .param("c", c)
          .update();
    }
  }

  @Test
  void countsAdvancesDeclinesAndSharesAboveTheirAverage() {
    candles(instrument("UP", "EQ", "EQ", "INE000000011"), DAYS, i -> String.valueOf(100 + i));
    candles(instrument("DOWN", "EQ", "EQ", "INE000000029"), DAYS, i -> String.valueOf(200 - i));
    candles(
        instrument("SPLIT", "EQ", "EQ", "INE000000037"),
        DAYS,
        i -> i == DAYS - 1 ? "50" : "100"); // halves on the last day: skipped
    candles(instrument("STALE", "EQ", "EQ", "INE000000045"), DAYS - 1, i -> "100"); // no bar
    candles(instrument("BOND", "EQ", "GB", "INE000000052"), DAYS, i -> "100"); // other series
    candles(instrument("FUND", "EQ", "EQ", "INF000000017"), DAYS, i -> "100"); // fund unit
    candles(instrument("NIFTY", "INDEX", "INDEX", null), DAYS, i -> "1000");

    var b = repository.breadth(LAST, "FAKE", List.of("EQ"));

    assertThat(b.advances()).isEqualTo(1);
    assertThat(b.declines()).isEqualTo(1);
    assertThat(b.unchanged()).isZero();
    assertThat(b.skipped()).isEqualTo(1);
    assertThat(b.withSma50()).isEqualTo(2);
    assertThat(b.aboveSma50()).isEqualTo(1);
    assertThat(b.advancingPct()).isEqualByComparingTo("50.0");
  }

  @Test
  void findsListedSharesBySymbolOnly() {
    long share = instrument("ALPHA", "EQ", "EQ", "INE000000011");
    instrument("BOND", "EQ", "GB", "INE000000029"); // other series
    instrument("FUND", "EQ", "EQ", "INF000000017"); // fund unit
    instrument("NIFTY", "INDEX", "INDEX", null); // no ISIN

    var ids = repository.shareIds(List.of("ALPHA", "BOND", "FUND", "NIFTY"), List.of("EQ"));

    assertThat(ids).containsExactly(org.assertj.core.api.Assertions.entry("ALPHA", share));
  }

  @Test
  void readsIndexBarsBySymbolOldestFirst() {
    candles(instrument("NIFTY", "INDEX", "INDEX", null), 5, i -> String.valueOf(1000 + i));
    candles(instrument("NIFTY IT", "INDEX", "INDEX", null), 3, i -> "500");

    var bars = repository.indexBars(List.of("NIFTY", "NIFTY IT", "NOPE"), "FAKE", START);

    assertThat(bars).containsOnlyKeys("NIFTY", "NIFTY IT");
    assertThat(bars.get("NIFTY")).hasSize(5);
    assertThat(bars.get("NIFTY").get(4).close()).isEqualByComparingTo("1004");
    assertThat(bars.get("NIFTY").get(0).tradingDate()).isEqualTo(START);
  }
}
