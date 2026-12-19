package com.auratrade.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.paperbroker.PaperRepository;
import com.auratrade.paperbroker.PaperScopeGuard;
import com.auratrade.paperbroker.PaperTestMarkers;
import com.auratrade.paperbroker.PaperTestScope;
import com.auratrade.paperbroker.PaperTradingService;
import com.auratrade.platform.security.AppUserRepository;
import com.auratrade.platform.security.Role;
import com.auratrade.platform.security.TestSessions;
import java.time.Clock;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * OM-27 paper-test marker (V85/V86): grant admission, atomic grant and audit, terminal revocation,
 * the owner-only route, and a two-transaction race between a revocation and a decision. The scope
 * names one fixed account and a window that covers every date the test uses.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "auratrade.paper-test.enabled=true",
      "auratrade.paper-test.account-id=" + PaperTestMarkersIT.ACCOUNT,
      "auratrade.paper-test.from=2020-01-01",
      "auratrade.paper-test.to=2099-12-31"
    })
class PaperTestMarkersIT extends PostgresIntegrationTest {

  static final long ACCOUNT = 987654323L;
  static final String PASSWORD = "marker password";

  @Value("${local.server.port}")
  int port;

  @Autowired PaperTestMarkers markers;
  @Autowired PaperTradingService paper;
  @Autowired PaperRepository repo;
  @Autowired com.auratrade.platform.audit.AuditLog auditLog;
  @Autowired PaperScopeGuard guard;
  @Autowired JdbcClient jdbc;
  @Autowired AppUserRepository users;
  @Autowired PlatformTransactionManager transactions;

  long instrument;
  long order;

  @BeforeEach
  void setUp() {
    jdbc.sql(
            """
            INSERT INTO paper_account (id, name, screen, initial_capital, cash, max_positions,
                risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                slippage_bps, go_live_criteria, started_on, created_at, status)
            VALUES (:id, 'marker-test', 'relative-strength-leaders', 1000000, 1000000, 10, 0.01,
                0.2, 3, 120, true, 5, 'test only', '2020-01-01', now(), 'ACTIVE')
            ON CONFLICT (id) DO NOTHING
            """)
        .param("id", ACCOUNT)
        .update();
    jdbc.sql("UPDATE paper_account SET status = 'ACTIVE' WHERE id = :id")
        .param("id", ACCOUNT)
        .update();
    jdbc.sql("DELETE FROM paper_test_eligibility_revocation WHERE account_id = :id")
        .param("id", ACCOUNT)
        .update();
    jdbc.sql("DELETE FROM paper_test_eligibility WHERE account_id = :id")
        .param("id", ACCOUNT)
        .update();
    jdbc.sql("DELETE FROM paper_order WHERE account_id = :id").param("id", ACCOUNT).update();
    String tag = Long.toString(System.nanoTime() % 1_000_000_000L);
    instrument =
        jdbc.sql(
                """
                INSERT INTO instrument (exchange, segment, trading_symbol, series, instrument_type,
                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
                VALUES ('NSE', 'EQ', :s, 'EQ', 'EQ', :s, :isin, 0.05, 1, '2020-01-02', '2020-01-02')
                RETURNING id
                """)
            .param("s", "MK" + tag.substring(0, Math.min(6, tag.length())))
            .param("isin", PaperScopeRefusalIT.isin(tag))
            .query(Long.class)
            .single();
  }

  @AfterEach
  void tearDown() {
    jdbc.sql("DELETE FROM paper_order WHERE account_id = :id").param("id", ACCOUNT).update();
    jdbc.sql("DELETE FROM paper_test_eligibility_revocation WHERE account_id = :id")
        .param("id", ACCOUNT)
        .update();
    jdbc.sql("DELETE FROM paper_test_eligibility WHERE account_id = :id")
        .param("id", ACCOUNT)
        .update();
  }

