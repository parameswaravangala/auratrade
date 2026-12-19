package com.auratrade.watchlist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.LiveQuoteCache;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.paperbroker.PaperRepository;
import com.auratrade.platform.autonomy.AutonomySwitches;
import com.auratrade.platform.time.MarketZones;
import com.auratrade.screener.ScreenerService;
import com.auratrade.selection.DiscoveryRankingRepository;
import com.auratrade.selection.DiscoveryRankingService;
import com.auratrade.selection.OpportunityDiscoveryService;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The autonomy switches and the radar-driven watchlist update, on made-up data. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class AutonomyAndAutoWatchlistIT extends PostgresIntegrationTest {

  private static final Instant NOW = Instant.parse("2026-12-03T15:00:00Z");

  @Autowired WatchlistRepository repo;
  @Autowired PaperRepository accounts;
  @Autowired CandleSeriesReader reader;
  @Autowired ScreenerService screener;
  @Autowired OpportunityDiscoveryService discovery;
  @Autowired DiscoveryRankingService rankingService;
  @Autowired DiscoveryRankingRepository rankings;
  @Autowired TradingCalendar calendar;
  @Autowired PlatformTransactionManager transactions;
  @Autowired JdbcClient jdbc;

  private AutonomySwitches switches;
  private WatchlistService watchlists;
  private WatchlistAutoUpdate updates;
  private long auto;
  private long manual;
  private List<LocalDate> days;

  @BeforeEach
  void setUp() {
    jdbc.sql(
            "truncate autonomy_switch_event, paper_account_autonomy, watchlist_item, watchlist,"
                + " discovery_ranking, discovery_run, price_adjustment, paper_review,"
                + " paper_equity, paper_signal_snapshot, paper_trade, paper_position,"
                + " paper_order, paper_account_settings, paper_account_event, paper_account, candle_quality, historical_identity_extraction, historical_identity_observation, nse_bhavcopy_absence, nse_bhavcopy_import_selection, nse_bhavcopy_archive, candle, instrument_alias,"
                + " instrument_provider_key, instrument restart identity cascade")
        .update();
    jdbc.sql("update autonomy_master set enabled = false, changed_by = 'test', changed_at = now()")
        .update();
    Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    switches =
        new AutonomySwitches(
            jdbc,
            new TransactionTemplate(transactions),
            clock,
            event -> {},
            new com.auratrade.platform.audit.AuditLog(jdbc, clock));
    watchlists =
        new WatchlistService(
            repo,
            accounts,
            reader,
            screener,
            discovery,
            rankingService,
            new LiveQuoteCache(clock),
            clock,
            new com.auratrade.paperbroker.PaperTestMarkers(
                accounts,
                new com.auratrade.paperbroker.PaperScopeGuard(
                    com.auratrade.paperbroker.PaperTestScope.OFF),
                new org.springframework.transaction.support.TransactionTemplate(transactions),
                new com.auratrade.platform.audit.AuditLog(jdbc, clock),
                clock));
    updates =
        new WatchlistAutoUpdate(
            watchlists, repo, accounts, switches, rankings, discovery, calendar, clock);
    auto = account("auto-swing-1");
    manual = account("manual-1");
    days =
        calendar.tradingDaysBetween(LocalDate.parse("2026-11-02"), LocalDate.parse("2026-12-02"));
  }

  @Test
  void anAccountIsAutonomousOnlyWhileBothSwitchesAreOnAndEveryChangeIsKept() {
    assertThat(switches.isAutonomous(auto)).isFalse();

    // Account switches are locked off while the platform switch is off (ADR 0079).
    assertThatThrownBy(() -> switches.setAccount(auto, true, "owner", "too early"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("locked");

    switches.setMaster(true, "owner", null);
    assertThat(switches.isAutonomous(auto)).isFalse(); // nothing turns on by itself
    switches.setAccount(auto, true, "owner", "monitor for a few days");
    assertThat(switches.isAutonomous(auto)).isTrue();
    assertThat(switches.isAutonomous(manual)).isFalse();

    // Off turns the account switch off too, and turning the platform on again does not restore it.
    switches.setMaster(false, "owner", "pause everything");
    assertThat(switches.isAutonomous(auto)).isFalse();
    assertThat(switches.accounts().get(auto).enabled()).isFalse();
    assertThat(switches.accounts().get(auto).note()).isEqualTo(AutonomySwitches.PLATFORM_OFF);
    switches.setMaster(true, "owner", null);
    assertThat(switches.isAutonomous(auto)).isFalse();

    assertThat(switches.events(10))
        .extracting(AutonomySwitches.Event::accountId, AutonomySwitches.Event::enabled)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(null, true),
            org.assertj.core.groups.Tuple.tuple(auto, false),
            org.assertj.core.groups.Tuple.tuple(null, false),
            org.assertj.core.groups.Tuple.tuple(auto, true),
            org.assertj.core.groups.Tuple.tuple(null, true));
    assertThatThrownBy(() -> switches.setAccount(999, true, "owner", null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> switches.setMaster(true, " ", null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void addsNewRadarEntriesAndDropsItsOwnAfterTenSessionsOffButNeverTheOwners() {
    LocalDate today = days.get(days.size() - 1);
    LocalDate yesterday = days.get(days.size() - 2);
    long acme = instrument("ACME", "INE000A01004");
    long beta = instrument("BETA", "INE000B01002");
    long gone = instrument("GONE", "INE000C01000");
    long mine = instrument("MINE", "INE000D01008");
    for (long id : new long[] {acme, beta, gone, mine}) {
      candle(id, today, "100");
    }
    // GONE last qualified 11 sessions ago; BETA qualified yesterday and today (not new).
    LocalDate longAgo = days.get(days.size() - 12);
    run(longAgo);
    ranking(longAgo, gone, "GONE", 1, "80");
    ranking(longAgo, mine, "MINE", 2, "80");
    run(yesterday);
    ranking(yesterday, beta, "BETA", 1, "75");
    run(today);
    ranking(today, acme, "ACME", 1, "90");
    ranking(today, beta, "BETA", 2, "75");
    switches.setMaster(true, "owner", null);
    switches.setAccount(auto, true, "owner", null);

    long list = repo.forAccount(auto, NOW).id();
    repo.add(list, item(gone, "GONE", "AUTO"));
    repo.add(list, item(mine, "MINE", "OWNER"));

    List<WatchlistAutoUpdate.Result> results = updates.updateAll(today);

    assertThat(results)
        .singleElement()
        .satisfies(r -> {
          assertThat(r.accountId()).isEqualTo(auto);
          assertThat(r.added()).isEqualTo(1);
          assertThat(r.dropped()).isEqualTo(1);
        });
    assertThat(repo.items(list))
        .extracting(WatchlistRepository.Item::symbol, WatchlistRepository.Item::addedBy)
        .containsExactlyInAnyOrder(
            org.assertj.core.groups.Tuple.tuple("MINE", "OWNER"),
            org.assertj.core.groups.Tuple.tuple("ACME", "AUTO"));
    // The manual account was not touched, and a second run adds nothing new.
    assertThat(repo.countForAccount(manual)).isZero();
    assertThat(updates.updateAll(today).get(0).added()).isZero();

    switches.setMaster(false, "owner", null);
    assertThat(updates.updateAll(today)).isEmpty();
  }

  private WatchlistRepository.Item item(long id, String symbol, String by) {
    return new WatchlistRepository.Item(
        id, symbol, NOW, by, "RADAR", null, null, null, List.of(), null);
  }

  private void run(LocalDate d) {
    jdbc.sql(
            """
            insert into discovery_run (as_of, candle_source, evaluated, scored, skipped,
                                       computed_at)
            values (:d, :source, 4, 4, '{}'::jsonb, :now)
            """)
        .param("d", d)
        .param("source", discovery.source())
        .param("now", Timestamp.from(NOW))
        .update();
  }

  private void ranking(LocalDate d, long id, String symbol, int rank, String score) {
    jdbc.sql(
            """
            insert into discovery_ranking (as_of, candle_source, instrument_id, symbol, name,
                score_rank, score, patterns, factors, unavailable_factors)
            values (:d, :source, :id, :symbol, :symbol, :rank, :score,
                    '["pullback-continuation"]'::jsonb, '[]'::jsonb, '[]'::jsonb)
            """)
        .param("d", d)
        .param("source", discovery.source())
        .param("id", id)
        .param("symbol", symbol)
        .param("rank", rank)
        .param("score", new BigDecimal(score))
        .update();
  }

  private long instrument(String symbol, String isin) {
    return jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'EQ', :symbol, 'EQ', 'EQ', :symbol, :isin, 0.05, 1,
                    '2026-01-01', '2026-12-03')
            returning id
            """)
        .param("symbol", symbol)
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
