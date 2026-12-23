package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.backtest.CostModel;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.screener.ScreenerService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * OM-27 locked writes: every scoped mutation that takes the account lock re-checks the marker under
 * it. Each race holds the account row lock in one transaction, starts the write in another, and
 * commits a revocation while the write waits. The write must then be refused and change nothing.
 * The paper service runs on a fixed weekday clock so the session checks pass.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
      "auratrade.paper-test.enabled=true",
      "auratrade.paper-test.account-id=" + PaperLockedWritesIT.ACCOUNT,
      "auratrade.paper-test.from=2020-01-01",
      "auratrade.paper-test.to=2099-12-31"
    })
class PaperLockedWritesIT extends PostgresIntegrationTest {

  static final long ACCOUNT = 987654325L;

  /** Monday 21 December 2026, 10:00 IST: a trading session, inside the test window. */
  static final Instant SESSION = Instant.parse("2026-12-21T04:30:00Z");

  static final LocalDate DAY = LocalDate.of(2026, 12, 21);

  @Autowired PaperRepository repo;
  @Autowired PaperTestMarkers markers;
  @Autowired PaperScopeGuard guard;
  @Autowired CandleSeriesReader reader;
  @Autowired MarketDataProvider provider;
  @Autowired ScreenerService screener;
  @Autowired TradingCalendar calendar;
  @Autowired PlatformTransactionManager transactions;
  @Autowired JdbcClient jdbc;

  private PaperActivityJournal journal() {
    return journalAt(Clock.fixed(SESSION, java.time.ZoneOffset.UTC));
  }

  /**
   * The eligibility check reads only the account, the marker and the window; the feed and the job
   * history are not needed, so they are left out.
   */
  private PaperActivityJournal journalAt(Clock clock) {
    return new PaperActivityJournal(
        calendar,
        repo,
        null,
        null,
        jdbc,
        new com.auratrade.platform.audit.AuditLog(jdbc, clock),
        transactions,
        clock,
        guard);
  }

  @Test
  void theJournalReadsTheWindowUnderTheLockNotFromWhenItStarted() {
    // The clock is past the window's end by the time the write takes the lock.
    var late = Clock.fixed(Instant.parse("2100-01-01T00:00:00Z"), java.time.ZoneOffset.UTC);

    assertThat(journalAt(late).writable(ACCOUNT)).isFalse();
  }

  long instrument;

  @BeforeEach
  void setUp() {
    jdbc.sql(
            """
            INSERT INTO paper_account (id, name, screen, initial_capital, cash, max_positions,
                risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                slippage_bps, go_live_criteria, started_on, created_at, status)
            VALUES (:id, 'locked-writes', 'relative-strength-leaders', 1000000, 1000000, 10, 0.01,
                0.2, 3, 120, true, 5, 'test only', '2020-01-01', now(), 'ACTIVE')
            ON CONFLICT (id) DO NOTHING
            """)
        .param("id", ACCOUNT)
        .update();
    for (String sql :
        new String[] {
          "UPDATE paper_account SET status = 'ACTIVE' WHERE id = :id",
          "DELETE FROM paper_review WHERE account_id = :id",
          "DELETE FROM paper_order WHERE account_id = :id",
          "DELETE FROM paper_test_eligibility_revocation WHERE account_id = :id",
          "DELETE FROM paper_test_eligibility WHERE account_id = :id"
        }) {
      jdbc.sql(sql).param("id", ACCOUNT).update();
    }
    String tag = Long.toString(System.nanoTime() % 1_000_000_000L);
    instrument =
        jdbc.sql(
                """
                INSERT INTO instrument (exchange, segment, trading_symbol, series, instrument_type,
                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
                VALUES ('NSE', 'EQ', :s, 'EQ', 'EQ', :s, :isin, 0.05, 1, '2020-01-02', '2020-01-02')
                RETURNING id
                """)
            .param("s", "LW" + tag.substring(0, Math.min(6, tag.length())))
            .param("isin", isin(tag))
            .query(Long.class)
            .single();
    markers.grant(ACCOUNT, "owner", "locked-writes fixture");
  }

