package com.auratrade.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.platform.security.AppUserRepository;
import com.auratrade.platform.security.Role;
import com.auratrade.platform.security.TestSessions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * HTTP-level checks of the paper-test scope guard (OM-27) with the scope switched on. The scoped
 * account id is one no test account gets, so every fixture account is outside the scope: each
 * refused action must return 409 and change nothing, while pausing and turning autonomy off, which
 * only make things safer, still work.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "auratrade.paper-test.enabled=true",
      "auratrade.paper-test.account-id=987654321",
      "auratrade.paper-test.from=2026-11-01",
      "auratrade.paper-test.to=2026-11-30"
    })
class PaperScopeRefusalIT extends PostgresIntegrationTest {

  static final String PASSWORD = "scope refusal password";
  static final String REFUSED = "paper-test scope";

  @Value("${local.server.port}")
  int port;

  @Autowired AppUserRepository users;
  @Autowired JdbcClient jdbc;

  long account;
  long order;
  long instrument;
  TestSessions.Browser asHolder;
  TestSessions.Browser asOwner;

  @BeforeEach
  void setUp() throws Exception {
    String tag = Long.toString(System.nanoTime() % 1_000_000_000L);
    long owner = TestSessions.createUser(users, "so" + tag, PASSWORD, Role.OWNER, false);
    long holder = TestSessions.createUser(users, "sh" + tag, PASSWORD, Role.ACCOUNT_USER, false);
    assertThat(owner).isPositive();
    String symbol = "SC" + tag.substring(0, Math.min(6, tag.length()));
    instrument =
        jdbc.sql(
                """
                insert into instrument (exchange, segment, trading_symbol, series,
                    instrument_type, name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
                values ('NSE', 'EQ', :s, 'EQ', 'EQ', :s, :isin, 0.05, 1,
                    '2026-11-02', '2026-11-02')
                returning id
                """)
            .param("s", symbol)
            .param("isin", isin(tag))
            .query(Long.class)
            .single();
    account =
        jdbc.sql(
                """
                insert into paper_account (name, screen, initial_capital, cash, max_positions,
                    risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                    slippage_bps, go_live_criteria, started_on, created_at, holder_user_id,
                    status)
                values (:n, 'relative-strength-leaders', 1000000, 1000000, 10, 0.01, 0.2, 3, 120,
                    true, 5, 'test only', '2026-11-02', now(), :h, 'ACTIVE')
                returning id
                """)
            .param("n", "scope-" + tag)
            .param("h", holder)
            .query(Long.class)
            .single();
    order =
        jdbc.sql(
                """
                insert into paper_order (account_id, instrument_id, symbol, side, quantity, reason,
                    signal_date, fill_date, status, created_at)
                values (:a, :i, :s, 'BUY', 10, 'ENTRY', '2026-11-02', '2026-11-03', 'PROPOSED',
                    now())
                returning id
                """)
            .param("a", account)
            .param("i", instrument)
            .param("s", symbol)
            .query(Long.class)
            .single();
    asHolder = signIn("sh" + tag);
    asOwner = signIn("so" + tag);
  }

  @Test
  void manualBuyIsRefusedWhileScoped() throws Exception {
    var r =
        asHolder.postJson(
            "/api/v1/paper/accounts/" + account + "/manual-buy",
            "{\"symbol\":\"X\",\"quantity\":1}");

    assertThat(r.statusCode()).isEqualTo(409);
    assertThat(r.body()).contains(REFUSED);
    assertThat(count("select count(*) from paper_order where account_id = :a")).isEqualTo(1);
  }

  @Test
  void approvingAnOrderOutsideTheScopeIsRefusedAndLeavesItProposed() throws Exception {
    var r = asHolder.postJson("/api/v1/paper/orders/" + order + "/approve", "{}");

    assertThat(r.statusCode()).isEqualTo(409);
    assertThat(r.body()).contains("outside the paper-test scope");
    assertThat(status()).isEqualTo("PROPOSED");
  }

  @Test
  void rejectingAnOrderOutsideTheScopeIsRefused() throws Exception {
    var r = asHolder.postJson("/api/v1/paper/orders/" + order + "/reject", "{}");

    assertThat(r.statusCode()).isEqualTo(409);
    assertThat(status()).isEqualTo("PROPOSED");
  }

  @Test
  void aBulkDecisionIsRefusedAsAWhole() throws Exception {
    var r =
        asHolder.postJson(
            "/api/v1/paper/orders/decide",
            "{\"orderIds\":[" + order + "],\"approve\":true,\"note\":\"\"}");

    assertThat(r.statusCode()).isEqualTo(409);
    assertThat(status()).isEqualTo("PROPOSED");
  }

