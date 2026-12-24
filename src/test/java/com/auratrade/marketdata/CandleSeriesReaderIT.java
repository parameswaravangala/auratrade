package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Made-up instruments and candles; checks lookback, as-of cut-off, filters and the index read. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class CandleSeriesReaderIT extends PostgresIntegrationTest {

  @Autowired CandleRepository candles;
  @Autowired CandleSeriesReader reader;
  @Autowired JdbcClient jdbc;

  private long insert(String symbol, String segment, String series, String isin, String seen) {
    return jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', :segment, :symbol, :series, :series, :symbol, :isin, 0.05, 1,
                    :seen, :seen)
            returning id
            """)
        .param("segment", segment)
        .param("symbol", symbol)
        .param("series", series)
        .param("isin", isin)
        .param("seen", LocalDate.parse(seen))
        .query(Long.class)
        .single();
  }

  private void days(long id, int count) {
    List<Candle> list = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      BigDecimal p = BigDecimal.valueOf(100 + i);
      list.add(Candle.daily(LocalDate.parse("2026-01-01").plusDays(i), p, p, p, p, 10));
    }
    candles.upsert(id, Interval.DAY, "TESTSRC", list, Instant.parse("2026-11-26T00:00:00Z"));
  }

  @BeforeEach
  void setUp() {
    jdbc.sql(
            "truncate paper_review, paper_equity, paper_signal_snapshot, paper_trade, paper_position, paper_order, paper_account_settings, paper_account_event, paper_account,"
                + " candle_quality, historical_identity_extraction, historical_identity_observation, nse_bhavcopy_absence, nse_bhavcopy_import_selection, nse_bhavcopy_archive, candle, backfill_item, backfill_request, autonomy_switch_event, paper_account_autonomy, watchlist_item, watchlist, instrument_alias,"
                + " instrument_provider_key, instrument restart identity cascade")
        .update();
    days(insert("ALPHA", "EQ", "EQ", InstrumentLoaderIT.isin(1), "2026-11-26"), 10);
    days(insert("BETA", "EQ", "EQ", InstrumentLoaderIT.isin(2), "2026-11-26"), 3);
    days(insert("BOND", "EQ", "N0", InstrumentLoaderIT.isin(3), "2026-11-26"), 10);
    days(insert("GONE", "EQ", "EQ", InstrumentLoaderIT.isin(4), "2026-11-20"), 10);
    days(insert("NIFTY", "INDEX", "INDEX", null, "2026-11-26"), 10);
    // A fund unit (ETF): series EQ like a share, told apart only by its ISIN. Made-up ISIN.
    days(insert("FUNDX", "EQ", "EQ", "INF000TEST01", "2026-11-26"), 10);
  }

  @Test
  void returnsTheLastNCandlesUpToAsOfForActiveCompanySharesOnly() {
    List<CandleSeriesReader.Series> seen = new ArrayList<>();

    reader.forEachShare(
        "TESTSRC", Interval.DAY, LocalDate.parse("2026-01-08"), 5, List.of("EQ"), seen::add);

    assertThat(seen).extracting(CandleSeriesReader.Series::symbol).containsExactly("ALPHA", "BETA");
    var alpha = seen.get(0);
    assertThat(alpha.candles()).hasSize(5);
    assertThat(alpha.lastDate()).isEqualTo(LocalDate.parse("2026-01-08"));
    assertThat(alpha.candles().get(0).tradingDate()).isEqualTo(LocalDate.parse("2026-01-04"));
    assertThat(seen.get(1).candles()).hasSize(3); // BETA has only three days
  }

  @Test
  void readsAnIndexAndTheLatestDate() {
    var nifty = reader.index("TESTSRC", Interval.DAY, "NIFTY", LocalDate.parse("2026-01-10"), 4);

    assertThat(nifty).isPresent();
    assertThat(nifty.get().candles()).hasSize(4);
    assertThat(reader.latestDate("TESTSRC", Interval.DAY)).contains(LocalDate.parse("2026-01-10"));
    assertThat(reader.latestDate("NOSUCH", Interval.DAY)).isEmpty();
  }

  @Test
  void theStampOfASessionChangesOnlyWithItsOwnCandles() {
    LocalDate day = LocalDate.parse("2026-01-08");
    String before = reader.stamp("TESTSRC", Interval.DAY, day);
    assertThat(before).doesNotStartWith("0 ");
    assertThat(reader.stamp("NOSUCH", Interval.DAY, day)).startsWith("0 ");

    touch("2026-01-07");
    assertThat(reader.stamp("TESTSRC", Interval.DAY, day)).isEqualTo(before);
    touch("2026-01-08");
    assertThat(reader.stamp("TESTSRC", Interval.DAY, day)).isNotEqualTo(before);
  }

  private void touch(String day) {
    jdbc.sql(
            """
            update candle set ingested_at = ingested_at + interval '1 minute'
            where source = 'TESTSRC' and bar_interval = 'DAY'
              and (ts at time zone 'Asia/Kolkata')::date = cast(:day as date)
            """)
        .param("day", day)
        .update();
  }

  private void adjustment(String symbol, String exDate, String factor, String status) {
    jdbc.sql(
            """
            insert into price_adjustment (instrument_id, candle_source, ex_date, factor,
              observed_ratio, source, status, detail, detected_at)
            select id, 'TESTSRC', :exDate, :factor, :factor, 'INFERRED', :status, 'test', now()
            from instrument where trading_symbol = :symbol
            """)
        .param("exDate", LocalDate.parse(exDate))
        .param("factor", new BigDecimal(factor))
        .param("status", status)
        .param("symbol", symbol)
        .update();
  }

  private CandleSeriesReader.Series read(CandleSeriesReader r, String asOf, String symbol) {
    List<CandleSeriesReader.Series> seen = new ArrayList<>();
    r.forEachShare("TESTSRC", Interval.DAY, LocalDate.parse(asOf), 10, List.of("EQ"), seen::add);
    return seen.stream().filter(x -> x.symbol().equals(symbol)).findFirst().orElseThrow();
  }

  @Test
  void appliesActiveFactorsBeforeTheExDateOnly() {
    adjustment("ALPHA", "2026-01-06", "0.5", "ACTIVE");
    adjustment("BETA", "2026-01-02", "0.5", "UNCONFIRMED");

    var alpha = read(reader, "2026-01-08", "ALPHA");
    // 2026-01-05 closed at 104 raw; 2026-01-06 (the ex-date) stays raw at 105.
    assertThat(alpha.candles().get(4).close()).isEqualByComparingTo("52");
    assertThat(alpha.candles().get(4).volume()).isEqualTo(20);
    assertThat(alpha.candles().get(5).close()).isEqualByComparingTo("105");
    assertThat(read(reader, "2026-01-08", "BETA").candles().get(0).close())
        .isEqualByComparingTo("100");
  }

  @Test
  void aBacktestReadBeforeTheExDateSeesRawPricesAndRawReadsNeverAdjust() {
    adjustment("ALPHA", "2026-01-06", "0.5", "ACTIVE");

    assertThat(reader.adjusted()).isTrue();
    assertThat(read(reader, "2026-01-05", "ALPHA").candles().get(4).close())
        .isEqualByComparingTo("104");
    assertThat(reader.raw().adjusted()).isFalse();
    assertThat(read(reader.raw(), "2026-01-08", "ALPHA").candles().get(4).close())
        .isEqualByComparingTo("104");
  }
}
