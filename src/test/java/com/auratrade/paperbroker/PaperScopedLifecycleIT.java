package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleIngestionService;
import com.auratrade.marketdata.CandleRepository;
import com.auratrade.marketdata.CandleValidator;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.QualityRules;
import com.auratrade.marketdata.SessionBarProvider;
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
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * OM-27 slice 2 of the full scope: the scoped account's proposal is approved by the owner, filled
 * by the fill worker in session, and journaled, with the other account untouched.
 *
 * <p>The clock is controlled (the job, the decision and the fill each run at a stated IST time),
 * and the session bars come from a synthetic provider registered under the live provider's name, so
 * nothing reaches a real provider. The fill worker's schedule is set far in the future so the test
 * drives it directly.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
      "auratrade.jobs.enabled=true",
      "auratrade.jobs.allowlist=paper-trading-test",
      "auratrade.paper-test.enabled=true",
      "auratrade.paper-test.account-id=" + PaperScopedLifecycleIT.SCOPED,
      "auratrade.paper-test.starts-at=2024-01-01T00:00:00+05:30",
      "auratrade.paper-test.ends-at=2026-12-31T23:59:59+05:30",
      "auratrade.jobs.paper-trading.live-delay-ms=3600000",
      "auratrade.jobs.paper-trading.activity-delay-ms=3600000",
      "spring.main.allow-bean-definition-overriding=true"
    })
class PaperScopedLifecycleIT extends PostgresIntegrationTest {

  static final long SCOPED = 987654351L;
  static final long OTHER = 987654352L;
  private static final BigDecimal CASH = new BigDecimal("1000000");
  private static final MutableClock CLOCK = new MutableClock(Instant.parse("2025-01-01T00:00:00Z"));
  private static final SessionProvider SYNTHETIC = new SessionProvider();

  @Autowired JobRunner jobRunner;
  @Autowired PaperTradingJob paperJob;
  @Autowired PaperRepository repo;
  @Autowired PaperTradingService paper;
  @Autowired PaperSessionFills fills;
  @Autowired PaperActivityJournal journal;
  @Autowired TradingCalendar calendar;
  @Autowired CandleRepository candleRepository;
  @Autowired MarketDataProvider provider;
  @Autowired JdbcClient jdbc;

  private LocalDate
      fillDate; // the session after the breakout: decided before the open, filled in it
  private LocalDate breakout; // the session the end-of-day run ends on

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

    String tag = Long.toString(System.nanoTime() % 1_000_000_000L);
    String symbol = "LC" + tag.substring(0, Math.min(6, tag.length()));
    insertInstrument(symbol, tag);
    List<LocalDate> days =
        calendar.tradingDaysBetween(LocalDate.parse("2024-01-01"), LocalDate.parse("2025-03-31"));
    int start = days.size() - 257;
    List<Candle> bars = new ArrayList<>();
    for (int i = start; i < start + 252; i++) {
      bars.add(bar(days.get(i), "100", "101", "99", "100", 200_000));
    }
    breakout = days.get(start + 252);
    fillDate = days.get(start + 253);
    bars.add(bar(breakout, "104", "106", "103", "105", 600_000)); // breakout on 3x volume
    bars.add(bar(fillDate, "105", "107", "104", "106", 300_000));
    var result = ingestion(bars).ingest(symbol, Interval.DAY, days.get(start), fillDate);
    assertThat(result.hasErrors()).isFalse();
    assertThat(result.stored()).isEqualTo(bars.size());

