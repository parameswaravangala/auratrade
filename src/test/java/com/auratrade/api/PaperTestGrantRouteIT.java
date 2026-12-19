package com.auratrade.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.paperbroker.PaperRepository;
import com.auratrade.platform.security.AppUserRepository;
import com.auratrade.platform.security.Role;
import com.auratrade.platform.security.TestSessions;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * OM-27 HTTP proof for the paper-test marker routes: the owner-only grant and revoke answer only
 * from a loopback Host, refuse a foreign Host or Origin before anything else, and need the CSRF
 * token. Browser calls go through the real server with a cookie jar; the Host and Origin cases use
 * a raw socket, because a Java HTTP client will not send a chosen Host header.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "auratrade.paper-test.enabled=true",
      "auratrade.paper-test.account-id=" + PaperTestGrantRouteIT.ACCOUNT,
      "auratrade.paper-test.from=2020-01-01",
      "auratrade.paper-test.to=2099-12-31"
    })
class PaperTestGrantRouteIT extends PostgresIntegrationTest {

  static final long ACCOUNT = 987654326L;
  static final String PASSWORD = "grant route password";
  static final String GRANT = "/api/v1/owner/accounts/" + ACCOUNT + "/paper-test/grant";
  static final String REVOKE = "/api/v1/owner/accounts/" + ACCOUNT + "/paper-test/revoke";
  static final String NOTE = "{\"note\":\"HTTP proof\"}";

  private static final String HOST_REFUSED = "Requests must be addressed to localhost";
  private static final String ORIGIN_REFUSED = "Cross-origin requests are not allowed";

  @Value("${local.server.port}")
  int port;

  @Autowired AppUserRepository users;
  @Autowired PaperRepository repo;
  @Autowired JdbcClient jdbc;

