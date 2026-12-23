package com.auratrade.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.platform.security.AppUserRepository;
import com.auratrade.platform.security.Role;
import com.auratrade.platform.security.TestSessions;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Who may use the administration endpoints, and what they need besides being signed in. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdministrationApiIT extends PostgresIntegrationTest {

  private static final String PASSWORD = "administration test password";
  private static final String RESETS = "/api/v1/owner/portfolio-resets";
  private static final String DATA = "/api/v1/owner/market-data";
  private static final JsonMapper JSON = JsonMapper.builder().build();
  @TempDir static Path backups;

  @DynamicPropertySource
  static void backups(DynamicPropertyRegistry r) {
    r.add("auratrade.paper.reset.backup-dir", () -> backups.toString());
  }

  @Value("${local.server.port}")
  int port;

  @Autowired AppUserRepository users;
  @Autowired JdbcClient jdbc;

  private TestSessions.Browser owner;
  private TestSessions.Browser holder;
  private long account;

  @BeforeEach
  void setUp() throws Exception {
    clear();
    String tag = Long.toString(System.nanoTime() % 1_000_000_000L);
    TestSessions.createUser(users, "ao" + tag, PASSWORD, Role.OWNER, false);
    long h = TestSessions.createUser(users, "ah" + tag, PASSWORD, Role.ACCOUNT_USER, false);
    account =
        jdbc.sql(
                """
                insert into paper_account (name, screen, initial_capital, cash, max_positions,
                    risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                    slippage_bps, go_live_criteria, started_on, created_at, holder_user_id)
                values ('admin-test', 'relative-strength-leaders', 1000000, 500, 10, 0.01, 0.2, 3,
                    120, true, 5, 'test', '2026-11-02', now(), :h) returning id
                """)
            .param("h", h)
            .query(Long.class)
            .single();
    owner = new TestSessions.Browser(port);
    owner.signIn("ao" + tag, PASSWORD);
    holder = new TestSessions.Browser(port);
    holder.signIn("ah" + tag, PASSWORD);
  }

  @AfterEach
  void clear() {
    jdbc.sql(
            "truncate paper_reset_operation, paper_reset_backup, paper_order, paper_position,"
                + " paper_account restart identity cascade")
        .update();
    jdbc.sql("update job_lock set locked_until = timestamptz '2000-01-01 00:00:00+00'").update();
  }

  private JsonNode preview() throws Exception {
    var r = owner.postJson(RESETS + "/preview", "{\"all\":true}");
    assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
    return JSON.readTree(r.body());
  }

  private String start(JsonNode p, String password) {
    return JSON.writeValueAsString(
        java.util.Map.of(
            "requestId",
            UUID.randomUUID().toString(),
            "all",
            true,
            "digest",
            p.get("digest").asString(),
            "confirmation",
            p.get("confirmation").asString(),
            "reason",
            "test",
            "password",
            password));
  }

  @Test
  void onlyOwnersWithACsrfTokenGetIn() throws Exception {
    var stranger = new TestSessions.Browser(port);
    for (String path : new String[] {RESETS, DATA + "/backfills", DATA + "/calendar/versions"}) {
      assertThat(stranger.get(path).statusCode()).as(path).isEqualTo(401);
      assertThat(holder.get(path).statusCode()).as(path).isEqualTo(403);
      assertThat(owner.get(path).statusCode()).as(path).isEqualTo(200);
    }
    for (String path :
        new String[] {
          RESETS + "/preview", RESETS, DATA + "/backfills", DATA + "/calendar/versions"
        }) {
      assertThat(holder.postJson(path, "{\"all\":true}").statusCode()).as(path).isEqualTo(403);
      assertThat(owner.postJsonWithoutCsrf(path, "{\"all\":true}").statusCode())
          .as(path)
          .isEqualTo(403);
    }
  }

  @Test
  void aResetNeedsThePasswordAgainAndThenRunsToTheResume() throws Exception {
    JsonNode p = preview();
    var wrong = owner.postJson(RESETS, start(p, "not the password"));
    assertThat(wrong.statusCode()).isEqualTo(403);
    assertThat(wrong.body()).contains("REAUTHENTICATION_FAILED").doesNotContain("not the password");
    assertThat(cash()).isEqualTo("500.00");

    var ok = owner.postJson(RESETS, start(p, PASSWORD));
    assertThat(ok.statusCode()).as(ok.body()).isEqualTo(202);
    assertThat(ok.body()).doesNotContain(PASSWORD);
    long id = JSON.readTree(ok.body()).get("id").asLong();
    String status = "";
    for (int i = 0; i < 100 && !status.equals("AWAITING_RESUME"); i++) {
      Thread.sleep(100);
      status = JSON.readTree(owner.get(RESETS + "/" + id).body()).get("status").asString();
      assertThat(status).isNotEqualTo("FAILED");
    }
    assertThat(status).isEqualTo("AWAITING_RESUME");
    assertThat(cash()).isEqualTo("1000000.00");
    assertThat(owner.postJson(RESETS + "/" + id + "/resume", "{}").statusCode()).isEqualTo(200);
  }

  @Test
  void aStalePreviewSaysSo() throws Exception {
    JsonNode p = preview();
    jdbc.sql("update paper_account set cash = 499 where id = :id").param("id", account).update();
    var r = owner.postJson(RESETS, start(p, PASSWORD));
    assertThat(r.statusCode()).isEqualTo(409);
    assertThat(r.body()).contains("STALE_PREVIEW");
  }

  @Test
  void theOldDirectResetIsGone() throws Exception {
    var r = owner.postJson("/api/v1/owner/accounts/" + account + "/reset", "{\"reason\":\"test\"}");
    assertThat(r.statusCode()).isEqualTo(410);
    assertThat(cash()).isEqualTo("500.00");
  }

  private String cash() {
    return jdbc.sql("select cash::numeric(18,2)::text from paper_account where id = :id")
        .param("id", account)
        .query(String.class)
        .single();
  }
}
