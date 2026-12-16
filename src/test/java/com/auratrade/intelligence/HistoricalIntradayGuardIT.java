package com.auratrade.intelligence;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.LegacyHistoricalState;
import com.auratrade.marketdata.LiveMarketTick;
import com.auratrade.marketdata.LiveQuoteCache;
import com.auratrade.marketdata.MarketDataGapRegistry;
import com.auratrade.marketdata.TradingCalendar;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Intraday revisions and entry-proximity advisories must not be written for a HISTORICAL_ONLY
 * instrument (review of PR #248, item 2). Each refusal has a live control built the same way, so a
 * refusal can only be blamed on the scope. The database has no rule against a provider key on a
 * historical identity, so the corrupt reference is created directly. Synthetic rows only; each test
 * rolls back.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
class HistoricalIntradayGuardIT extends PostgresIntegrationTest {

  /** Rows as they existed before V84: the historical guards are off for this transaction only. */
  @BeforeEach
  void legacyHistoricalState() {
    LegacyHistoricalState.disableV84Guards(jdbc);
  }

  private static final LocalDate SESSION = LocalDate.parse("2026-12-15");
  private static final Instant NOW = Instant.parse("2026-12-15T04:00:02Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final String PLAN =
      """
      {"signalType":"VWAP_RECLAIM","validUntil":"2026-12-15T04:10:02Z",
       "entry":100,"maxEntry":101,"stop":95,"target":110,"invalidation":96}
      """;

  @Autowired JdbcClient jdbc;
  @Autowired PlatformTransactionManager transactions;

  @Test
  void aStaleRevisionIsNotAppendedForAHistoricalInstrument() {
    long rec = intradayRecommendation(historicalInstrument());

    lifecycle(new LiveQuoteCache(CLOCK)).reconcile();

    assertThat(revisions(rec)).isEqualTo(1);
  }

  @Test
  void aStaleRevisionIsAppendedForALiveInstrumentControl() {
    long rec = intradayRecommendation(liveInstrument());

    lifecycle(new LiveQuoteCache(CLOCK)).reconcile();

    assertThat(revisions(rec)).isEqualTo(2);
  }

  @Test
  void aFreshInBandTickNeverRevisesAHistoricalInstrumentWithACorruptProviderKey() {
    long instrument = historicalInstrument();
    String key = providerKey(instrument);
    long rec = intradayRecommendation(instrument);
    LiveQuoteCache quotes = new LiveQuoteCache(CLOCK);
    quotes.onTick(tick(instrument, key, 100.0));

    lifecycle(quotes).reconcile();

    assertThat(revisions(rec)).isEqualTo(1);
  }

  @Test
  void aFreshInBandTickRevisesALiveInstrumentControl() {
    long instrument = liveInstrument();
    String key = providerKey(instrument);
    long rec = intradayRecommendation(instrument);
    LiveQuoteCache quotes = new LiveQuoteCache(CLOCK);
    quotes.onTick(tick(instrument, key, 100.0));

    lifecycle(quotes).reconcile();

    assertThat(revisions(rec)).isEqualTo(2);
  }

  @Test
  void entryProximityNeverAdvisesAHistoricalInstrument() {
    long owner = owner();
    long instrument = historicalInstrument();
    String key = providerKey(instrument);
    long rec = intradayRecommendation(instrument);
    LiveQuoteCache quotes = new LiveQuoteCache(CLOCK);
    quotes.onTick(tick(instrument, key, 99.75));

    proximity(quotes).reconcile();

    assertThat(advisories(owner, rec)).isZero();
  }

  @Test
  void entryProximityAdvisesALiveInstrumentControl() {
    long owner = owner();
    long instrument = liveInstrument();
    String key = providerKey(instrument);
    long rec = intradayRecommendation(instrument);
    LiveQuoteCache quotes = new LiveQuoteCache(CLOCK);
    quotes.onTick(tick(instrument, key, 99.75));

    proximity(quotes).reconcile();

    assertThat(advisories(owner, rec)).isEqualTo(1);
  }

  private IntradayQuoteLifecycle lifecycle(LiveQuoteCache quotes) {
    return new IntradayQuoteLifecycle(
        jdbc, new TransactionTemplate(transactions), quotes, new MarketDataGapRegistry(), CLOCK);
  }

  private RecommendationProximityRuntime proximity(LiveQuoteCache quotes) {
    return new RecommendationProximityRuntime(
        jdbc,
        new TransactionTemplate(transactions),
        quotes,
        new MarketDataGapRegistry(),
        new TradingCalendar(Set.of(), Set.of(), Set.of(2026)),
        CLOCK);
  }

  private static LiveMarketTick tick(long instrument, String key, double price) {
    return new LiveMarketTick(instrument, key, NOW.minusSeconds(1), NOW, NOW, price, null);
  }

  private static String unique() {
    return UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase();
  }

  /** 64 lowercase hex characters, as strategy_run's keys require. */
  private static String hex64() {
    return (UUID.randomUUID().toString() + UUID.randomUUID())
        .replace("-", "")
        .substring(0, 64)
        .toLowerCase();
  }

  private long historicalInstrument() {
    return jdbc.sql(
            """
            insert into instrument (exchange, isin, identity_scope)
            values ('NSE', :isin, 'HISTORICAL_ONLY')
            returning id
            """)
        .param("isin", "IN" + unique().substring(0, 9) + "7")
        .query(Long.class)
        .single();
  }

  private long liveInstrument() {
    return jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'EQ', :symbol, 'EQ', 'EQ', 'SYNTHETIC', :isin, 0.05, 1,
                    '2014-01-01', '2026-12-13')
            returning id
            """)
        .param("symbol", "SYN" + unique().substring(0, 6))
        .param("isin", "IN" + unique().substring(0, 9) + "7")
        .query(Long.class)
        .single();
  }

  private String providerKey(long instrument) {
    String key = "NSE_EQ|SYN" + unique();
    jdbc.sql(
            """
            insert into instrument_provider_key
              (provider, provider_key, instrument_id, first_seen_on, last_seen_on)
            values ('UPSTOX', :key, :id, '2026-01-01', '2026-12-31')
            """)
        .param("key", key)
        .param("id", instrument)
        .update();
    return key;
  }

  /**
   * A published intraday recommendation with its run, window and plan, mirroring the fixtures in
   * SwingRecommendationPublisherIT. Published ten minutes before the clock, valid for twenty.
   */
  private long intradayRecommendation(long instrument) {
    jdbc.sql(
            """
            insert into strategy_version
              (strategy_id, version, name, description, descriptor, parameters, registered_at)
            values ('intraday-fixture', '1.0.0', 'Fixture', 'Tests', '{"style":"INTRADAY"}', '{}', :now)
            on conflict do nothing
            """)
        .param("now", java.sql.Timestamp.from(NOW))
        .update();
    long run =
        jdbc.sql(
                """
                insert into strategy_run
                  (strategy_id, strategy_version, session_date, status, provider, universe_scope,
                   universe_count, universe_hash, data_as_of, regime_read_seq, canonical_inputs,
                   input_hash, idempotency_key, evaluation_count, covered_count, passed_count,
                   partial_count, failed_count, not_evaluated_count, skipped_count, error_count,
                   coverage_pct, app_version, started_at, completed_at)
                values ('intraday-fixture', '1.0.0', :day, 'COMPLETED', 'UPSTOX_LIVE', 'NIFTY500',
                  500, :hash, :day, 0, '{}', :hash, :key, 500, 500, 1, 0, 499, 0, 0, 0, 100, 'fixture',
                  '2026-12-15 03:49:00+00', '2026-12-15 03:50:00+00')
                returning id
                """)
            .param("day", SESSION)
            .param("hash", hex64())
            .param("key", hex64())
            .param("now", java.sql.Timestamp.from(NOW))
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into intraday_run_window
              (run_id, window_start, window_end, membership_date, candle_source)
            values (:run, '2026-12-15 03:49:00+00', '2026-12-15 03:50:00+00', :day, 'UPSTOX_LIVE')
            """)
        .param("run", run)
        .param("day", SESSION)
        .update();
    jdbc.sql(
            """
            insert into strategy_evaluation
              (run_id, instrument_id, symbol, evaluation_status, score, explanation, trade_plan)
            values (:run, :instrument, 'SYNINTRA', 'PASSED', 80, 'fixture', cast(:plan as jsonb))
            """)
        .param("run", run)
        .param("instrument", instrument)
        .param("plan", PLAN)
        .update();
    jdbc.sql(
            """
            insert into intraday_evaluation_evidence
              (run_id, instrument_id, candle_time, observed_at, open, high, low, close, volume,
               volume_complete, evidence)
            values (:run, :instrument, '2026-12-15 03:49:00+00', '2026-12-15 03:50:00+00',
              100, 101, 99, 100, 1000, true, '{}'::jsonb)
            """)
        .param("run", run)
        .param("instrument", instrument)
        .update();
    long rec =
        jdbc.sql(
                """
                insert into recommendation
                  (strategy_id, strategy_version, instrument_id, style, signal_session,
                   signal_type, setup_key, first_published_at)
                values ('intraday-fixture', '1.0.0', :instrument, 'INTRADAY', :day,
                  'VWAP_RECLAIM', :setup, '2026-12-15 03:50:02+00')
                returning id
                """)
            .param("instrument", instrument)
            .param("day", SESSION)
            .param("setup", "VWAP_RECLAIM:" + SESSION)
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into recommendation_revision
              (recommendation_id, revision, run_id, instrument_id, state, session_date,
               candle_time, observed_at, published_at, valid_until, change_reason, event_key,
               rank_in_run)
            values (:rec, 1, :run, :instrument, 'PUBLISHED', :day,
              '2026-12-15 03:49:00+00', '2026-12-15 03:50:01+00',
              '2026-12-15 03:50:02+00', '2026-12-15 04:10:02+00', 'NEW', :event, 1)
            """)
        .param("rec", rec)
        .param("run", run)
        .param("instrument", instrument)
        .param("day", SESSION)
        .param("event", hex64())
        .update();
    return rec;
  }

  private long revisions(long rec) {
    return jdbc.sql("select count(*) from recommendation_revision where recommendation_id = :rec")
        .param("rec", rec)
        .query(Long.class)
        .single();
  }

  private long owner() {
    return jdbc.sql(
            """
            insert into app_user (username, display_name, password_hash, role, status, created_at, created_by)
            values (:username, :username, 'fixture', 'OWNER', 'ACTIVE', now(), 'test')
            returning id
            """)
        .param("username", "owner-" + unique().toLowerCase())
        .query(Long.class)
        .single();
  }

  private long advisories(long owner, long rec) {
    return jdbc.sql(
            """
            select count(*) from user_notification
            where user_id = :owner and recommendation_advisory_key = :key
            """)
        .param("owner", owner)
        .param("key", "entry-near:" + rec + ":1")
        .query(Long.class)
        .single();
  }
}