  @AfterEach
  void tearDown() {
    for (String sql :
        new String[] {
          "DELETE FROM paper_review WHERE account_id = :id",
          "DELETE FROM paper_order WHERE account_id = :id",
          "DELETE FROM paper_test_eligibility_revocation WHERE account_id = :id",
          "DELETE FROM paper_test_eligibility WHERE account_id = :id"
        }) {
      jdbc.sql(sql).param("id", ACCOUNT).update();
    }
  }

  private PaperTradingService service() {
    Clock clock = Clock.fixed(SESSION, java.time.ZoneOffset.UTC);
    return new PaperTradingService(
        repo,
        reader,
        provider,
        screener,
        calendar,
        new TransactionTemplate(transactions),
        jdbc,
        clock,
        CostModel.zerodhaDelivery(),
        new com.auratrade.platform.audit.AuditLog(jdbc, clock),
        com.auratrade.paperbroker.RadarEntries.NONE,
        guard);
  }

  private long order(String status, String side, String decidedBy) {
    return jdbc.sql(
            """
            INSERT INTO paper_order (account_id, instrument_id, symbol, side, quantity, reason,
                signal_date, fill_date, status, created_at, decided_at, decided_by)
            VALUES (:a, :i, 'LW', :side, 10, 'ENTRY', :signal, :fill, :status, now(),
                CASE WHEN :status = 'PROPOSED' THEN NULL ELSE now() END, :by)
            RETURNING id
            """)
        .param("a", ACCOUNT)
        .param("i", instrument)
        .param("side", side)
        .param("signal", DAY.minusDays(1))
        .param("fill", DAY)
        .param("status", status)
        .param("by", decidedBy)
        .query(Long.class)
        .single();
  }

  private long openReview() {
    return jdbc.sql(
            """
            INSERT INTO paper_review (account_id, instrument_id, symbol, kind, session_date,
                previous_close, open_price, gap, detail, status, created_at)
            VALUES (:a, :i, 'LW', 'POSSIBLE_CORPORATE_ACTION', :d, 100, 150, 0.5,
                'fixture', 'OPEN', now())
            RETURNING id
            """)
        .param("a", ACCOUNT)
        .param("i", instrument)
        .param("d", DAY)
        .query(Long.class)
        .single();
  }

  private String reviewStatus(long id) {
    return jdbc.sql("SELECT status FROM paper_review WHERE id = :id")
        .param("id", id)
        .query(String.class)
        .single();
  }

  private String orderStatus(long id) {
    return jdbc.sql("SELECT status FROM paper_order WHERE id = :id")
        .param("id", id)
        .query(String.class)
        .single();
  }

