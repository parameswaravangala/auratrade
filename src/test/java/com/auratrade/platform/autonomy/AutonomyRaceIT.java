package com.auratrade.platform.autonomy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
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
  @Autowired AutonomySwitches wired;

  private AutonomySwitches switches;
  private TransactionTemplate tx;
  private ExecutorService pool;

  @BeforeEach
  void setUp() {
    jdbc.sql(
            "truncate autonomy_switch_event, paper_account_autonomy, paper_account restart identity cascade")
        .update();
    restoreMasterOn();
    tx = new TransactionTemplate(transactions);
    // The wired bean, so the production listeners (PlatformAutonomyChanged) run as they do in
    // the application.
    switches = wired;
    pool = Executors.newFixedThreadPool(4);
  }

  @AfterEach
  void tearDown() throws InterruptedException {
    pool.shutdownNow();
    try {
      if (!pool.awaitTermination(30, TimeUnit.SECONDS)) {
        throw new AssertionError("race workers did not stop; shared database state is not clean");
      }
    } finally {
      // Tests may leave the platform switch off; every test starts from it on.
      restoreMasterOn();
    }
  }

  private void restoreMasterOn() {
    jdbc.sql(
            "update autonomy_master set enabled = true, changed_by = 'test', changed_at = now(),"
                + " note = null")
        .update();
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
    CountDownLatch releaseDecision = new CountDownLatch(1);
    AtomicLong decisionPid = new AtomicLong();
    Future<Boolean> decision =
        pool.submit(() ->
            tx.execute(s -> {
              decisionPid.set(backendPid());
              boolean enabled = AutonomySwitches.lockMasterForDecision(jdbc);
              holding.countDown();
              await(releaseDecision);
              return enabled;
            }));
    Future<?> off;
    try {
      assertThat(holding.await(10, TimeUnit.SECONDS)).isTrue();
      off = pool.submit(() -> switches.setMaster(false, "owner", "stop"));
      waitForLockWaitOn(decisionPid.get()); // the switch-off waits on the decision's master fence
    } finally {
      releaseDecision.countDown();
    }

    assertThat(decision.get(30, TimeUnit.SECONDS)).isTrue(); // decided while still on
    off.get(30, TimeUnit.SECONDS);

    assertThat(switches.master().enabled()).isFalse();
    assertThat(switches.isAutonomous(account)).isFalse();
  }

  /**
   * Deterministic regression for the lock-order inversion found in review: a transaction holds an
   * account row (as a lifecycle transition or holder change does) and then changes that account's
   * switch, while the platform switch-off is blocked on the same account row. Before the fix the
   * switch-off locked the account's autonomy row first and then waited on the account row through
   * the switch-event foreign key, so the two transactions deadlocked. Both must now succeed, and
   * the persisted state must show the holder's change, not a second switch-off of the account.
   */
  @Test
  void platformOffWaitsForAnAccountLockWithoutDeadlockingAccountChanges() throws Exception {
    long account = account("race-order");
    switches.setAccount(account, true, "owner", "start");
    CountDownLatch holding = new CountDownLatch(1);
    CountDownLatch releaseHolder = new CountDownLatch(1);
    AtomicLong holderPid = new AtomicLong();
    Future<?> holder =
        pool.submit(() ->
            tx.executeWithoutResult(s -> {
              holderPid.set(backendPid());
              jdbc.sql("select status from paper_account where id = :id for update")
                  .param("id", account)
                  .query(String.class)
                  .single();
              holding.countDown();
              await(releaseHolder);
              switches.setAccount(account, false, "owner", "holder changed");
            }));
    Future<?> off;
    try {
      assertThat(holding.await(10, TimeUnit.SECONDS)).isTrue();
      off = pool.submit(() -> switches.setMaster(false, "owner", "stop"));
      waitForLockWaitOn(holderPid.get()); // the switch-off waits on the holder's account row
    } finally {
      releaseHolder.countDown();
    }

    holder.get(30, TimeUnit.SECONDS);
    off.get(30, TimeUnit.SECONDS);

    assertThat(switches.master().enabled()).isFalse();
    assertThat(switches.isAutonomous(account)).isFalse();
    assertThat(switches.accounts().get(account).enabled()).isFalse();
    // The holder's change persisted; the switch-off found the account already off and changed
    // nothing.
    assertThat(switches.accounts().get(account).note()).isEqualTo("holder changed");
    assertThat(countEvents(account, AutonomySwitches.PLATFORM_OFF)).isZero();
    assertThat(countEvents(account, "holder changed")).isEqualTo(1);
    assertThat(countMasterOffEvents()).isEqualTo(1);
  }

  /** Enabling an account is refused while the platform switch is off, and nothing is persisted. */
  @Test
  void enablingAnAccountIsRefusedWhilePlatformSwitchIsOff() {
    long account = account("refuse-master");
    switches.setMaster(false, "owner", "stop");

    assertThatThrownBy(() -> switches.setAccount(account, true, "owner", "try"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("platform autonomy switch is off");
    assertThat(switches.accounts()).doesNotContainKey(account);
    assertThat(switches.isAutonomous(account)).isFalse();
  }

  /** Enabling an account that is not ACTIVE is refused, and nothing is persisted. */
  @Test
  void enablingAnAccountIsRefusedUnlessItIsActive() {
    long account = account("refuse-status");
    jdbc.sql("update paper_account set status = 'PAUSED' where id = :id")
        .param("id", account)
        .update();

    assertThatThrownBy(() -> switches.setAccount(account, true, "owner", "try"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("only an ACTIVE account");
    assertThat(switches.accounts()).doesNotContainKey(account);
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

  /**
   * Runs one competing change. Only the two documented refusals are tolerated: the account is
   * locked off while the platform switch is off, or the account is not ACTIVE. Anything else fails.
   */
  private void tolerated(Runnable action) {
    try {
      action.run();
    } catch (IllegalStateException expected) {
      String m = expected.getMessage();
      if (m == null
          || !(m.contains("platform autonomy switch is off")
              || m.contains("only an ACTIVE account"))) {
        throw expected;
      }
    }
  }

  /** Polls until the given backend is blocked on a lock held by the holder backend. */
  private void waitForLockWaitOn(long holderPid) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    while (System.nanoTime() < deadline) {
      Long waiting =
          jdbc.sql(
                  """
                  select count(*) from pg_stat_activity
                   where wait_event_type = 'Lock' and datname = current_database()
                     and cast(:holder as integer) = any(pg_blocking_pids(pid))
                  """)
              .param("holder", holderPid)
              .query(Long.class)
              .single();
      if (waiting > 0) {
        return;
      }
      Thread.sleep(25);
    }
    throw new AssertionError(
        "no backend waited on a lock held by backend " + holderPid + " within 15 seconds");
  }

  private long backendPid() {
    return jdbc.sql("select pg_backend_pid()").query(Long.class).single();
  }

  private long countEvents(long accountId, String note) {
    return jdbc.sql(
            "select count(*) from autonomy_switch_event where account_id = :id and note = :note")
        .param("id", accountId)
        .param("note", note)
        .query(Long.class)
        .single();
  }

  private long countMasterOffEvents() {
    return jdbc.sql(
            "select count(*) from autonomy_switch_event where account_id is null and not enabled")
        .query(Long.class)
        .single();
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
