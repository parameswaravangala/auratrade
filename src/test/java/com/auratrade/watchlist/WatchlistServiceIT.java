package com.auratrade.watchlist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.LiveMarketTick;
import com.auratrade.marketdata.LiveQuoteCache;
import com.auratrade.paperbroker.PaperRepository;
import com.auratrade.platform.time.MarketZones;
import com.auratrade.screener.ScreenerService;
import com.auratrade.selection.DiscoveryRankingService;
import com.auratrade.selection.OpportunityDiscoveryService;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Watchlists on a real database with made-up shares and bars (no exchange data). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class WatchlistServiceIT extends PostgresIntegrationTest {

  private static final Instant NOW = Instant.parse("2026-12-03T05:00:00Z"); // 10:30 IST
  private static final LocalDate D1 = LocalDate.parse("2026-12-01");
  private static final LocalDate D2 = LocalDate.parse("2026-12-02");

  @Autowired WatchlistRepository repo;
  @Autowired PaperRepository accounts;
  @Autowired CandleSeriesReader reader;
  @Autowired ScreenerService screener;
  @Autowired OpportunityDiscoveryService discovery;
  @Autowired DiscoveryRankingService rankings;
  @Autowired JdbcClient jdbc;
  @Autowired org.springframework.transaction.PlatformTransactionManager transactions;

  private LiveQuoteCache quotes;
  private WatchlistService watchlists;
  private long acme;
  private long account1;
  private long account2;

  @BeforeEach
  void setUp() {
    jdbc.sql(
            "truncate autonomy_switch_event, paper_account_autonomy, watchlist_item, watchlist, discovery_ranking, discovery_run,"
                + " price_adjustment, paper_review, paper_equity, paper_signal_snapshot,"
                + " paper_trade, paper_position, paper_order, paper_account_settings, paper_account_event, paper_account, candle_quality,"
                + " candle, instrument_alias, instrument_provider_key, instrument"
                + " restart identity cascade")
        .update();
    acme = instrument("ACME", "INE000A01004");
    instrument("BETA", "INE000B01002");
    candle(acme, D1, "100");
    account1 = account("one");
    account2 = account("two");
    quotes = new LiveQuoteCache(Clock.fixed(NOW, ZoneOffset.UTC));
    watchlists =
        new WatchlistService(
            repo,
            accounts,
            reader,
            screener,
            discovery,
            rankings,
            quotes,
            Clock.fixed(NOW, ZoneOffset.UTC),
            new com.auratrade.paperbroker.PaperTestMarkers(
                accounts,
                new com.auratrade.paperbroker.PaperScopeGuard(
                    com.auratrade.paperbroker.PaperTestScope.OFF),
                new org.springframework.transaction.support.TransactionTemplate(transactions),
                new com.auratrade.platform.audit.AuditLog(jdbc, Clock.fixed(NOW, ZoneOffset.UTC)),
                Clock.fixed(NOW, ZoneOffset.UTC)));
  }

  @Test
  void addsAShareWithItsLatestCloseAndMeasuresTheMoveSince() {
    WatchlistView.Row added = watchlists.add(account1, "acme", WatchlistService.Source.RADAR, " ");

    assertThat(added.symbol()).isEqualTo("ACME");
    assertThat(added.addedBy()).isEqualTo("OWNER");
    assertThat(added.addedFrom()).isEqualTo("RADAR");
    assertThat(added.addedSession()).isEqualTo(D1);
    assertThat(added.addedClose()).isEqualByComparingTo("100");
    assertThat(added.note()).isNull();
    assertThat(added.radar().onRadar()).isFalse();

    candle(acme, D2, "108");
    WatchlistService.View view = watchlists.view(account1);

    assertThat(view.accountName()).isEqualTo("one");
    assertThat(view.session()).isEqualTo(D2);
    assertThat(view.items())
        .singleElement()
        .satisfies(row -> {
          assertThat(row.lastClose()).isEqualByComparingTo("108");
          assertThat(row.sinceAddedPct()).isEqualByComparingTo("8.00");
          assertThat(row.dayChangePct()).isEqualByComparingTo("8.00");
          assertThat(row.live().freshness()).isEqualTo("UNAVAILABLE");
        });
  }

  @Test
  void eachAccountHasItsOwnList() {
    watchlists.add(account1, "ACME", WatchlistService.Source.STOCK_PAGE, "watch the results");

    assertThat(watchlists.view(account1).items()).hasSize(1);
    assertThat(watchlists.view(account2).items()).isEmpty();
    assertThat(watchlists.remove(account2, acme)).isFalse();
    assertThat(watchlists.remove(account1, acme)).isTrue();
    assertThat(watchlists.view(account1).items()).isEmpty();
  }

  @Test
  void refusesDuplicatesUnknownSharesAndUnknownAccounts() {
    watchlists.add(account1, "ACME", WatchlistService.Source.RADAR, null);

    assertThatThrownBy(() -> watchlists.add(account1, "ACME", WatchlistService.Source.RADAR, null))
        .isInstanceOf(WatchlistService.AlreadyListed.class);
    assertThatThrownBy(() -> watchlists.add(account1, "NOPE", WatchlistService.Source.RADAR, null))
        .isInstanceOf(WatchlistService.UnknownShare.class);
    assertThatThrownBy(() -> watchlists.add(999, "ACME", WatchlistService.Source.RADAR, null))
        .isInstanceOf(WatchlistService.UnknownAccount.class);
    assertThatThrownBy(() -> watchlists.add(account1, "AC ME", null, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> watchlists.add(account1, "BETA", null, "x".repeat(WatchlistService.MAX_NOTE + 1)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aShareWithoutBarsIsListedWithNothingComputed() {
    WatchlistView.Row added = watchlists.add(account1, "BETA", null, null);

    assertThat(added.addedFrom()).isEqualTo("OTHER");
    assertThat(added.addedSession()).isNull();
    assertThat(watchlists.view(account1).items().get(0).sinceAddedPct()).isNull();
  }

  @Test
  void showsAFreshLiveQuoteAgainstTheLastClose() {
    watchlists.add(account1, "ACME", WatchlistService.Source.RADAR, null);
    quotes.onTick(new LiveMarketTick(acme, "NSE_EQ|X", NOW, NOW, NOW, 102.5, 1000L));

    WatchlistView.Row row = watchlists.view(account1).items().get(0);

    assertThat(row.live().freshness()).isEqualTo("LIVE");
    assertThat(row.liveChangePct()).isEqualByComparingTo("2.50");
  }

  private long instrument(String symbol, String isin) {
    return jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'EQ', :symbol, 'EQ', 'EQ', :name, :isin, 0.05, 1,
                    '2026-01-01', '2026-12-03')
            returning id
            """)
        .param("symbol", symbol)
        .param("name", symbol + " LTD")
        .param("isin", isin)
        .query(Long.class)
        .single();
  }

  private void candle(long id, LocalDate date, String close) {
    BigDecimal c = new BigDecimal(close);
    jdbc.sql(
            """
            insert into candle (instrument_id, bar_interval, source, ts, open, high, low, close,
                                volume, ingested_at)
            values (:id, 'DAY', :source, :ts, :c, :c, :c, :c, 1000, :now)
            """)
        .param("id", id)
        .param("source", discovery.source())
        .param("ts", Timestamp.from(date.atStartOfDay(MarketZones.IST).toInstant()))
        .param("c", c)
        .param("now", Timestamp.from(NOW))
        .update();
  }

  private long account(String name) {
    return jdbc.sql(
            """
            insert into paper_account (name, screen, initial_capital, cash, max_positions,
              risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
              slippage_bps, go_live_criteria, started_on, created_at)
            values (:name, 'screen-x', 1000000, 1000000, 10, 0.01, 0.2, 3, 120, true, 5,
                    'synthetic criteria', '2026-12-01', :now)
            returning id
            """)
        .param("name", name)
        .param("now", Timestamp.from(NOW))
        .query(Long.class)
        .single();
  }
}
