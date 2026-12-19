package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleIngestionService;
import com.auratrade.marketdata.CandleRepository;
import com.auratrade.marketdata.CandleValidator;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.QualityRules;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * OM-27 slice 3 of the full scope: the Radar as the scoped account's entry source. The stored
 * discovery ranking (a fixture) for the session is the only source: the job waits while it is not
 * stored, never falls back to an older session's ranking, then proposes from the session's own
 * ranking for the scoped account only. The other account, on the same Radar, stays untouched.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
      "auratrade.jobs.enabled=true",
      "auratrade.jobs.allowlist=paper-trading-test",
      "auratrade.paper-test.enabled=true",
      "auratrade.paper-test.account-id=" + PaperScopedRadarIT.SCOPED,
      "auratrade.paper-test.starts-at=2024-01-01T00:00:00+05:30",
      "auratrade.paper-test.ends-at=2026-12-31T23:59:59+05:30",
      "auratrade.jobs.paper-trading.live-delay-ms=3600000",
      "auratrade.jobs.paper-trading.activity-delay-ms=3600000",
      "spring.main.allow-bean-definition-overriding=true"
    })
class PaperScopedRadarIT extends PostgresIntegrationTest {

  static final long SCOPED = 987654361L;
  static final long OTHER = 987654362L;
  private static final BigDecimal CASH = new BigDecimal("1000000");
  private static final PaperScopedLifecycleIT.MutableClock CLOCK =
      new PaperScopedLifecycleIT.MutableClock(Instant.parse("2025-01-01T00:00:00Z"));
  private static final PaperScopedLifecycleIT.SessionProvider SYNTHETIC =
      new PaperScopedLifecycleIT.SessionProvider();

  @Autowired JobRunner jobRunner;
  @Autowired PaperTradingJob paperJob;
  @Autowired PaperRepository repo;
  @Autowired CandleRepository candleRepository;
  @Autowired TradingCalendar calendar;
  @Autowired MarketDataProvider provider;
  @Autowired JdbcClient jdbc;

  private LocalDate breakout;
  private LocalDate fillDate;
  private long instrumentId;

  @BeforeEach
  void setUp() {
    for (String sql :
        new String[] {
          "DELETE FROM paper_activity_runtime_state WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_test_eligibility_revocation WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_test_eligibility WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_review WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_equity WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_signal_snapshot WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_trade WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_position WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_order WHERE account_id IN (:a, :b)",
          "DELETE FROM discovery_run"
        }) {
      jdbc.sql(sql).param("a", SCOPED).param("b", OTHER).update();
    }
    insertAccount(SCOPED);
    insertAccount(OTHER);
    jdbc.sql("DELETE FROM job_run WHERE job_name = :job").param("job", "eod-candles").update();
    jdbc.sql("update job_lock set locked_until = timestamptz '2000-01-01 00:00:00+00'").update();
    SYNTHETIC.sessionBars.clear();

    String tag = Long.toString(System.nanoTime() % 1_000_000_000L);
    String symbol = "RD" + tag.substring(0, Math.min(6, tag.length()));
    instrumentId = insertInstrument(symbol, tag);
    List<LocalDate> days =
        calendar.tradingDaysBetween(LocalDate.parse("2024-01-01"), LocalDate.parse("2025-03-31"));
    int start = days.size() - 257;
    List<Candle> bars = new ArrayList<>();
    for (int i = start; i < start + 252; i++) {
      bars.add(bar(days.get(i), "100", "101", "99", "100", 200_000));
    }
    breakout = days.get(start + 252);
    fillDate = days.get(start + 253);
    bars.add(bar(breakout, "104", "106", "103", "105", 600_000));
    bars.add(bar(fillDate, "105", "107", "104", "106", 300_000));
    var result =
        ingestion(bars).ingest(symbol, Interval.DAY, days.get(start), days.get(start + 253));
    assertThat(result.hasErrors()).isFalse();
    SYNTHETIC.sessionBars.put(provider.name() + "|" + symbol, bars.get(bars.size() - 1));

    jdbc.sql(
            """
            INSERT INTO job_run (job_name, trigger_type, window_from, window_to, status, items_ok,
                items_failed, started_at, finished_at)
            VALUES ('eod-candles', 'SCHEDULE', :from, :to, 'SUCCEEDED', 1, 0, :now, :now)
            """)
        .param("from", days.get(start))
        .param("to", breakout)
        .param("now", Timestamp.from(Instant.parse("2026-12-18T12:00:00Z")))
        .update();
    // An older session's ranking exists: the Radar must never use it for the fill date.
    storeRanking(days.get(start + 251), 90);
    jdbc.sql("UPDATE paper_account SET started_on = :d WHERE id IN (:a, :b)")
        .param("d", breakout)
        .param("a", SCOPED)
        .param("b", OTHER)
        .update();
    repo.grantPaperTest(SCOPED, "integration-test", "OM-27 slice 3 radar");
  }