  @BeforeEach
  void setUp() {
    jdbc.sql(
            """
            INSERT INTO paper_account (id, name, screen, initial_capital, cash, max_positions,
                risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                slippage_bps, go_live_criteria, started_on, created_at, status)
            VALUES (:id, 'grant-route', 'relative-strength-leaders', 1000000, 1000000, 10, 0.01,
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
  }

  @Test
  void theOwnerGrantsFromLocalhostWithTheCsrfTokenAndTheGrantIsAudited() throws Exception {
    var owner = signedInOwner("grant-ok");
    long before = auditCount("PAPER_TEST_GRANTED");

    var granted = owner.postJson(GRANT, NOTE);

    assertThat(granted.statusCode()).isEqualTo(200);
    assertThat(granted.body()).contains("\"eligible\":true");
    assertThat(repo.paperTestEligible(ACCOUNT)).isTrue();
    assertThat(auditCount("PAPER_TEST_GRANTED")).isEqualTo(before + 1);
  }

  @Test
  void aGrantWithoutTheCsrfTokenIsRefusedAndWritesNothing() throws Exception {
    var owner = signedInOwner("grant-csrf");

    var refused = owner.postJsonWithoutCsrf(GRANT, NOTE);

    assertThat(refused.statusCode()).isEqualTo(403);
    assertThat(repo.paperTestEligible(ACCOUNT)).isFalse();
    assertThat(
            jdbc.sql("SELECT count(*) FROM paper_test_eligibility WHERE account_id = :a")
                .param("a", ACCOUNT)
                .query(Long.class)
                .single())
        .isZero();
  }

  @Test
  void aForeignHostIsRefusedBeforeAnySignInOrCsrfCheck() throws Exception {
    var refused = raw("POST", GRANT, "evil.example", null, NOTE);

    assertThat(refused.status()).isEqualTo(403);
    assertThat(refused.body()).contains(HOST_REFUSED);
    assertThat(repo.paperTestEligible(ACCOUNT)).isFalse();
  }

  @Test
  void aDnsRebindingHostThatOnlyStartsWithLocalhostIsRefused() throws Exception {
    var refused = raw("POST", GRANT, "localhost.evil.example", null, NOTE);

    assertThat(refused.status()).isEqualTo(403);
    assertThat(refused.body()).contains(HOST_REFUSED);
  }

  @Test
  void aForeignOriginIsRefusedEvenFromLocalhost() throws Exception {
    var refused = raw("POST", GRANT, "localhost:" + port, "https://evil.example", NOTE);

    assertThat(refused.status()).isEqualTo(403);
    assertThat(refused.body()).contains(ORIGIN_REFUSED);
    assertThat(repo.paperTestEligible(ACCOUNT)).isFalse();
  }

  @Test
  void theLoopbackHostsPassTheGuardAndReachTheRoute() throws Exception {
    // No session here, so the route itself is not reached. The proof is that the guard does not
    // refuse: its message is absent, whatever status security returns.
    for (String host : new String[] {"localhost:" + port, "127.0.0.1:" + port, "[::1]:" + port}) {
      var reply = raw("POST", GRANT, host, null, NOTE);
      assertThat(reply.body()).as("Host %s", host).doesNotContain(HOST_REFUSED);
      assertThat(reply.body()).as("Host %s", host).doesNotContain(ORIGIN_REFUSED);
    }
  }

  @Test
  void theGrantNeedsASignIn() throws Exception {
    var anonymous = new TestSessions.Browser(port);

    assertThat(anonymous.postJson(GRANT, NOTE).statusCode()).isEqualTo(401);
    assertThat(repo.paperTestEligible(ACCOUNT)).isFalse();
  }

  @Test
  void aRevokeWithoutTheCsrfTokenIsRefusedAndTheMarkerStaysInForce() throws Exception {
    var owner = signedInOwner("revoke-csrf");
    assertThat(owner.postJson(GRANT, NOTE).statusCode()).isEqualTo(200);

    var refused = owner.postJsonWithoutCsrf(REVOKE, "{\"note\":\"abort without token\"}");

    assertThat(refused.statusCode()).isEqualTo(403);
    assertThat(repo.paperTestEligible(ACCOUNT)).isTrue();
    assertThat(
            jdbc.sql(
                    "SELECT count(*) FROM paper_test_eligibility_revocation"
                        + " WHERE account_id = :a")
                .param("a", ACCOUNT)
                .query(Long.class)
                .single())
        .isZero();
  }

  @Test
  void theRevokeWithTheTokenAbortsAtOnce() throws Exception {
    var owner = signedInOwner("revoke-ok");
    assertThat(owner.postJson(GRANT, NOTE).statusCode()).isEqualTo(200);

    var revoked = owner.postJson(REVOKE, "{\"note\":\"abort rehearsal\"}");

    assertThat(revoked.statusCode()).isEqualTo(200);
    assertThat(revoked.body()).contains("\"eligible\":false");
    assertThat(repo.paperTestEligible(ACCOUNT)).isFalse();
  }

  private TestSessions.Browser signedInOwner(String tag) throws Exception {
    String username = "owner-" + tag + "-" + System.nanoTime() % 1_000_000;
    TestSessions.createUser(users, username, PASSWORD, Role.OWNER, false);
    var browser = new TestSessions.Browser(port);
    assertThat(browser.signIn(username, PASSWORD).statusCode()).isEqualTo(204);
    return browser;
  }

  private long auditCount(String action) {
    return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = :action AND account_id = :a")
        .param("action", action)
        .param("a", ACCOUNT)
        .query(Long.class)
        .single();
  }

  /** One HTTP/1.1 request on a raw socket, so the test controls the Host and Origin headers. */
  private Reply raw(String method, String path, String host, String origin, String body)
      throws IOException {
    byte[] payload = body.getBytes(StandardCharsets.UTF_8);
    StringBuilder head = new StringBuilder();
    head.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
    head.append("Host: ").append(host).append("\r\n");
    if (origin != null) {
      head.append("Origin: ").append(origin).append("\r\n");
    }
    head.append("Content-Type: application/json\r\n");
    head.append("Content-Length: ").append(payload.length).append("\r\n");
    head.append("Connection: close\r\n\r\n");
    try (var socket = new Socket("localhost", port)) {
      socket.setSoTimeout(20_000);
      OutputStream out = socket.getOutputStream();
      out.write(head.toString().getBytes(StandardCharsets.UTF_8));
      out.write(payload);
      out.flush();
      String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      String statusLine = response.substring(0, response.indexOf("\r\n"));
      int status = Integer.parseInt(statusLine.split(" ")[1]);
      return new Reply(status, response);
    }
  }

  private record Reply(int status, String body) {}
}
