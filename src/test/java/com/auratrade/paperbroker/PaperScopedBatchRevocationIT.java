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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * OM-27 full scope, revoke-aware provider batches in the integrated run: two approved opening buys
 * are filled in two provider batches (one key per call). A control run with no revocation fills
 * both. A revocation committed during the first batch's reply stops the next batch from being
 * requested and books neither fill.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
      "auratrade.jobs.enabled=true",
      "auratrade.jobs.allowlist=paper-trading-test",
      "auratrade.paper-test.enabled=true",
      "auratrade.paper-test.account-id=" + PaperScopedBatchRevocationIT.SCOPED,
      "auratrade.paper-test.starts-at=2024-01-01T00:00:00+05:30",
      "auratrade.paper-test.ends-at=2026-12-31T23:59:59+05:30",
      "auratrade.jobs.paper-trading.live-delay-ms=3600000",
      "auratrade.jobs.paper-trading.activity-delay-ms=3600000",
      "spring.main.allow-bean-definition-overriding=true"
    })
class PaperScopedBatchRevocationIT extends PostgresIntegrationTest {

  static final long SCOPED = 987654391L;
  static final long OTHER = 987654392L;
  private static final PaperScopedLifecycleIT.MutableClock CLOCK =
      new PaperScopedLifecycleIT.MutableClock(Instant.parse("2025-01-01T00:00:00Z"));
  private static final PaperScopedLifecycleIT.SessionProvider SYNTHETIC =
      new PaperScopedLifecycleIT.SessionProvider();

  @Autowired JobRunner jobRunner;
  @Autowired PaperTradingJob paperJob;
  @Autowired PaperRepository repo;
  @Autowired PaperTradingService paper;
  @Autowired PaperSessionFills fills;
  @Autowired PaperTestMarkers markers;
  @Autowired CandleRepository candleRepository;
  @Autowired TradingCalendar calendar;
  @Autowired MarketDataProvider provider;
  @Autowired JdbcClient jdbc;

  private LocalDate fillDate;
  private LocalDate breakout;

