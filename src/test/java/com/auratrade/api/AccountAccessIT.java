package com.auratrade.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.paperbroker.PaperTradingService;
import com.auratrade.platform.security.AppUserRepository;
import com.auratrade.platform.security.Role;
import com.auratrade.platform.security.TestSessions;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Who may act on which account (ADR 0079 slice 2). Walks every account-scoped endpoint as a second
 * account user and expects 404, so a new endpoint without the access check fails here.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AccountAccessIT extends PostgresIntegrationTest {

  static final String PASSWORD = "access test password";

  /** Account-scoped paths with ids, and endpoints that only the owner may call (403 instead). */
  static final Pattern ACCOUNT_SCOPED = Pattern.compile("^/api/v1/paper/.*\\{[a-zA-Z]+}.*");

  static final Set<String> OWNER_ONLY =
      Set.of("/api/v1/paper/accounts/{id}/process", "/api/v1/paper/accounts/{id}/clone");

  @Value("${local.server.port}")
  int port;

  @Autowired AppUserRepository users;
  @Autowired JdbcClient jdbc;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  RequestMappingHandlerMapping mappings;

  long holder;
  long account;
  long order;
  long review;
  long instrument;
  TestSessions.Browser asHolder;
  TestSessions.Browser asOther;
  TestSessions.Browser asOwner;

  @BeforeEach
  void setUp() throws Exception {
    String tag = Long.toString(System.nanoTime() % 1_000_000);
    long owner = TestSessions.createUser(users, "o" + tag, PASSWORD, Role.OWNER, false);
    holder = TestSessions.createUser(users, "h" + tag, PASSWORD, Role.ACCOUNT_USER, false);
    TestSessions.createUser(users, "x" + tag, PASSWORD, Role.ACCOUNT_USER, false);
    String first11 =
        "INE%06dA01".formatted(900000 + Integer.parseInt(tag) % 99999).substring(0, 11);
    instrument =
        jdbc.sql(
                """
                insert into instrument (exchange, segment, trading_symbol, series,
                                        instrument_type, name, isin, tick_size, lot_size,
                                        first_seen_on, last_seen_on)
                values ('NSE', 'EQ', :s, 'EQ', 'EQ', :s, :isin, 0.05, 1,
                        '2026-11-02', '2026-11-02')
                returning id
                """)
            .param("s", "ACC" + tag)
            .param("isin", first11 + checkDigit(first11))
            .query(Long.class)
            .single();
    account =
        jdbc.sql(
                """
                insert into paper_account (name, screen, initial_capital, cash, max_positions,
                    risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                    slippage_bps, go_live_criteria, started_on, created_at, holder_user_id)
                values (:n, 'relative-strength-leaders', 1000000, 1000000, 10, 0.01, 0.2, 3, 120,
                    true, 5, 'test only', '2026-11-02', now(), :h)
                returning id
                """)
            .param("n", "access-" + tag)
            .param("h", holder)
            .query(Long.class)
            .single();
    order = order("APPROVED", PaperTradingService.AUTONOMOUS);
    review =
        jdbc.sql(
                """
                insert into paper_review (account_id, instrument_id, symbol, kind, session_date,
                    previous_close, open_price, gap, detail, status, created_at)
                values (:a, :i, 'X', 'POSSIBLE_CORPORATE_ACTION', '2026-11-02', 100, 50, -0.5,
                    'test', 'OPEN', now())
                returning id
                """)
            .param("a", account)
            .param("i", instrument)
            .query(Long.class)
            .single();
    asHolder = signIn("h" + tag);
    asOther = signIn("x" + tag);
    asOwner = signIn("o" + tag);
    assertThat(owner).isPositive();
  }

  @Test
  void intelligenceTraceInventoryAndDetailAreOwnerOnly() throws Exception {
    String inventory = "/api/v1/operations/intelligence/traces";
    String detail = inventory + "/18979ada-470d-4b9e-9a98-a69f7be99800";
    assertThat(asHolder.get(inventory).statusCode()).isEqualTo(403);
    assertThat(asHolder.get(detail).statusCode()).isEqualTo(403);
    assertThat(asOwner.get(inventory + "?day=2026-12-08").statusCode()).isEqualTo(200);
    assertThat(asOwner.get(detail).statusCode()).isEqualTo(404);
  }

  @Test
  void specialistValidationIsOwnerOnlyAndRequiresQualifiedDispatch() throws Exception {
    String path = "/api/v1/operations/intelligence/specialist-validation";
    assertThat(asHolder.get(path).statusCode()).isEqualTo(403);
    assertThat(asHolder.postJson(path, "{\"enabled\":true}").statusCode()).isEqualTo(403);
    var status = asOwner.get(path);
    assertThat(status.statusCode()).isEqualTo(200);
    assertThat(status.body()).contains("\"enabled\":false", "\"available\":false");
    assertThat(asOwner.postJson(path, "{}").statusCode()).isEqualTo(400);
    assertThat(asOwner.postJson(path, "{\"enabled\":true}").statusCode()).isEqualTo(409);
    assertThat(asOwner.postJson(path, "{\"enabled\":false}").statusCode()).isEqualTo(200);
  }

  @Test
  void anotherAccountUserGets404OnEveryAccountScopedEndpoint() throws Exception {
    List<String> checked = new ArrayList<>();
    for (var entry : mappings.getHandlerMethods().entrySet()) {
      Set<RequestMethod> methods = entry.getKey().getMethodsCondition().getMethods();
      for (String pattern : entry.getKey().getPatternValues()) {
        if (!ACCOUNT_SCOPED.matcher(pattern).matches()) {
          continue;
        }
        String path = fill(pattern);
        for (RequestMethod m : methods.isEmpty() ? Set.of(RequestMethod.GET) : methods) {
          var r = call(asOther, m, path);
          int expected = OWNER_ONLY.contains(pattern) ? 403 : 404;
          assertThat(r.statusCode())
              .as("%s %s as another account user", m, pattern)
              .isEqualTo(expected);
          checked.add(m + " " + pattern);
        }
      }
    }
    assertThat(checked).hasSizeGreaterThanOrEqualTo(15);

    // The bulk decision has no id in its path: an order of another account is 404 there too.
    var bulk =
        asOther.postJson(
            "/api/v1/paper/orders/decide",
            "{\"orderIds\":[" + order + "],\"approve\":true,\"note\":\"\"}");
    assertThat(bulk.statusCode()).isEqualTo(404);
    // And the account list leaves it out.
    assertThat(asOther.get("/api/v1/paper/accounts").body())
        .doesNotContain("\"id\":" + account + ",");
  }

  @Test
  void theHolderAndTheOwnerSeeTheAccount() throws Exception {
    assertThat(asHolder.get("/api/v1/paper/accounts/" + account).statusCode()).isEqualTo(200);
    assertThat(asHolder.get("/api/v1/paper/accounts").body()).contains("\"id\":" + account + ",");
    assertThat(asOwner.get("/api/v1/paper/accounts/" + account).statusCode()).isEqualTo(200);
    assertThat(asHolder.get("/api/v1/owner/accounts").statusCode()).isEqualTo(403);
    assertThat(asHolder.get("/dev/jobs/runs").statusCode()).isEqualTo(403);
  }

  @Test
  void executionPolicyAndPreviewAreOwnerOnly() throws Exception {
    String path = "/api/v1/owner/accounts/" + account + "/execution-policy";
    String change =
        """
        {"tradingStyle":"INTRADAY","entrySource":"RECOMMENDATION_PREVIEW","expectedRevision":0}
        """;
    for (var browser : List.of(asHolder, asOther)) {
      assertThat(browser.get(path).statusCode()).isEqualTo(403);
      assertThat(browser.postJson(path, change).statusCode()).isEqualTo(403);
      assertThat(browser.postJson(path + "/preview", "{}").statusCode()).isEqualTo(403);
    }
    var before = asOwner.get(path);
    assertThat(before.statusCode()).isEqualTo(200);
    assertThat(before.body()).contains("LEGACY_SCREEN", "SWING", "\"revision\":0");
    // The fixture contains an approved order; a valid owner request must still be rejected.
    assertThat(asOwner.postJson(path, change).statusCode()).isEqualTo(409);
    assertThat(asOwner.get(path).body()).contains("\"revision\":0", "LEGACY_SCREEN");
    assertThat(asOwner.postJson(path + "/preview", "{}").statusCode()).isEqualTo(409);
  }

  @Test
  void turningThePlatformSwitchOffTurnsAccountsOffRevertsAutomaticApprovalsAndTellsHolders()
      throws Exception {
    assertThat(asOwner.postJson("/api/v1/owner/autonomy", "{\"enabled\":true}").statusCode())
        .isEqualTo(200);
    var on = asHolder.postJson(autonomy(), "{\"enabled\":true,\"note\":\"try it\"}");
    assertThat(on.statusCode()).isEqualTo(200);
    assertThat(on.body()).contains("\"autonomous\":true");

    assertThat(asOwner.postJson("/api/v1/owner/autonomy", "{\"enabled\":false}").statusCode())
        .isEqualTo(200);

    assertThat(asHolder.get(autonomy()).body())
        .contains("\"platformEnabled\":false", "\"accountEnabled\":false");
    Map<String, Object> o =
        jdbc.sql("select status, decided_by, status_note from paper_order where id = :id")
            .param("id", order)
            .query()
            .singleRow();
    assertThat(o.get("status")).isEqualTo("PROPOSED");
    assertThat(o.get("decided_by")).isNull();
    var inbox = asHolder.get("/api/v1/notifications");
    assertThat(inbox.body())
        .contains("PLATFORM_AUTONOMY_OFF")
        .contains("1 order approved automatically is back to proposed");
    // Locked while the platform switch is off.
    assertThat(asHolder.postJson(autonomy(), "{\"enabled\":true}").statusCode()).isEqualTo(409);

    // On again: nothing turns on by itself, the holder is told.
    asOwner.postJson("/api/v1/owner/autonomy", "{\"enabled\":true}");
    assertThat(asHolder.get(autonomy()).body()).contains("\"autonomous\":false");
    assertThat(asHolder.get("/api/v1/notifications").body()).contains("PLATFORM_AUTONOMY_ON");
    asOwner.postJson("/api/v1/owner/autonomy", "{\"enabled\":false}");
  }

  @Test
  void theOwnerCreatesAUserWithAOneTimePasswordAndAssignsAnAccount() throws Exception {
    String name = "new" + (System.nanoTime() % 100000);
    var created =
        asOwner.postJson(
            "/api/v1/owner/users",
            "{\"username\":\""
                + name
                + "\",\"displayName\":\"New Person\",\"role\":\"ACCOUNT_USER\"}");
    assertThat(created.statusCode()).isEqualTo(201);
    Matcher pw = Pattern.compile("\"oneTimePassword\":\"([a-z0-9-]+)\"").matcher(created.body());
    assertThat(pw.find()).isTrue();
    Matcher id = Pattern.compile("\"user\":\\{\"id\":(\\d+)").matcher(created.body());
    assertThat(id.find()).isTrue();

    // The account trades on its own before the handover.
    jdbc.sql("update autonomy_master set enabled = true, changed_by = 'test', changed_at = now()")
        .update();
    jdbc.sql(
            """
            insert into paper_account_autonomy (account_id, enabled, changed_at, changed_by, note)
            values (:a, true, now(), 'test', null)
            on conflict (account_id) do update set enabled = true
            """)
        .param("a", account)
        .update();

    var assigned =
        asOwner.postJson(
            "/api/v1/owner/accounts/" + account + "/holder", "{\"userId\":" + id.group(1) + "}");
    assertThat(assigned.statusCode()).isEqualTo(200);

    // The handover switched autonomy off, and the previous holder was told.
    assertThat(
            jdbc.sql("select enabled from paper_account_autonomy where account_id = :a")
                .param("a", account)
                .query(Boolean.class)
                .single())
        .isFalse();
    assertThat(asHolder.get("/api/v1/notifications").body()).contains("ACCOUNT_UNASSIGNED");
    jdbc.sql("update autonomy_master set enabled = false, changed_by = 'test', changed_at = now()")
        .update();

    // Giving it to the same user again changes and records nothing.
    int holderRows =
        jdbc.sql(
                "select count(*) from audit_event where action = 'ACCOUNT_HOLDER_SET'"
                    + " and account_id = :a")
            .param("a", account)
            .query(Integer.class)
            .single();
    asOwner.postJson(
        "/api/v1/owner/accounts/" + account + "/holder", "{\"userId\":" + id.group(1) + "}");
    assertThat(
            jdbc.sql(
                    "select count(*) from audit_event where action = 'ACCOUNT_HOLDER_SET'"
                        + " and account_id = :a")
                .param("a", account)
                .query(Integer.class)
                .single())
        .isEqualTo(holderRows);

    var newcomer = new TestSessions.Browser(port);
    assertThat(newcomer.signIn(name, pw.group(1)).statusCode()).isEqualTo(204);
    assertThat(newcomer.get("/api/v1/paper/accounts/" + account).statusCode()).isEqualTo(403);
    newcomer.postJson(
        "/api/v1/auth/password",
        "{\"currentPassword\":\"" + pw.group(1) + "\",\"newPassword\":\"a fresh pass phrase\"}");
    assertThat(newcomer.get("/api/v1/paper/accounts/" + account).statusCode()).isEqualTo(200);
    assertThat(newcomer.get("/api/v1/notifications").body()).contains("ACCOUNT_ASSIGNED");
    // The previous holder lost it.
    assertThat(asHolder.get("/api/v1/paper/accounts/" + account).statusCode()).isEqualTo(404);
  }

  /** ISIN check digit: letters to numbers (A=10), then Luhn from the right. */
  private static int checkDigit(String first11) {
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

  private String autonomy() {
    return "/api/v1/paper/accounts/" + account + "/autonomy";
  }

  private long order(String status, String by) {
    return jdbc.sql(
            """
            insert into paper_order (account_id, instrument_id, symbol, side, quantity, reason,
                signal_date, fill_date, status, decided_at, decided_by, created_at)
            values (:a, :i, 'X', 'BUY', 10, 'ENTRY', '2026-11-02', '2026-11-03', :st, now(), :by,
                now())
            returning id
            """)
        .param("a", account)
        .param("i", instrument)
        .param("st", status)
        .param("by", by)
        .query(Long.class)
        .single();
  }

  private TestSessions.Browser signIn(String username) throws Exception {
    var b = new TestSessions.Browser(port);
    assertThat(b.signIn(username, PASSWORD).statusCode()).isEqualTo(204);
    return b;
  }

  private String fill(String pattern) {
    String p =
        pattern
            .replace("/accounts/{id}", "/accounts/" + account)
            .replace("/accounts/{accountId}", "/accounts/" + account)
            .replace("/orders/{id}", "/orders/" + order)
            .replace("/reviews/{id}", "/reviews/" + review)
            .replace("{instrumentId}", Long.toString(instrument));
    if (p.contains("{")) {
      throw new AssertionError(
          "New account-scoped endpoint " + pattern + ": teach AccountAccessIT its ids");
    }
    return p;
  }

  private static HttpResponse<String> call(TestSessions.Browser b, RequestMethod m, String path)
      throws Exception {
    return switch (m) {
      case GET -> b.get(path);
      case POST -> b.postJson(path, "{}");
      case DELETE -> b.delete(path);
      default -> throw new AssertionError("unexpected method " + m + " " + path);
    };
  }
}