  /** Holds the account row lock, records a revocation, waits, then commits it. */
  private <T> T raceAgainstRevocation(Callable<T> write) throws Exception {
    var tx = new TransactionTemplate(transactions);
    var revocationWritten = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var pool = Executors.newFixedThreadPool(2);
    try {
      Future<?> revoker =
          pool.submit(() ->
              tx.executeWithoutResult(s -> {
                jdbc.sql("SELECT status FROM paper_account WHERE id = :id FOR UPDATE")
                    .param("id", ACCOUNT)
                    .query(String.class)
                    .single();
                jdbc.sql(
                        "INSERT INTO paper_test_eligibility_revocation"
                            + " (account_id, revoked_by, note) VALUES (:id, 'owner', 'race')")
                    .param("id", ACCOUNT)
                    .update();
                revocationWritten.countDown();
                awaitQuietly(release);
              }));
      assertThat(revocationWritten.await(10, TimeUnit.SECONDS)).isTrue();
      Future<T> writer = pool.submit(write);
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
      while (waitingOnAccountLock() == 0 && System.nanoTime() < deadline) {
        Thread.sleep(25);
      }
      assertThat(waitingOnAccountLock()).as("the write must wait on the account lock").isPositive();
      release.countDown();
      revoker.get(10, TimeUnit.SECONDS);
      return writer.get(10, TimeUnit.SECONDS);
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
  }

  /** The race outcome for a write that must be refused after the revocation commits. */
  private void assertRefusedBehindRevocation(Callable<?> write) throws Exception {
    Throwable thrown = catchThrowable(() -> raceAgainstRevocation(write));
    assertThat(thrown).isInstanceOf(ExecutionException.class);
    assertThat(thrown.getCause())
        .isInstanceOf(PaperScopeGuard.PaperScopeRefusedException.class)
        .hasMessageContaining("no paper-test eligibility marker");
  }

  private long waitingOnAccountLock() {
    return jdbc.sql(
            """
            SELECT count(*) FROM pg_stat_activity
            WHERE datname = current_database() AND wait_event_type = 'Lock'
              AND query LIKE '%from paper_account where id%for update%'
            """)
        .query(Long.class)
        .single();
  }

  private static void awaitQuietly(CountDownLatch latch) {
    try {
      latch.await(15, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  // ---- fill: an approved buy that would fill at the open

  @Test
  void aFillBehindARevocationIsRefusedAndBooksNothing() throws Exception {
    long buy = order("APPROVED", "BUY", "owner");
    var open =
        Candle.daily(
            DAY,
            new BigDecimal("100"),
            new BigDecimal("101"),
            new BigDecimal("99"),
            new BigDecimal("100"),
            1000L);

    assertRefusedBehindRevocation(() -> service().fillDuringSession(buy, DAY, open, null));
    assertThat(orderStatus(buy)).isEqualTo("APPROVED");
  }

  // ---- exit: a strategy exit for a held position

  @Test
  void aStrategyExitBehindARevocationIsRefusedAndBooksNothing() throws Exception {
    long entry = order("FILLED", "BUY", "owner");
    var open =
        Candle.daily(
            DAY,
            new BigDecimal("100"),
            new BigDecimal("101"),
            new BigDecimal("99"),
            new BigDecimal("100"),
            1000L);

    assertRefusedBehindRevocation(() -> {
      service().fillStrategyExits(entry, DAY, "upstox", open, null);
      return null;
    });
    assertThat(orderStatus(entry)).isEqualTo("FILLED");
  }

  // ---- review: an open corporate-action review being reconciled

  @Test
  void aReviewResolutionBehindARevocationIsRefusedAndTheReviewStaysOpen() throws Exception {
    long review = openReview();

    assertRefusedBehindRevocation(
        () -> service().resolveReview(review, "NO_CORPORATE_ACTION", null, "owner", "race"));
    assertThat(reviewStatus(review)).isEqualTo("OPEN");
  }

  // ---- journal: the activity writer's locked eligibility read

  @Test
  void theActivityJournalWritesNothingForAnAccountRevokedBehindItsLock() throws Exception {
    Boolean writable = raceAgainstRevocation(() -> journal().writable(ACCOUNT));

    assertThat(writable).isFalse();
  }

  @Test
  void theActivityJournalWritesForAnEligibleAccountInsideTheWindow() {
    assertThat(journal().writable(ACCOUNT)).isTrue();
  }

  /** A 10-digit ISIN with a valid check digit, from the tag. */
  static String isin(String tag) {
    String body = "IN" + String.format("%09d", Long.parseLong(tag) % 1_000_000_000L);
    StringBuilder digits = new StringBuilder();
    for (char c : body.toCharArray()) {
      digits.append(Character.isLetter(c) ? Integer.toString(c - 'A' + 10) : String.valueOf(c));
    }
    int sum = 0;
    boolean doubled = true;
    for (int i = digits.length() - 1; i >= 0; i--) {
      int n = digits.charAt(i) - '0';
      if (doubled) {
        n *= 2;
        if (n > 9) {
          n -= 9;
        }
      }
      sum += n;
      doubled = !doubled;
    }
    return body + ((10 - sum % 10) % 10);
  }
}