    // The synthetic session bar the fill worker reads: the fill date's opening bar.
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
    repo.grantPaperTest(SCOPED, "integration-test", "OM-27 slice 2 lifecycle");
  }

  @Test
  void theScopedProposalIsApprovedFilledAndJournaledWhileTheOtherAccountStaysUntouched() {
    // 1. The scoped job at 08:30 IST on the fill date: a proposal for the breakout (decided before
    // 09:15).
    CLOCK.set(ist(fillDate, 8, 30));
    assertThat(jobRunner.run(paperJob, JobRunRepository.Trigger.MANUAL))
        .isEqualTo(JobRunner.Result.RAN);
    var proposals = repo.orders(SCOPED, "PROPOSED", 50);
    assertThat(proposals).as("the scoped account has a proposal").isNotEmpty();
    long orderId = proposals.get(0).id();

    // 2. The owner approves at 08:31 IST, before the open.
    CLOCK.set(ist(fillDate, 8, 31));
    paper.decide(orderId, true, "owner", "approved in the lifecycle test");
    assertThat(statusOf(orderId)).isEqualTo("APPROVED");

    // 3. The fill worker runs in session at 10:00 IST and fills the approved order at the open.
    CLOCK.set(ist(fillDate, 10, 0));
    fills.fillApproved();
    assertThat(statusOf(orderId)).as("filled at the session's open").isEqualTo("FILLED");
    assertThat(repo.positions(SCOPED)).as("the scoped account now holds the position").isNotEmpty();

    // 4. The journal observes at 10:05 IST and writes state for the scoped account only.
    CLOCK.set(ist(fillDate, 10, 5));
    journal.observe();
    assertThat(runtimeRows(SCOPED)).as("the scoped account is journaled").isPositive();
    assertThat(runtimeRows(OTHER)).as("the other account is never journaled").isZero();

    // 5. A direct service call for the other account is refused by the scope.
    assertThatThrownBy(() -> paper.process(OTHER, fillDate))
        .isInstanceOf(PaperScopeGuard.PaperScopeRefusedException.class);

    // 6. Control account: no orders, no positions, cash unchanged.
    assertThat(count("paper_order", OTHER)).as("control: orders").isZero();
    assertThat(count("paper_position", OTHER)).as("control: positions").isZero();
    assertThat(
            jdbc.sql("SELECT cash FROM paper_account WHERE id = :id")
                .param("id", OTHER)
                .query(BigDecimal.class)
                .single())
        .as("control: cash")
        .isEqualByComparingTo(CASH);
  }

  private String statusOf(long orderId) {
    return jdbc.sql("SELECT status FROM paper_order WHERE id = :id")
        .param("id", orderId)
        .query(String.class)
        .single();
  }

  private long runtimeRows(long accountId) {
    return jdbc.sql("SELECT count(*) FROM paper_activity_runtime_state WHERE account_id = :id")
        .param("id", accountId)
        .query(Long.class)
        .single();
  }

  private long count(String table, long accountId) {
    return jdbc.sql("SELECT count(*) FROM " + table + " WHERE account_id = :id")
        .param("id", accountId)
        .query(Long.class)
        .single();
  }

  private void insertAccount(long id) {
    jdbc.sql(
            """
            INSERT INTO paper_account (id, name, screen, initial_capital, cash, max_positions,
                risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                slippage_bps, go_live_criteria, started_on, created_at, status)
            VALUES (:id, 'lifecycle-' || :id, '52w-high-breakout', 1000000, 1000000, 10, 0.01, 0.2,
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

  /** Ingestion through the real service, from a feed that serves the given bars only. */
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

  /** Test wiring: the controlled clock and the synthetic provider replace the application's. */
  @TestConfiguration
  static class Wiring {
    @Bean
    @Primary
    Clock testClock() {
      return CLOCK;
    }

    @Primary
    @Bean(name = "candleProvider")
    SessionProvider candleProvider() {
      return SYNTHETIC;
    }
  }

  /** A clock the test sets; the application reads it wherever it asks for the time. */
  static final class MutableClock extends Clock {
    private volatile Instant now;

    MutableClock(Instant now) {
      this.now = now;
    }

    void set(Instant instant) {
      this.now = instant;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  /**
   * The synthetic market-data provider: it serves session bars the test registers, under the live
   * provider's name, and never contacts a real source.
   */
  static final class SessionProvider implements MarketDataProvider, SessionBarProvider {
    final Map<String, Candle> sessionBars = new ConcurrentHashMap<>();

    /** Keys per call; tests that need several batches lower it. */
    volatile int batchSize = 500;

    /** The key count of each call, in order: what the worker actually requested. */
    final List<Integer> callSizes = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** Runs before each call's reply is returned (a test may change the scope here). */
    volatile Runnable beforeEachCall = () -> {};

    @Override
    public String name() {
      return "UPSTOX";
    }

    @Override
    public Set<Interval> supportedIntervals() {
      return EnumSet.of(Interval.DAY);
    }

    @Override
    public List<Candle> candles(
        String providerKey, Interval interval, LocalDate from, LocalDate to) {
      return List.of();
    }

    @Override
    public int maxKeysPerCall() {
      return batchSize;
    }

    @Override
    public Map<String, Candle> latestSessionBars(List<String> providerKeys) {
      callSizes.add(providerKeys.size());
      beforeEachCall.run();
      Map<String, Candle> out = new java.util.HashMap<>();
      for (String key : providerKeys) {
        Candle bar = sessionBars.get(key);
        if (bar != null) {
          out.put(key, bar);
        }
      }
      return out;
    }
  }
}
