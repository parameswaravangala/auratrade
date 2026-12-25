package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleIngestionService;
import com.auratrade.marketdata.CandleRepository;
import com.auratrade.marketdata.CandleValidator;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.LiveMarketTick;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * OM-27 slice 4 of the full scope: the live-observation path. A synthetic tick (no stream, no
 * provider contact) fills the scoped account's approved limit BUY in session; a tick outside the
 * session fills nothing; the other account is untouched. The live stream is off in this context.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
      "auratrade.jobs.enabled=true",
      "auratrade.jobs.allowlist=paper-trading-test",
      "auratrade.paper-test.enabled=true",
      "auratrade.paper-test.account-id=" + PaperScopedLiveTickIT.SCOPED,
      "auratrade.paper-test.starts-at=2025-03-24T00:00:00+05:30",
      "auratrade.paper-test.ends-at=2025-03-26T23:59:59+05:30",
      "auratrade.jobs.paper-trading.live-delay-ms=3600000",
      "auratrade.jobs.paper-trading.activity-delay-ms=3600000",
      "auratrade.marketdata.upstox.stream.enabled=false",
      "spring.main.allow-bean-definition-overriding=true"
    })
class PaperScopedLiveTickIT extends PostgresIntegrationTest {

  static final long SCOPED = 987654371L;
  static final long OTHER = 987654372L;
  private static final BigDecimal CASH = new BigDecimal("1000000");
  private static final PaperScopedLifecycleIT.MutableClock CLOCK =
      new PaperScopedLifecycleIT.MutableClock(Instant.parse("2025-03-24T00:00:00Z"));
  private static final PaperScopedLifecycleIT.SessionProvider SYNTHETIC =
      new PaperScopedLifecycleIT.SessionProvider();

  @Autowired JobRunner jobRunner;
  @Autowired PaperTradingJob paperJob;
  @Autowired PaperRepository repo;
  @Autowired PaperTradingService paper;
  @Autowired PaperSessionFills fills;
  @Autowired CandleRepository candleRepository;
  @Autowired TradingCalendar calendar;
  @Autowired MarketDataProvider provider;
  @Autowired JdbcClient jdbc;

  private LocalDate fillDate;
  private long instrumentId;
  private String providerKey;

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
    fills
        .resetSessionState(); // the worker keeps session state across tests (openings, retry times)