  @Test
  void openingAndCloningAccountsAreRefusedWhileScoped() throws Exception {
    assertThat(asOwner.postJson("/api/v1/paper/accounts/" + account + "/clone", "{}").statusCode())
        .isEqualTo(409);
    assertThat(
            asOwner
                .postJson("/api/v1/owner/accounts/" + account + "/reset", "{\"reason\":\"test\"}")
                .statusCode())
        .isEqualTo(409);
  }

  @Test
  void turningAutonomyOnIsRefusedButTurningItOffIsAllowed() throws Exception {
    String path = "/api/v1/paper/accounts/" + account + "/autonomy";

    assertThat(asHolder.postJson(path, "{\"enabled\":true}").statusCode()).isEqualTo(409);
    assertThat(asHolder.postJson(path, "{\"enabled\":false}").statusCode()).isEqualTo(200);
  }

  @Test
  void theMasterAutonomySwitchCanBeTurnedOffButNotOnWhileScoped() throws Exception {
    String path = "/api/v1/owner/autonomy";

    assertThat(asOwner.postJson(path, "{\"enabled\":true,\"note\":\"test\"}").statusCode())
        .isEqualTo(409);
    assertThat(asOwner.postJson(path, "{\"enabled\":false,\"note\":\"test\"}").statusCode())
        .isEqualTo(200);
  }

  @Test
  void aStatusChangeOtherThanPausingIsRefusedButPausingIsAllowed() throws Exception {
    String path = "/api/v1/paper/accounts/" + account + "/status";

    assertThat(asHolder.postJson(path, "{\"status\":\"CLOSING\",\"note\":\"t\"}").statusCode())
        .isEqualTo(409);
    assertThat(accountStatus()).isEqualTo("ACTIVE");
    assertThat(asHolder.postJson(path, "{\"status\":\"PAUSED\",\"note\":\"t\"}").statusCode())
        .isEqualTo(200);
    assertThat(accountStatus()).isEqualTo("PAUSED");
  }

  @Test
  void settingsProcessingAndReviewChangesAreRefusedOutsideTheScope() throws Exception {
    assertThat(
            asOwner
                .postJson("/api/v1/paper/accounts/" + account + "/process?session=2026-11-03", "{}")
                .statusCode())
        .isEqualTo(409);
    assertThat(
            asHolder
                .postJson(
                    "/api/v1/paper/accounts/" + account + "/watchlist/items",
                    "{\"symbol\":\"X\",\"note\":\"t\"}")
                .statusCode())
        .isEqualTo(409);
  }

  @Test
  void readsStillWorkWhileScoped() throws Exception {
    assertThat(asHolder.get("/api/v1/paper/accounts/" + account).statusCode()).isEqualTo(200);
    assertThat(asHolder.get("/api/v1/paper/accounts/" + account + "/orders").statusCode())
        .isEqualTo(200);
  }

  private String status() {
    return jdbc.sql("select status from paper_order where id = :id")
        .param("id", order)
        .query(String.class)
        .single();
  }

  private String accountStatus() {
    return jdbc.sql("select status from paper_account where id = :id")
        .param("id", account)
        .query(String.class)
        .single();
  }

  private long count(String sql) {
    return jdbc.sql(sql).param("a", account).query(Long.class).single();
  }

  private TestSessions.Browser signIn(String username) throws Exception {
    var b = new TestSessions.Browser(port);
    assertThat(b.signIn(username, PASSWORD).statusCode()).isEqualTo(204);
    return b;
  }

  /** A valid ISIN for a test instrument: "IN" + 9 chars from the tag, then a Luhn check digit. */
  static String isin(String tag) {
    String body =
        ("IN" + String.format("%010d", Long.parseLong(tag) % 10_000_000_000L)).substring(0, 11);
    return body + checkDigit(body);
  }

  /** ISIN check digit: letters to numbers (A=10), then Luhn from the right. */
  static int checkDigit(String first11) {
    StringBuilder digits = new StringBuilder();
    for (char c : first11.toCharArray()) {
      digits.append(Character.isDigit(c) ? String.valueOf(c) : String.valueOf(c - 'A' + 10));
    }
    int sum = 0;
    boolean twice = true;
    for (int i = digits.length() - 1; i >= 0; i--) {
      int d = digits.charAt(i) - '0';
      if (twice) {
        d *= 2;
        if (d > 9) {
          d -= 9;
        }
      }
      sum += d;
      twice = !twice;
    }
    return (10 - sum % 10) % 10;
  }
}
