package com.auratrade.platform.autonomy;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.platform.audit.AuditLog;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Concurrent behaviour of the autonomy fences (OM-27 queue item Q-007 acceptance). Uses real
 * PostgreSQL row locks on {@code autonomy_master} and {@code paper_account}; data is synthetic.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class AutonomyRaceIT extends PostgresIntegrationTest {

  private static final Instant NOW = Instant.parse("2026-12-03T15:00:00Z");

  @Autowired JdbcClient jdbc;
  @Autowired PlatformTransactionManager transactions;

  private AutonomySwitches switches;
  private TransactionTemplate tx;
  private ExecutorService pool;

  @BeforeEach
  void setUp() {
    jdbc.sql(
            "truncate autonomy_switch_event, paper_account_autonomy, paper_account restart identity cascade")
        .update();
    jdbc.sql("update autonomy_master set enabled = true, changed_by = 'test', changed_at = now()")
        .update();
    Clock clock = Clock.fixed(NOW, java.time.ZoneOffset.UTC);
    tx = new TransactionTemplate(transactions);
    switches = new AutonomySwitches(jdbc, tx, clock, event -> {}, new AuditLog(jdbc, clock));
    pool = Executors.newFixedThreadPool(4);
  }

  @AfterEach
  void tearDown() {
    pool.shutdownNow();
  }

  /**
   * A decision that holds the shared master fence blocks the platform switch-off until it commits.
   * The decision sees the switch as on, and the switch-off then turns the account off.
   */
  @Test
  void platformSwitchOffWaitsForADecisionHoldingTheMasterFence() throws Exception {
    long account = account("race-1");
    switches.setAccount(account, true, "owner", "start");
    assertThat(switches.isAutonomous(account)).isTrue();

    CountDownLatch holding = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    Future<Boolean> decision =
        pool.submit(() ->
            tx.execute(s -> {
              boolean enabled = AutonomySwitches.lockMasterForDecision(jdbc);
              holding.countDown();
              await(release);
              return enabled;
            }));
    assertThat(holding.await(10, TimeUnit.SECONDS)).isTrue();

    Future<?> off = pool.submit(() -> switches.setMaster(false, "owner", "stop"));
    assertThatBlocked(off);

    release.countDown();
    assertThat(decision.get(30, TimeUnit.SECONDS)).isTrue(); // decided while still on
    off.get(30, TimeUnit.SECONDS);

    assertThat(switches.master().enabled()).isFalse();
    assertThat(switches.isAutonomous(account)).isFalse();
  }

  /**
   * Competing account and platform changes, repeated. No deadlock or unexpected error may occur,
   * and the end state must hold the invariant: an account is autonomous only while the master is
   * on.
   */
  @Test
  void competingSwitchChangesNeverDeadlockAndKeepTheInvariant() throws Exception {
    long a = account("race-a");
    long b = account("race-b");
    switches.setAccount(a, true, "owner", "seed");
    switches.setAccount(b, true, "owner", "seed");

    List<Future<?>> work = new ArrayList<>();
    for (int i = 0; i < 40; i++) {
      final boolean on = i % 2 == 0;
      work.add(pool.submit(() -> tolerated(() -> switches.setAccount(a, on, "owner", "race"))));
      work.add(pool.submit(() -> tolerated(() -> switches.setAccount(b, !on, "owner", "race"))));
      work.add(pool.submit(() -> tolerated(() -> switches.setMaster(!on, "owner", "race"))));
    }
    for (Future<?> f : work) {
      f.get(120, TimeUnit.SECONDS);
    }

    boolean master = switches.master().enabled();
    if (!master) {
      assertThat(switches.isAutonomous(a)).isFalse();
      assertThat(switches.isAutonomous(b)).isFalse();
    }
    assertThat(
            jdbc.sql("select count(*) from paper_account_autonomy where enabled and not :m")
                .param("m", master)
                .query(Long.class)
                .single())
        .isZero();
  }

  private void tolerated(Runnable action) {
    try {
      action.run();
    } catch (IllegalStateException expected) {
      // the switch refused: master off locks accounts; the account is not ACTIVE. Not an error.
    }
  }

  private void assertThatBlocked(Future<?> f) {
    try {
      f.get(500, TimeUnit.MILLISECONDS);
      throw new AssertionError("the switch-off finished while the decision still held the fence");
    } catch (TimeoutException expected) {
      // still waiting on the fence, as required
    } catch (Exception e) {
      throw new AssertionError("unexpected failure while waiting", e);
    }
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(30, TimeUnit.SECONDS)) {
        throw new IllegalStateException("timed out waiting for release");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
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
