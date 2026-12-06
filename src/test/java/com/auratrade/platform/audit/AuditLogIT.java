package com.auratrade.platform.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.platform.security.AppUserRepository;
import com.auratrade.platform.security.Role;
import com.auratrade.platform.security.TestSessions;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The append-only audit log (ADR 0079 slice 3). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AuditLogIT extends PostgresIntegrationTest {

  static final String PASSWORD = "audit test password";

  @Value("${local.server.port}")
  int port;

  @Autowired AuditLog audit;
  @Autowired JdbcClient jdbc;
  @Autowired AppUserRepository users;

  @Test
  void rowsCanBeAddedButNeverChangedOrRemoved() {
    audit.record("tester", "TEST_ACTION", "TEST", 1, null, AuditLog.details("a", 1, "b", null));
    long id =
        jdbc.sql("select max(id) from audit_event where action = 'TEST_ACTION'")
            .query(Long.class)
            .single();

    assertThatThrownBy(() ->
            jdbc.sql("update audit_event set actor = 'someone else' where id = :id")
                .param("id", id)
                .update())
        .hasMessageContaining("append-only");
    assertThatThrownBy(
            () -> jdbc.sql("delete from audit_event where id = :id").param("id", id).update())
        .hasMessageContaining("append-only");
    assertThatThrownBy(() -> jdbc.sql("truncate audit_event").update())
        .hasMessageContaining("append-only");
    assertThat(audit.recent(5, null, "tester").get(0).details()).containsEntry("a", 1);
  }

  @Test
  void signInAndHolderChangesAreRecordedWithTheSignedInActorAndShownToTheHolder() throws Exception {
    String tag = Long.toString(System.nanoTime() % 1_000_000);
    TestSessions.createUser(users, "ao" + tag, PASSWORD, Role.OWNER, false);
    long holder = TestSessions.createUser(users, "ah" + tag, PASSWORD, Role.ACCOUNT_USER, false);
    long account =
        jdbc.sql(
                """
                insert into paper_account (name, screen, initial_capital, cash, max_positions,
                    risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                    slippage_bps, go_live_criteria, started_on, created_at)
                values (:n, 'relative-strength-leaders', 1000000, 1000000, 10, 0.01, 0.2, 3, 120,
                    true, 5, 'test only', '2026-11-02', now())
                returning id
                """)
            .param("n", "audit-" + tag)
            .query(Long.class)
            .single();
    var owner = new TestSessions.Browser(port);
    var login = owner.signIn("ao" + tag, PASSWORD);
    var failedLogin = new TestSessions.Browser(port).signIn("ao" + tag, "wrong password!!");
    var holderChange =
        owner.postJson(
            "/api/v1/owner/accounts/" + account + "/holder", "{\"userId\":" + holder + "}");

    String loginId = login.headers().firstValue("X-Correlation-ID").orElseThrow();
    String failedId = failedLogin.headers().firstValue("X-Correlation-ID").orElseThrow();
    String changeId = holderChange.headers().firstValue("X-Correlation-ID").orElseThrow();
    assertThat(List.of(loginId, failedId, changeId)).doesNotHaveDuplicates();

    var events = audit.recent(10, null, "ao" + tag);
    assertThat(events)
        .anySatisfy(row -> {
          assertThat(row.action()).isEqualTo("SIGN_IN");
          assertThat(row.details()).containsEntry(AuditLog.CORRELATION_ID, loginId);
        })
        .anySatisfy(row -> {
          assertThat(row.action()).isEqualTo("SIGN_IN_FAILED");
          assertThat(row.details()).containsEntry(AuditLog.CORRELATION_ID, failedId);
        })
        .anySatisfy(row -> {
          assertThat(row.action()).isEqualTo("ACCOUNT_HOLDER_SET");
          assertThat(row.details()).containsEntry(AuditLog.CORRELATION_ID, changeId);
        });

    var log = owner.get("/api/v1/owner/audit?actor=ao" + tag);
    assertThat(log.statusCode()).isEqualTo(200);
    assertThat(log.body()).contains("\"SIGN_IN\"", "\"SIGN_IN_FAILED\"", "\"ACCOUNT_HOLDER_SET\"");

    var h = new TestSessions.Browser(port);
    h.signIn("ah" + tag, PASSWORD);
    var history = h.get("/api/v1/paper/accounts/" + account + "/history");
    assertThat(history.statusCode()).isEqualTo(200);
    assertThat(history.body())
        .contains("\"actor\":\"ao" + tag + "\"")
        .contains("\"action\":\"ACCOUNT_HOLDER_SET\"")
        .contains("\"to\":" + holder);
    assertThat(h.get("/api/v1/owner/audit").statusCode()).isEqualTo(403);
  }
}