  /** This test's two instruments: the screen also proposes other classes' leftover breakouts. */
  private final List<Long> ours = new ArrayList<>();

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
          "DELETE FROM paper_order WHERE account_id IN (:a, :b)"
        }) {
      jdbc.sql(sql).param("a", SCOPED).param("b", OTHER).update();
    }
    insertAccount(SCOPED);
    insertAccount(OTHER);
    jdbc.sql("DELETE FROM job_run WHERE job_name = :job").param("job", "eod-candles").update();
    jdbc.sql("update job_lock set locked_until = timestamptz '2000-01-01 00:00:00+00'").update();
    SYNTHETIC.sessionBars.clear();
    SYNTHETIC.callSizes.clear();
    ours.clear();
    SYNTHETIC.batchSize = 1;
    SYNTHETIC.beforeEachCall = () -> {};

    String tag = Long.toString(System.nanoTime() % 1_000_000_000L);
    List<LocalDate> days =
        calendar.tradingDaysBetween(LocalDate.parse("2024-01-01"), LocalDate.parse("2025-03-31"));
    int start = days.size() - 257;
    breakout = days.get(start + 252);
    fillDate = days.get(start + 253);
    for (String letter : List.of("A", "B")) {
      String symbol = "BT" + letter + tag.substring(0, Math.min(5, tag.length()));
      String num = letter.equals("A") ? tag : String.valueOf(Long.parseLong(tag) + 1);
      insertInstrument(symbol, num);
      ours.add(
          jdbc.sql("SELECT id FROM instrument WHERE isin = :i")
              .param("i", PaperLockedWritesIT.isin(num))
              .query(Long.class)
              .single());
      List<Candle> bars = new ArrayList<>();
      for (int i = start; i < start + 252; i++) {
        bars.add(bar(days.get(i), "100", "101", "99", "100", 200_000));
      }
      bars.add(bar(breakout, "104", "106", "103", "105", 600_000));
      bars.add(bar(fillDate, "105", "107", "104", "106", 300_000));
      var result =
          ingestion(bars).ingest(symbol, Interval.DAY, days.get(start), days.get(start + 253));
      assertThat(result.hasErrors()).isFalse();
      SYNTHETIC.sessionBars.put(provider.name() + "|" + symbol, bars.get(bars.size() - 1));
    }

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
    jdbc.sql("UPDATE paper_account SET started_on = :d WHERE id = :id")
        .param("d", breakout)
        .param("id", SCOPED)
        .update();
    repo.grantPaperTest(SCOPED, "integration-test", "OM-27 batch revocation");
    // The worker keeps session openings in memory for its current date. One pass on the breakout
    // day moves it to that date, so the fill-day pass starts with an empty cache, as it does in
    // production after a day change; without this, the second test would reuse the first's bars.
    CLOCK.set(ist(breakout, 10, 0));
    fills.fillApproved();
  }

  /** Proposes at 08:30 and approves both proposals at 08:31, before the open. */
  private void proposeAndApproveBoth() {
    CLOCK.set(ist(fillDate, 8, 30));
    // The application's startup catch-up may hold this job's lease for a moment after setup has
    // expired it; a LOCKED result is retried, never taken as a pass.
    JobRunner.Result result = JobRunner.Result.LOCKED;
    for (int attempt = 0; attempt < 40 && result == JobRunner.Result.LOCKED; attempt++) {
      result = jobRunner.run(paperJob, JobRunRepository.Trigger.MANUAL);
      if (result == JobRunner.Result.LOCKED) {
        try {
          Thread.sleep(250);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          break;
        }
      }
    }
    assertThat(result).isEqualTo(JobRunner.Result.RAN);
    var proposals =
        repo.orders(SCOPED, "PROPOSED", 50).stream()
            .filter(o -> ours.contains(o.instrumentId()))
            .toList();
    assertThat(proposals).as("two breakout proposals").hasSize(2);
    CLOCK.set(ist(fillDate, 8, 31));
    for (var o : proposals) {
      paper.decide(o.id(), true, "owner", "batch test approval");
    }
  }

  /**
   * The screen ranks every breakout with bars in the database, so leftover bars from this test
   * would crowd other classes' breakouts out of their shortlists. Remove them after each test.
   */
  @AfterEach
  void removeTheBarsThisTestLoaded() {
    for (long id : ours) {
      jdbc.sql("DELETE FROM candle WHERE instrument_id = :id").param("id", id).update();
    }
  }

  @Test
  void aControlRunWithNoRevocationFillsBothInTwoBatches() {
    proposeAndApproveBoth();

    CLOCK.set(ist(fillDate, 10, 0));
    fills.fillApproved();

    assertThat(SYNTHETIC.callSizes).as("one key per call: two batches").containsExactly(1, 1);
    assertThat(repo.orders(SCOPED, "FILLED", 50)).as("both filled").hasSize(2);
  }

  @Test
  void aRevocationDuringTheFirstBatchStopsTheNextBatchAndBooksNeitherFill() {
    proposeAndApproveBoth();
    boolean[] fired = {false};
    SYNTHETIC.beforeEachCall =
        () -> {
          if (!fired[0]) {
            fired[0] = true;
            markers.revoke(SCOPED, "owner", "OM-27 revoked during the first batch");
          }
        };

    CLOCK.set(ist(fillDate, 10, 0));
    fills.fillApproved();

    assertThat(SYNTHETIC.callSizes).as("the second batch is never requested").hasSize(1);
    assertThat(repo.orders(SCOPED, "FILLED", 50)).as("no fill booked").isEmpty();
    assertThat(repo.orders(SCOPED, "APPROVED", 50)).as("both stay approved").hasSize(2);
  }

  private void insertAccount(long id) {
    jdbc.sql(
            """
            INSERT INTO paper_account (id, name, screen, initial_capital, cash, max_positions,
                risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                slippage_bps, go_live_criteria, started_on, created_at, status)
            VALUES (:id, 'batch-' || :id, '52w-high-breakout', 1000000, 1000000, 10, 0.01, 0.2,
                3, 120, false, 5, 'test only', '2020-01-01', now(), 'ACTIVE')
            ON CONFLICT (id) DO UPDATE SET status = 'ACTIVE', cash = 1000000
            """)
        .param("id", id)
        .update();
  }

  private void insertInstrument(String symbol, String tag) {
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