    String tag = Long.toString(System.nanoTime() % 1_000_000_000L);
    String symbol = "LT" + tag.substring(0, Math.min(6, tag.length()));
    instrumentId = insertInstrument(symbol, tag);
    providerKey = provider.name() + "|" + symbol;
    List<LocalDate> days =
        calendar.tradingDaysBetween(LocalDate.parse("2024-01-01"), LocalDate.parse("2025-03-31"));
    int start = days.size() - 257;
    List<Candle> bars = new ArrayList<>();
    for (int i = start; i < start + 252; i++) {
      bars.add(bar(days.get(i), "100", "101", "99", "100", 200_000));
    }
    LocalDate breakout = days.get(start + 252);
    fillDate = days.get(start + 253);
    bars.add(bar(breakout, "104", "106", "103", "105", 600_000));
    bars.add(bar(fillDate, "105", "107", "104", "106", 300_000));
    var result =
        ingestion(bars).ingest(symbol, Interval.DAY, days.get(start), days.get(start + 253));
    assertThat(result.hasErrors()).isFalse();
    SYNTHETIC.sessionBars.put(providerKey, bars.get(bars.size() - 1));
    jdbc.sql(
            """
            INSERT INTO job_run (job_name, trigger_type, window_from, window_to, status, items_ok,
                items_failed, started_at, finished_at)
            VALUES ('eod-candles', 'SCHEDULE', :from, :to, 'SUCCEEDED', 1, 0, :now, :now)
            """)
        .param("from", days.get(start))
        .param("to", breakout)
        .param("now", Timestamp.from(ist(breakout, 19, 30)))
        .update();
    repo.grantPaperTest(SCOPED, "integration-test", "OM-27 slice 4 live tick");
  }

  @Test
  void aFreshInSessionTickFillsTheApprovedLimitBuyAndTheOtherAccountIsUntouched() {
    CLOCK.set(ist(fillDate, 8, 30));
    runPaperJob();
    long orderId = proposedOrderId();

    // Approve with a limit: the worst acceptable fill (a session limit needs a live trade).
    CLOCK.set(ist(fillDate, 8, 31));
    paper.decide(
        orderId,
        true,
        "owner",
        "limit approval in the live tick test",
        null,
        new BigDecimal("106"));
    assertThat(statusOf(orderId)).isEqualTo("APPROVED");

    // A fresh tick at 10:00 IST, below the limit, for the scoped share.
    CLOCK.set(ist(fillDate, 10, 0));
    fills.fillApproved(); // registers the approved limit orders for live ticks
    fills.onTick(tick(ist(fillDate, 10, 0), 105.5));
    fills.fillApproved(); // a tick records a trigger; the next fill pass books the fill
    assertThat(statusOf(orderId)).as("filled by the live tick, in session").isEqualTo("FILLED");

    assertThat(
            jdbc.sql("SELECT count(*) FROM paper_order WHERE account_id = :id")
                .param("id", OTHER)
                .query(Long.class)
                .single())
        .as("control: no orders")
        .isZero();
    assertThat(
            jdbc.sql("SELECT cash FROM paper_account WHERE id = :id")
                .param("id", OTHER)
                .query(BigDecimal.class)
                .single())
        .as("control: cash unchanged")
        .isEqualByComparingTo(CASH);
  }

  /**
   * OM-27 review: a tick captured under the share's old key must not fill the order once the key is
   * replaced. The tick is still fresh when the refetch runs at 10:00:15, so only the key check can
   * refuse it. A tick under the current key then fills the order (positive control).
   */
  @ParameterizedTest
  @ValueSource(ints = {0, 1})
  void oldKeyCannotSuppressACurrentTickAfterRemapping(int delaySeconds) {
    CLOCK.set(ist(fillDate, 8, 30));
    runPaperJob();
    long orderId = proposedOrderId();
    CLOCK.set(ist(fillDate, 8, 31));
    paper.decide(
        orderId, true, "owner", "limit approval for the remap test", null, new BigDecimal("106"));
    assertThat(statusOf(orderId)).isEqualTo("APPROVED");

    Instant t0 = ist(fillDate, 10, 0);
    CLOCK.set(t0);
    fills.fillApproved(); // reads the opening under the old key; the next refetch is at 10:00:15
    CLOCK.set(t0.plusSeconds(14));
    fills.onTick(tick(t0.plusSeconds(14), 105.5)); // captured under the old key, below the limit

    String newKey = provider.name() + "|REMAPPED-" + System.nanoTime();
    SYNTHETIC.sessionBars.put(newKey, SYNTHETIC.sessionBars.get(providerKey));
    try {
      jdbc.sql(
              "UPDATE instrument_provider_key SET provider_key = :k"
                  + " WHERE instrument_id = :id AND provider = :p")
          .param("k", newKey)
          .param("id", instrumentId)
          .param("p", provider.name())
          .update();

      CLOCK.set(t0.plusSeconds(15));
      fills.fillApproved(); // refetches under the new key; the old-key tick is still fresh
      assertThat(statusOf(orderId))
          .as("a tick read under the old key does not fill the order under the new one")
          .isEqualTo("APPROVED");

      Instant now = t0.plusSeconds(15);
      fills.onTick(tick(now, 105.5)); // stale key, equal or newer event time
      fills.fillApproved();
      assertThat(statusOf(orderId)).isEqualTo("APPROVED");
      assertUnchangedLedger();

      Instant event = now.minusSeconds(delaySeconds);
      fills.onTick(new LiveMarketTick(instrumentId, newKey, event, event, now, 105.5, 1_000L));
      CLOCK.set(t0.plusSeconds(16));
      fills.fillApproved();
      assertSingleOpeningFill(orderId);
    } finally {
      // The share's key is restored for the other tests in this class.
      jdbc.sql(
              "UPDATE instrument_provider_key SET provider_key = :k"
                  + " WHERE instrument_id = :id AND provider = :p")
          .param("k", providerKey)
          .param("id", instrumentId)
          .param("p", provider.name())
          .update();
    }
  }

  @Test
  void aDuplicateEventCannotTurnAMissedLimitIntoAFill() {
    CLOCK.set(ist(fillDate, 8, 30));
    runPaperJob();
    long orderId = proposedOrderId();
    CLOCK.set(ist(fillDate, 8, 31));
    paper.decide(orderId, true, "owner", "duplicate tick", null, new BigDecimal("106"));
    Instant now = ist(fillDate, 10, 0);
    CLOCK.set(now);
    fills.fillApproved();
    fills.onTick(tick(now, 107));
    fills.onTick(tick(now, 105.5));
    fills.fillApproved();
    assertThat(statusOf(orderId)).isEqualTo("APPROVED");
    assertUnchangedLedger();
    CLOCK.set(now.plusSeconds(1));
    fills.onTick(tick(now.plusSeconds(1), 105.5));
    fills.fillApproved();
    assertSingleOpeningFill(orderId);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void endOfDayOpeningFillRequiresCurrentMapping(boolean removeMapping) {
    CLOCK.set(ist(fillDate, 8, 30));
    runPaperJob();
    long orderId = proposedOrderId();
    CLOCK.set(ist(fillDate, 8, 31));
    paper.decide(orderId, true, "owner", "pre-open approval without a session limit");
    assertThat(statusOf(orderId)).isEqualTo("APPROVED");

    if (removeMapping) {
      assertThat(
              jdbc.sql("DELETE FROM instrument_provider_key WHERE instrument_id = :id")
                  .param("id", instrumentId)
                  .update())
          .isPositive();
    }
    jdbc.sql(
            """
            INSERT INTO job_run (job_name, trigger_type, window_from, window_to, status, items_ok,
                items_failed, started_at, finished_at)
            VALUES ('eod-candles', 'SCHEDULE', :from, :to, 'SUCCEEDED', 1, 0, :at, :at)
            """)
        .param("from", fillDate)
        .param("to", fillDate)
        .param("at", Timestamp.from(ist(fillDate, 19, 30)))
        .update();
    CLOCK.set(ist(fillDate, 20, 15));
    runPaperJob();
    assertThat(
            jdbc.sql(
                    "SELECT count(*) FROM paper_equity WHERE account_id = :id AND session_date = :d")
                .param("id", SCOPED)
                .param("d", fillDate)
                .query(Long.class)
                .single())
        .isOne();
    if (!removeMapping) {
      assertSingleOpeningFill(orderId);
      return;
    }
    assertThat(statusOf(orderId)).isEqualTo("UNFILLED");
    assertThat(
            jdbc.sql("SELECT status_note FROM paper_order WHERE id = :id")
                .param("id", orderId)
                .query(String.class)
                .single())
        .isEqualTo("no current provider mapping for this share");
    assertUnchangedLedger();
  }

  /**
   * The application's startup catch-up may be running this job for a moment when the first test
   * starts; a LOCKED result is retried, never taken as a pass.
   */
  private void runPaperJob() {
    JobRunner.Result result = jobRunner.run(paperJob, JobRunRepository.Trigger.MANUAL);
    for (int attempt = 0; attempt < 40 && result == JobRunner.Result.LOCKED; attempt++) {
      try {
        Thread.sleep(250);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        break;
      }
      result = jobRunner.run(paperJob, JobRunRepository.Trigger.MANUAL);
    }
    assertThat(result).isEqualTo(JobRunner.Result.RAN);
  }

  private long proposedOrderId() {
    return repo.orders(SCOPED, "PROPOSED", 50).stream()
        .filter(order -> order.instrumentId() == instrumentId)
        .findFirst()
        .orElseThrow()
        .id();
  }

  private void assertSingleOpeningFill(long orderId) {
    assertThat(statusOf(orderId)).isEqualTo("FILLED");
    assertThat(repo.orders(SCOPED, "FILLED", 50)).hasSize(1);
    assertThat(repo.positions(SCOPED)).hasSize(1);
    assertThat(trades()).as("a buy opens a position without a closed trade").isZero();
  }

  private long trades() {
    return jdbc.sql("SELECT count(*) FROM paper_trade WHERE account_id = :id")
        .param("id", SCOPED)
        .query(Long.class)
        .single();
  }

  private void assertUnchangedLedger() {
    assertThat(trades()).isZero();
    assertThat(
            jdbc.sql("SELECT count(*) FROM paper_position WHERE account_id = :id")
                .param("id", SCOPED)
                .query(Long.class)
                .single())
        .as("no position opened")
        .isZero();
    assertThat(
            jdbc.sql("SELECT cash FROM paper_account WHERE id = :id")
                .param("id", SCOPED)
                .query(BigDecimal.class)
                .single())
        .as("cash unchanged")
        .isEqualByComparingTo(CASH);
  }

  @Test
  void aTickOutsideTheSessionFillsNothing() {
    CLOCK.set(ist(fillDate, 8, 30));
    runPaperJob();
    long orderId = proposedOrderId();
    CLOCK.set(ist(fillDate, 8, 31));
    paper.decide(
        orderId, true, "owner", "limit approval, after-hours tick", null, new BigDecimal("106"));

    // 16:00 IST: after the session closes; the tick is not admitted.
    CLOCK.set(ist(fillDate, 16, 0));
    fills.onTick(tick(ist(fillDate, 16, 0), 105.5));
    assertThat(statusOf(orderId)).as("no fill outside the session").isEqualTo("APPROVED");
  }

  private LiveMarketTick tick(Instant at, double price) {
    return new LiveMarketTick(instrumentId, providerKey, at, at, at, price, 1_000L);
  }

  private String statusOf(long orderId) {
    return jdbc.sql("SELECT status FROM paper_order WHERE id = :id")
        .param("id", orderId)
        .query(String.class)
        .single();
  }

  private void insertAccount(long id) {
    jdbc.sql(
            """
            INSERT INTO paper_account (id, name, screen, initial_capital, cash, max_positions,
                risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                slippage_bps, go_live_criteria, started_on, created_at, status)
            VALUES (:id, 'live-' || :id, '52w-high-breakout', 1000000, 1000000, 10, 0.01, 0.2,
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