  private long proposeOrder() {
    return jdbc.sql(
            """
            INSERT INTO paper_order (account_id, instrument_id, symbol, side, quantity, reason,
                signal_date, fill_date, status, created_at)
            VALUES (:a, :i, 'MK', 'BUY', 10, 'ENTRY', '2099-01-02', '2099-01-05', 'PROPOSED', now())
            RETURNING id
            """)
        .param("a", ACCOUNT)
        .param("i", instrument)
        .query(Long.class)
        .single();
  }

  private long count(String sql) {
    return jdbc.sql(sql).param("a", ACCOUNT).query(Long.class).single();
  }

  private String orderStatus(long id) {
    return jdbc.sql("SELECT status FROM paper_order WHERE id = :id")
        .param("id", id)
        .query(String.class)
        .single();
  }

  // ---- grant admission

  @Test
  void grantIsRefusedForAnotherAccountEvenWhenTheScopeIsOn() {
    assertThatThrownBy(() -> markers.grant(ACCOUNT + 1, "owner", "not the scoped account"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("is not the configured paper-test account");
    assertThat(count("SELECT count(*) FROM paper_test_eligibility WHERE account_id = :a")).isZero();
  }

  @Test
  void grantIsRefusedWhileOrdersAreUnsettled() {
    order = proposeOrder();

    assertThatThrownBy(() -> markers.grant(ACCOUNT, "owner", "clean start"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("awaiting a decision or fill");
    assertThat(count("SELECT count(*) FROM paper_test_eligibility WHERE account_id = :a")).isZero();
  }

  @Test
  void grantIsRefusedForAnAccountThatIsNotActive() {
    jdbc.sql("UPDATE paper_account SET status = 'PAUSED' WHERE id = :id")
        .param("id", ACCOUNT)
        .update();
    try {
      assertThatThrownBy(() -> markers.grant(ACCOUNT, "owner", "paused"))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("only an ACTIVE account can be granted");
    } finally {
      jdbc.sql("UPDATE paper_account SET status = 'ACTIVE' WHERE id = :id")
          .param("id", ACCOUNT)
          .update();
    }
  }

  @Test
  void aCleanAccountIsGrantedAndTheGrantAndItsAuditRowCommitTogether() {
    // audit_event is append-only and survives between runs, so count the rows this grant adds.
    String audited =
        "SELECT count(*) FROM audit_event WHERE action = 'PAPER_TEST_GRANTED'"
            + " AND account_id = :a";
    long before = count(audited);

    markers.grant(ACCOUNT, "owner", "dedicated paper test");

    assertThat(paper.paperTestEligible(ACCOUNT)).isTrue();
    assertThat(count(audited) - before).isEqualTo(1);
  }

  @Test
  void anAuditFailureRollsTheGrantBack() {
    jdbc.sql(
            """
            CREATE OR REPLACE FUNCTION test_refuse_marker_audit() RETURNS trigger AS $$
            BEGIN
              IF NEW.action = 'PAPER_TEST_GRANTED' THEN
                RAISE EXCEPTION 'audit unavailable for the marker test';
              END IF;
              RETURN NEW;
            END;
            $$ LANGUAGE plpgsql
            """)
        .update();
    jdbc.sql(
            """
            CREATE TRIGGER test_refuse_marker_audit BEFORE INSERT ON audit_event
            FOR EACH ROW EXECUTE FUNCTION test_refuse_marker_audit()
            """)
        .update();
    try {
      assertThatThrownBy(() -> markers.grant(ACCOUNT, "owner", "audit will fail"))
          .hasMessageContaining("audit unavailable");
    } finally {
      jdbc.sql("DROP TRIGGER IF EXISTS test_refuse_marker_audit ON audit_event").update();
      jdbc.sql("DROP FUNCTION IF EXISTS test_refuse_marker_audit()").update();
    }
    assertThat(count("SELECT count(*) FROM paper_test_eligibility WHERE account_id = :a")).isZero();
  }

  @Test
  void aRevokedMarkerIsTerminalAndIsNotRegranted() {
    markers.grant(ACCOUNT, "owner", "first grant");
    markers.revoke(ACCOUNT, "owner", "abort");

    assertThat(paper.paperTestEligible(ACCOUNT)).isFalse();
    assertThatThrownBy(() -> markers.grant(ACCOUNT, "owner", "resume"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("was revoked for this account");
    assertThat(paper.paperTestEligible(ACCOUNT)).isFalse();
  }

  // ---- binding: a grant counts only for the scope it was granted under

  @Test
  void aGrantForAnotherWindowIsNotInForceForThisScope() {
    var otherWindow =
        new PaperRepository(jdbc, PaperTestScope.of(true, ACCOUNT, "2020-01-01", "2020-01-31"));
    otherWindow.grantPaperTest(ACCOUNT, "owner", "granted for January 2020 only");

    assertThat(paper.paperTestEligible(ACCOUNT)).isFalse();
    assertThatThrownBy(() -> markers.grant(ACCOUNT, "owner", "this window"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("another scope is still in force");
    // The stale grant can still be aborted for the configured account, and then it is terminal.
    markers.revoke(ACCOUNT, "owner", "abort the stale grant");
    assertThatThrownBy(() -> markers.grant(ACCOUNT, "owner", "after abort"))
        .hasMessageContaining("was revoked for this account");
  }

  @Test
  void aLegacyGrantWithoutAScopeIdentityIsNeverInForce() {
    jdbc.sql(
            "INSERT INTO paper_test_eligibility (account_id, purpose, granted_by, note)"
                + " VALUES (:id, 'PAPER_TEST', 'owner', 'legacy grant before the scope binding')")
        .param("id", ACCOUNT)
        .update();

    assertThat(paper.paperTestEligible(ACCOUNT)).isFalse();
    assertThatThrownBy(() -> markers.grant(ACCOUNT, "owner", "fresh grant"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("another scope is still in force");
  }

  // ---- revocation: only a marker in force, and only the configured account

  @Test
  void revokeWithoutAMarkerInForceIsRefusedAndWritesNothing() {
    long revocationsBefore =
        count("SELECT count(*) FROM paper_test_eligibility_revocation WHERE account_id = :a");
    long auditBefore =
        count(
            "SELECT count(*) FROM audit_event WHERE action = 'PAPER_TEST_REVOKED' AND account_id = :a");

    assertThatThrownBy(() -> markers.revoke(ACCOUNT, "owner", "nothing granted"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("nothing to revoke");
    assertThat(
            count("SELECT count(*) FROM paper_test_eligibility_revocation WHERE account_id = :a"))
        .isEqualTo(revocationsBefore);
    assertThat(
            count(
                "SELECT count(*) FROM audit_event WHERE action = 'PAPER_TEST_REVOKED' AND account_id = :a"))
        .isEqualTo(auditBefore);
  }

  @Test
  void revokeOfAnotherAccountIsRefusedWhileTheScopeIsOn() {
    markers.grant(ACCOUNT, "owner", "scoped");

    assertThatThrownBy(() -> markers.revoke(ACCOUNT + 1, "owner", "wrong account"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("is not the configured paper-test account");
    assertThat(paper.paperTestEligible(ACCOUNT)).isTrue();
  }

  @Test
  void aRepeatedRevocationIsRefusedAndWritesNoSecondRow() {
    markers.grant(ACCOUNT, "owner", "scoped");
    markers.revoke(ACCOUNT, "owner", "abort");
    long revocationsAfterFirst =
        count("SELECT count(*) FROM paper_test_eligibility_revocation WHERE account_id = :a");

    assertThatThrownBy(() -> markers.revoke(ACCOUNT, "owner", "again"))
        .hasMessageContaining("nothing to revoke");
    assertThat(
            count("SELECT count(*) FROM paper_test_eligibility_revocation WHERE account_id = :a"))
        .isEqualTo(revocationsAfterFirst)
        .isEqualTo(1);
  }

  @Test
  void revokeStillWorksAfterTheWindowHasEnded() {
    markers.grant(ACCOUNT, "owner", "scoped");
    // A markers bean whose window ended long ago, as after the test's window has closed.
    var expired =
        new PaperTestMarkers(
            repo,
            new PaperScopeGuard(PaperTestScope.of(true, ACCOUNT, "2020-01-01", "2020-01-02")),
            new TransactionTemplate(transactions),
            auditLog,
            Clock.systemUTC());

    expired.revoke(ACCOUNT, "owner", "abort after expiry");

    assertThat(paper.paperTestEligible(ACCOUNT)).isFalse();
  }

  // ---- race: a revocation committed while a decision waits on the account lock

  @Test
  void aDecisionThatWaitsBehindARevocationIsRefusedOnceTheRevocationCommits() throws Exception {
    // Grant first: the grant refuses unsettled orders, so the order is proposed afterwards.
    markers.grant(ACCOUNT, "owner", "race setup");
    order = proposeOrder();
    var tx = new TransactionTemplate(transactions);
    var revocationWritten = new CountDownLatch(1);
    var releaseRevocation = new CountDownLatch(1);
    var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
    try {
      Future<?> revoker =
          pool.submit(() ->
              tx.executeWithoutResult(s -> {
                // The same row lock the revocation takes in PaperTestMarkers.revoke.
                jdbc.sql("SELECT status FROM paper_account WHERE id = :id FOR UPDATE")
                    .param("id", ACCOUNT)
                    .query(String.class)
                    .single();
                jdbc.sql(
                        "INSERT INTO paper_test_eligibility_revocation"
                            + " (account_id, revoked_by, note) VALUES (:id, 'owner',"
                            + " 'race')")
                    .param("id", ACCOUNT)
                    .update();
                revocationWritten.countDown();
                await(releaseRevocation);
              }));
      revocationWritten.await(10, TimeUnit.SECONDS);

      Future<?> decision =
          pool.submit(() -> paper.decide(order, true, "owner", null, null, null, null));
      // Wait until the decision is blocked on the account row lock held by the revocation.
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
      while (waitingOnAccountLock() == 0 && System.nanoTime() < deadline) {
        Thread.sleep(25);
      }
      assertThat(waitingOnAccountLock()).isPositive();
      releaseRevocation.countDown();
      revoker.get(10, TimeUnit.SECONDS);

      assertThatThrownBy(() -> decision.get(10, TimeUnit.SECONDS))
          .isInstanceOf(ExecutionException.class)
          .hasCauseInstanceOf(PaperScopeGuard.PaperScopeRefusedException.class)
          .hasRootCauseMessage(
              "account " + ACCOUNT + " has no paper-test eligibility marker (OM-27)");
      assertThat(orderStatus(order)).isEqualTo("PROPOSED");
    } finally {
      releaseRevocation.countDown();
      pool.shutdownNow();
    }
  }

  /** Sessions blocked on the paper_account row lock (the decision, waiting behind the revoke). */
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

  private static void await(CountDownLatch latch) {
    try {
      latch.await(15, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  // ---- HTTP: the grant route is owner-only

  @Test
  void theGrantRouteIsOwnerOnly() throws Exception {
    String tag = Long.toString(System.nanoTime() % 1_000_000_000L);
    long owner = TestSessions.createUser(users, "mo" + tag, PASSWORD, Role.OWNER, false);
    long holder = TestSessions.createUser(users, "mh" + tag, PASSWORD, Role.ACCOUNT_USER, false);
    assertThat(owner).isPositive();
    assertThat(holder).isPositive();
    var asHolder = signIn("mh" + tag);
    var asOwner = signIn("mo" + tag);
    String path = "/api/v1/owner/accounts/" + ACCOUNT + "/paper-test/grant";

    assertThat(asHolder.postJson(path, "{\"note\":\"try\"}").statusCode()).isEqualTo(403);
    assertThat(count("SELECT count(*) FROM paper_test_eligibility WHERE account_id = :a")).isZero();

    var granted = asOwner.postJson(path, "{\"note\":\"dedicated paper test\"}");
    assertThat(granted.statusCode()).isEqualTo(200);
    assertThat(granted.body()).contains("\"eligible\":true");
  }

  private TestSessions.Browser signIn(String username) throws Exception {
    var b = new TestSessions.Browser(port);
    assertThat(b.signIn(username, PASSWORD).statusCode()).isEqualTo(204);
    return b;
  }
}
