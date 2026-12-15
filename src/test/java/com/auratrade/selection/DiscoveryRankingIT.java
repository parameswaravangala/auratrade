package com.auratrade.selection;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Stored discovery rankings on made-up shares (no exchange data) over the real NSE calendar: a
 * stored session reads back exactly as a live pass computes it, and a share's rank is found for the
 * latest stored session and the one before.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class DiscoveryRankingIT extends PostgresIntegrationTest {

  private static final BigDecimal ZERO_MIN = BigDecimal.ZERO;

  @Autowired DiscoveryRankingService rankings;
  @Autowired MarketDataProvider provider;
  @Autowired TradingCalendar calendar;
  @Autowired JdbcClient jdbc;

  private LocalDate previous;
  private LocalDate latest;

  @BeforeEach
  void setUp() {
    jdbc.sql(
            "truncate discovery_ranking, discovery_run, price_adjustment, candle_quality, historical_identity_extraction, historical_identity_observation, nse_bhavcopy_absence, nse_bhavcopy_import_selection, nse_bhavcopy_archive, candle,"
                + " autonomy_switch_event, paper_account_autonomy, watchlist_item, watchlist, instrument_alias, instrument_provider_key, instrument restart identity cascade")
        .update();
    List<LocalDate> days =
        calendar.tradingDaysBetween(LocalDate.parse("2024-01-01"), LocalDate.parse("2025-03-31"));
    days = days.subList(days.size() - 262, days.size());
    previous = days.get(days.size() - 2);
    latest = days.get(days.size() - 1);
    long rise = instrument("RISE", "INE000A01004");
    long flat = instrument("FLAT", "INE000A01012");
    long fall = instrument("FALL", "INE000A01020");
    for (int i = 0; i < days.size(); i++) {
      boolean last = i == days.size() - 1;
      candle(rise, days.get(i), BigDecimal.valueOf(100 + i * 0.5), last ? 900_000 : 200_000);
      candle(flat, days.get(i), BigDecimal.valueOf(i % 2 == 0 ? 100 : 100.5), 200_000);
      candle(fall, days.get(i), BigDecimal.valueOf(250 - i * 0.4), 200_000);
    }
  }

  @Test
  void aStoredSessionReadsBackExactlyAsALivePass() {
    var stored = rankings.store(latest);
    assertThat(stored.scored()).isEqualTo(3);

    var fromTable = rankings.discovery(Optional.of(latest), 10, ZERO_MIN, false);
    var live = rankings.discovery(Optional.of(latest), 10, ZERO_MIN, true);

    assertThat(fromTable.origin()).isEqualTo(DiscoveryRankingService.Origin.STORED);
    assertThat(live.origin()).isEqualTo(DiscoveryRankingService.Origin.LIVE);
    assertThat(fromTable.run().candidates()).isNotEmpty();
    assertThat(fromTable.run())
        .usingRecursiveComparison()
        .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
        .isEqualTo(live.run());
    // Without asOf, the latest candle session is read, and it is stored.
    assertThat(rankings.discovery(Optional.empty(), 10, ZERO_MIN, false).origin())
        .isEqualTo(DiscoveryRankingService.Origin.STORED);
  }

  @Test
  void aSessionThatIsNotStoredIsComputedLive() {
    assertThat(rankings.discovery(Optional.of(latest), 10, ZERO_MIN, false).origin())
        .isEqualTo(DiscoveryRankingService.Origin.LIVE);
  }

  @Test
  void rankLookupGivesTheLatestAndPreviousSession() {
    rankings.store(previous);
    rankings.store(latest);

    var lookup = rankings.rank("rise", Optional.empty(), ZERO_MIN);

    assertThat(lookup.symbol()).isEqualTo("RISE");
    assertThat(lookup.isin()).isEqualTo("INE000A01004");
    assertThat(lookup.latest().asOf()).isEqualTo(latest);
    assertThat(lookup.latest().ranked()).isTrue();
    assertThat(lookup.latest().scored()).isEqualTo(3);
    assertThat(lookup.latest().scoreRank()).isEqualTo(1);
    assertThat(lookup.previous().asOf()).isEqualTo(previous);
    assertThat(lookup.previous().ranked()).isTrue();
    assertThat(lookup.previous().scoreRank()).isNotNull();

    // As of the earlier session, "latest" is that one and the session before it is not stored.
    var earlier = rankings.rank("RISE", Optional.of(previous), ZERO_MIN);
    assertThat(earlier.latest().asOf()).isEqualTo(previous);
    assertThat(earlier.previous()).isNull();
  }

  @Test
  void anUnknownShareIsUnrankedInAStoredSession() {
    rankings.store(latest);

    var lookup = rankings.rank("NOSUCH", Optional.empty(), ZERO_MIN);

    assertThat(lookup.instrumentId()).isNull();
    assertThat(lookup.latest().ranked()).isFalse();
    assertThat(lookup.latest().scored()).isEqualTo(3);
    assertThat(lookup.latest().scoreRank()).isNull();
  }

  @Test
  void nothingStoredMeansNoSessions() {
    var lookup = rankings.rank("RISE", Optional.empty(), ZERO_MIN);
    assertThat(lookup.latest()).isNull();
    assertThat(lookup.previous()).isNull();
  }

  @Test
  void storingASessionAgainReplacesIt() {
    rankings.store(latest);
    rankings.store(latest);

    assertThat(jdbc.sql("select count(*) from discovery_ranking").query(Integer.class).single())
        .isEqualTo(3);
    assertThat(jdbc.sql("select count(*) from discovery_run").query(Integer.class).single())
        .isEqualTo(1);
  }

  private long instrument(String symbol, String isin) {
    return jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'EQ', :symbol, 'EQ', 'EQ', :name, :isin, 0.05, 1,
                    '2024-01-01', '2026-01-01')
            returning id
            """)
        .param("symbol", symbol)
        .param("name", symbol + " LTD")
        .param("isin", isin)
        .query(Long.class)
        .single();
  }

  private void candle(long id, LocalDate date, BigDecimal close, long volume) {
    jdbc.sql(
            """
            insert into candle (instrument_id, bar_interval, source, ts, open, high, low, close,
                                volume, ingested_at)
            values (:id, 'DAY', :source, :ts, :o, :h, :l, :c, :v, :now)
            """)
        .param("id", id)
        .param("source", provider.name())
        .param("ts", Timestamp.from(date.atStartOfDay(MarketZones.IST).toInstant()))
        .param("o", close.subtract(new BigDecimal("0.25")))
        .param("h", close.add(BigDecimal.ONE))
        .param("l", close.subtract(BigDecimal.ONE))
        .param("c", close)
        .param("v", volume)
        .param("now", Timestamp.from(Instant.parse("2026-01-01T00:00:00Z")))
        .update();
  }
}