  @Test
  void theRadarWaitsForItsOwnSessionAndThenProposesOnlyForTheScopedAccount() {
    // 1. Fill date, before the ranking for that session is stored: the job waits, proposes nothing.
    CLOCK.set(ist(fillDate, 8, 30));
    assertThat(jobRunner.run(paperJob, JobRunRepository.Trigger.MANUAL))
        .isEqualTo(JobRunner.Result.RAN);
    assertThat(repo.orders(SCOPED, "PROPOSED", 50))
        .as("no fallback to an older ranking while the session's ranking is missing")
        .isEmpty();

    // 2. The session's ranking is stored (the discovery-ranking job's output, as a fixture).
    storeRanking(breakout, 75);

    // 3. The job runs again: the scoped account proposes from the session's own ranking.
    CLOCK.set(ist(fillDate, 8, 35));
    assertThat(jobRunner.run(paperJob, JobRunRepository.Trigger.MANUAL))
        .isEqualTo(JobRunner.Result.RAN);
    var proposals = repo.orders(SCOPED, "PROPOSED", 50);
    assertThat(proposals).as("the scoped Radar proposes from the session's ranking").isNotEmpty();
    assertThat(proposals).allMatch(o -> o.instrumentId() == instrumentId);

    // 4. The other account, on the same Radar, is outside the scope and proposes nothing.
    assertThat(repo.orders(OTHER, "PROPOSED", 50)).as("other account proposes nothing").isEmpty();
    assertThat(
            jdbc.sql("SELECT cash FROM paper_account WHERE id = :id")
                .param("id", OTHER)
                .query(BigDecimal.class)
                .single())
        .as("control: cash unchanged")
        .isEqualByComparingTo(CASH);
  }

  /** A stored discovery session with one qualifying share (score at least 60, one pattern tag). */
  private void storeRanking(LocalDate asOf, int score) {
    jdbc.sql("DELETE FROM discovery_ranking WHERE as_of = :d AND candle_source = :s")
        .param("d", asOf)
        .param("s", provider.name())
        .update();
    jdbc.sql("DELETE FROM discovery_run WHERE as_of = :d AND candle_source = :s")
        .param("d", asOf)
        .param("s", provider.name())
        .update();
    jdbc.sql(
            """
            INSERT INTO discovery_run (as_of, candle_source, evaluated, scored, skipped, computed_at)
            VALUES (:d, :s, 1, 1, '{}'::jsonb, :now)
            """)
        .param("d", asOf)
        .param("s", provider.name())
        .param("now", Timestamp.from(Instant.parse("2026-12-18T12:00:00Z")))
        .update();
    jdbc.sql(
            """
            INSERT INTO discovery_ranking (as_of, candle_source, instrument_id, symbol, name,
                score_rank, score, patterns, factors, unavailable_factors)
            VALUES (:d, :s, :id, 'RADAR', 'Radar test', 1, :score, '["volume-expansion"]'::jsonb,
                '[]'::jsonb, '[]'::jsonb)
            """)
        .param("d", asOf)
        .param("s", provider.name())
        .param("id", instrumentId)
        .param("score", score)
        .update();
  }

  private void insertAccount(long id) {
    jdbc.sql(
            """
            INSERT INTO paper_account (id, name, screen, initial_capital, cash, max_positions,
                risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                slippage_bps, go_live_criteria, started_on, created_at, status)
            VALUES (:id, 'radar-' || :id, 'discovery-radar', 1000000, 1000000, 10, 0.01, 0.2,
                3, 120, false, 5, 'test only', '2020-01-01', now(), 'ACTIVE')
            ON CONFLICT (id) DO UPDATE SET status = 'ACTIVE', cash = 1000000
            """)
        .param("id", id)
        .update();
  }

  private long insertInstrument(String symbol, String tag) {
    long id =
        jdbc.sql(
                """
                INSERT INTO instrument (exchange, segment, trading_symbol, series, instrument_type,
                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
                VALUES ('NSE', 'EQ', :s, 'EQ', 'EQ', :s, :isin, 0.05, 1, '2020-01-02', '2020-01-02')
                RETURNING id
                """)
            .param("s", symbol)
            .param("isin", PaperLockedWritesIT.isin(tag))
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            UPDATE instrument SET last_seen_on = (
                SELECT max(last_seen_on) FROM instrument_live WHERE exchange = 'NSE')
            WHERE id = :id
            """)
        .param("id", id)
        .update();
    jdbc.sql(
            """
            INSERT INTO instrument_provider_key (provider, provider_key, instrument_id,
                first_seen_on, last_seen_on)
            VALUES (:p, :k, :id, '2020-01-02', '2020-01-02')
            """)
        .param("p", provider.name())
        .param("k", provider.name() + "|" + symbol)
        .param("id", id)
        .update();
    return id;
  }

  private CandleIngestionService ingestion(List<Candle> bars) {
    var feed =
        new MarketDataProvider() {
          @Override
          public String name() {
            return provider.name();
          }

          @Override
          public Set<Interval> supportedIntervals() {
            return EnumSet.of(Interval.DAY);
          }

          @Override
          public List<Candle> candles(
              String providerKey, Interval interval, LocalDate from, LocalDate to) {
            return bars;
          }
        };
    return new CandleIngestionService(
        feed,
        candleRepository,
        new CandleValidator(calendar, QualityRules.defaults()),
        Clock.fixed(Instant.parse("2025-04-15T00:00:00Z"), MarketZones.IST));
  }

  private static Instant ist(LocalDate date, int hour, int minute) {
    return date.atTime(LocalTime.of(hour, minute)).atZone(MarketZones.IST).toInstant();
  }

  private static Candle bar(LocalDate date, String o, String h, String l, String c, long v) {
    return Candle.daily(
        date, new BigDecimal(o), new BigDecimal(h), new BigDecimal(l), new BigDecimal(c), v);
  }

  /** Test wiring: the controlled clock and the synthetic provider (see the lifecycle test). */
  @TestConfiguration
  static class Wiring {
    @Bean
    @Primary
    Clock testClock() {
      return CLOCK;
    }

    @Primary
    @Bean(name = "candleProvider")
    PaperScopedLifecycleIT.SessionProvider candleProvider() {
      return SYNTHETIC;
    }
  }
}
