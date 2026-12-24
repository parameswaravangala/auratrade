package com.auratrade.omegabridge;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.platform.security.AppUserRepository;
import com.auratrade.platform.security.Role;
import com.auratrade.platform.security.TestSessions;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The signed endpoint over real HTTP and PostgreSQL, with this test signing as Omega. No fixture
 * account is configured, so this is also the proof that a recommendation stays research-only.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "auratrade.omega.link.enabled=true",
      "auratrade.omega.link.key-id=auratrade-test",
      "auratrade.omega.link.peer-key-id=omega-test",
      "auratrade.omega.link.from=2018-01-01",
      "auratrade.omega.link.to=2018-12-31",
      "auratrade.omega.link.sectors.SYN01=SECA",
      "auratrade.omega.link.sectors.SYN02=SECB",
      "auratrade.omega.link.sectors.SYN03=SECC",
      "auratrade.omega.link.sectors.SYN04=SECD"
    })
class OmegaLinkIT extends PostgresIntegrationTest {

  private static final KeyPair OMEGA = pair();
  private static final KeyPair AURATRADE = pair();
  private static final String NONE = "none";

  @Value("${local.server.port}")
  int port;

  @Autowired JdbcClient jdbc;
  @Autowired AppUserRepository users;

  @DynamicPropertySource
  static void keys(DynamicPropertyRegistry registry) throws IOException {
    Path dir = Files.createTempDirectory("omega-link");
    dir.toFile().deleteOnExit();
    registry.add(
        "auratrade.omega.link.private-key",
        () -> write(dir, "a.pem", AURATRADE.getPrivate().getEncoded()));
    registry.add(
        "auratrade.omega.link.peer-public-key",
        () -> write(dir, "o.pub", OMEGA.getPublic().getEncoded()));
  }

  @BeforeEach
  void empty() {
    jdbc.sql(
            "truncate omega_recommendation, omega_top10_forecast, omega_news_watch, omega_news_picks,"
                + " omega_live_list, omega_share_news, omega_self_review,"
                + " omega_breaking_news, omega_link_inbox, omega_link_outbox, omega_link_nonce,"
                + " omega_link_observed, omega_link_reconciliation")
        .update();
    jdbc.sql("update omega_link_stream set next_seq = 1").update();
    jdbc.sql("delete from omega_link_track").update();
  }

  @Test
  void onlyAFreshUnalteredRequestFromOmegaIsAnswered() throws Exception {
    byte[] good = request("PULL", nonce(), Instant.now(), OMEGA.getPrivate(), pull());
    HttpResponse<byte[]> reply = post(good);
    assertThat(reply.statusCode()).isEqualTo(200);
    String text = new String(good, StandardCharsets.US_ASCII);
    String nonce = OmegaEnvelope.text(OmegaEnvelope.parse(text), "nonce");
    OmegaEnvelope answer =
        OmegaEnvelope.open(
            reply.body(),
            "auratrade",
            "omega",
            "auratrade-test",
            AURATRADE.getPublic(),
            Instant.now(),
            Duration.ofMinutes(1));
    assertThat(answer.type()).isEqualTo("PULL_REPLY");
    assertThat(answer.nonce()).as("bound to this request").isEqualTo(nonce);

    assertThat(post(good).statusCode()).as("replayed").isEqualTo(401);
    assertThat(
            post(text.replace("\"after\":\"0\"", "\"after\":\"1\"")
                    .getBytes(StandardCharsets.US_ASCII))
                .statusCode())
        .as("altered")
        .isEqualTo(401);
    assertThat(post((text + " ").getBytes(StandardCharsets.US_ASCII)).statusCode())
        .as("not canonical")
        .isEqualTo(401);
    assertThat(
            post(request("PULL", nonce(), Instant.now(), AURATRADE.getPrivate(), pull()))
                .statusCode())
        .as("signed by another key")
        .isEqualTo(401);
    assertThat(
            post(request(
                    "PULL", nonce(), Instant.now().minusSeconds(900), OMEGA.getPrivate(), pull()))
                .statusCode())
        .as("stale")
        .isEqualTo(401);
    assertThat(
            post(request("ORDER", nonce(), Instant.now(), OMEGA.getPrivate(), Map.of()))
                .statusCode())
        .as("unknown request")
        .isEqualTo(401);
    assertThat(post(new byte[0]).statusCode()).as("empty").isEqualTo(401);
    HttpResponse<byte[]> refused = post("[]".getBytes(StandardCharsets.US_ASCII));
    assertThat(refused.statusCode()).isEqualTo(401);
    assertThat(refused.body()).as("the reason is not told to the caller").isEmpty();
  }

  @Test
  void anUnqualifiedRecommendationIsRecordedAndNeverBecomesAnOrder() throws Exception {
    long orders = count("select count(*) from paper_order");
    Map<String, Object> enter = recommendation("ENTER", "SYN01", NONE, "d1");
    String id = (String) enter.get("recommendation_id");
    assertThat(deliver(message(1, "ENTER", id, enter))).containsEntry("1", "STORED");
    assertThat(state(id)).isEqualTo("RESEARCH_ONLY");
    assertThat(count("select count(*) from paper_order")).isEqualTo(orders);
    assertThat(one("select payload from omega_link_outbox where type = 'FEEDBACK'"))
        .contains(
            "\"state\":\"REJECTED\"",
            "\"provenance\":\"RESEARCH\"",
            "\"reason\":\"UNQUALIFIED\"",
            id);
    deliver(message(2, "INVALIDATE", id, recommendation("INVALIDATE", "SYN01", id, "d2")));
    assertThat(state(id)).isEqualTo("INVALIDATED");
    assertThat(count("select count(*) from omega_link_outbox where type = 'FEEDBACK'"))
        .as("one end per recommendation")
        .isEqualTo(1);
  }

  @Test
  void messagesAreAppliedOnceAndInOrderWhateverTheDeliveryOrder() throws Exception {
    Map<String, Object> enter = recommendation("ENTER", "SYN02", NONE, "d1");
    String id = (String) enter.get("recommendation_id");
    Map<String, Object> first = message(1, "ENTER", id, enter);
    Map<String, Object> second =
        message(2, "INVALIDATE", id, recommendation("INVALIDATE", "SYN02", id, "d2"));
    assertThat(deliver(second)).containsEntry("2", "STORED");
    assertThat(count("select count(*) from omega_recommendation")).as("held by the gap").isZero();
    assertThat(deliver(first)).containsEntry("1", "STORED");
    assertThat(state(id)).isEqualTo("INVALIDATED");
    assertThat(deliver(second, first))
        .containsEntry("1", "DUPLICATE")
        .containsEntry("2", "DUPLICATE");
    assertThat(count("select count(*) from omega_link_inbox")).isEqualTo(2);
    assertThat(deliver(message(2, "ENTER", id, enter)))
        .as("another message under a used number")
        .containsEntry("2", "SEQUENCE_CONFLICT");
    Map<String, Object> altered = new TreeMap<>(message(3, "ENTER", id, enter));
    altered.put("payload", recommendation("ENTER", "SYN03", NONE, "d1"));
    assertThat(deliver(altered)).containsEntry("3", "ID_MISMATCH");
  }

  @Test
  void aBadMessageIsADeadLetterThatTheOwnerCanReplayAndTheNextOneStillApplies() throws Exception {
    Map<String, Object> unknown = recommendation("ENTER", "NOPE", NONE, "d1");
    String bad = (String) unknown.get("recommendation_id");
    Map<String, Object> enter = recommendation("ENTER", "SYN03", NONE, "d2");
    String good = (String) enter.get("recommendation_id");
    deliver(
        message(1, "ENTER", bad, unknown),
        message(2, "ORDER", bad, Map.of("symbol", "SYN03")),
        message(3, "ENTER", good, enter));
    assertThat(
            jdbc.sql("select coalesce(reason, 'none') from omega_link_inbox order by seq")
                .query(String.class)
                .list())
        .containsExactly("UNKNOWN_SYMBOL", "TYPE", NONE);
    assertThat(state(good)).isEqualTo("RESEARCH_ONLY");

    var visitor = new TestSessions.Browser(port);
    assertThat(visitor.get("/api/v1/owner/omega-link/dead-letters").statusCode()).isEqualTo(401);
    String user = "link-user-" + System.nanoTime();
    TestSessions.createUser(users, user, "link password", Role.ACCOUNT_USER, false);
    visitor.signIn(user, "link password");
    assertThat(visitor.get("/api/v1/owner/omega-link/recommendations").statusCode()).isEqualTo(403);
    String name = "link-owner-" + System.nanoTime();
    TestSessions.createUser(users, name, "link password", Role.OWNER, false);
    var owner = new TestSessions.Browser(port);
    owner.signIn(name, "link password");
    assertThat(owner.get("/api/v1/owner/omega-link/dead-letters").body())
        .contains("UNKNOWN_SYMBOL", "TYPE");
    assertThat(owner.postJson("/api/v1/owner/omega-link/dead-letters/in/1/replay", "{}").body())
        .as("the cause is still there")
        .contains("UNKNOWN_SYMBOL");
    assertThat(
            owner.postJson("/api/v1/owner/omega-link/dead-letters/in/3/replay", "{}").statusCode())
        .as("not a dead letter")
        .isEqualTo(409);
    // A cause that has gone: the same stored message now applies, once.
    jdbc.sql(
            "update omega_link_inbox set status = 'DEAD', reason = 'PROCESSING_FAILED' where seq = 3")
        .update();
    jdbc.sql("delete from omega_recommendation").update();
    assertThat(
            owner.postJson("/api/v1/owner/omega-link/dead-letters/in/3/replay", "{}").statusCode())
        .isEqualTo(200);
    assertThat(state(good)).isEqualTo("RESEARCH_ONLY");
    assertThat(owner.get("/api/v1/owner/omega-link/trace/" + good).body())
        .contains("ENTER", "FEEDBACK");
  }

  @Test
  void trackAStaysTrackA() throws Exception {
    // A Track B recommendation, or a daily forecast, is refused here before it has any effect.
    Map<String, Object> enter = new TreeMap<>(recommendation("ENTER", "SYN01", NONE, "d1"));
    enter.put("provenance", TrackB.PROVENANCE);
    String id = (String) enter.get("recommendation_id");
    deliver(message(1, "ENTER", id, enter), message(2, "TOP10_FORECAST", id, Map.of("a", "b")));
    assertThat(
            jdbc.sql("select reason from omega_link_inbox order by seq").query(String.class).list())
        .containsExactly("TRACK", "TRACK");
    assertThat(count("select count(*) from omega_recommendation")).isZero();
    assertThat(one("select track from omega_link_track")).isEqualTo("A");
    // A database that belongs to Track B gives a Track A link nothing.
    jdbc.sql("update omega_link_track set track = 'B'").update();
    assertThat(
            post(request("PULL", nonce(), Instant.now(), OMEGA.getPrivate(), pull())).statusCode())
        .isEqualTo(401);
  }

  @Test
  void aLateRecommendationExpiresAndReconciliationNamesADifference() throws Exception {
    Map<String, Object> enter = new TreeMap<>(recommendation("ENTER", "SYN04", NONE, "d1"));
    enter.put("valid_until", OmegaEnvelope.iso(Instant.now().minusSeconds(60)));
    String id = (String) enter.get("recommendation_id");
    Map<String, Object> m = message(1, "ENTER", id, enter);
    deliver(m);
    assertThat(state(id)).isEqualTo("EXPIRED");
    long sent = count("select next_seq - 1 from omega_link_stream where name = 'OUT'");
    String received =
        OmegaEnvelope.digest(
            jdbc.sql("select message_id from omega_link_outbox order by seq")
                .query(String.class)
                .list());
    Map<String, Object> snapshot =
        new TreeMap<>(
            Map.of(
                "received_next",
                Long.toString(sent + 1),
                "received_digest",
                received,
                "sent_last",
                "1",
                "sent_digest",
                OmegaEnvelope.digest(List.of((String) m.get("id"))),
                "undelivered",
                "0",
                "positions",
                Map.of()));
    assertThat(call("RECONCILE", snapshot)).containsEntry("status", "MATCHED");
    snapshot.put("positions", Map.of("ff".repeat(32), "OPEN"));
    assertThat(call("RECONCILE", snapshot)).containsEntry("status", "MISMATCH");
    snapshot.put("sent_digest", "00".repeat(32));
    assertThat((String) call("RECONCILE", snapshot).get("issues")).contains("SENT_MESSAGES_DIFFER");
  }

  // ---------------------------------------------------------------- this test as Omega

  private static Map<String, Object> pull() {
    return Map.of("after", "0", "results", Map.of());
  }

  static Map<String, Object> recommendation(
      String action, String symbol, String parent, String decision) {
    Map<String, Object> b = new TreeMap<>();
    b.put("schema", "omega.cognition.paper-recommendation");
    b.put("version", "1");
    b.put("action", action);
    b.put("side", "LONG");
    b.put("symbol", symbol);
    b.put("weight", "0.10000000");
    b.put("horizon_sessions", "5");
    b.put("decision_id", decision);
    b.put("decision_trace", "trace");
    b.put("created_at", OmegaEnvelope.iso(Instant.now()));
    b.put(
        "valid_until",
        action.equals("ENTER") ? OmegaEnvelope.iso(Instant.now().plus(Duration.ofDays(4))) : NONE);
    b.put("model_version", "test");
    b.put("world_version", "test");
    b.put("policy_sha256", "test");
    b.put("reason", "synthetic");
    b.put("parent_id", parent);
    b.put("provenance", "SYNTHETIC");
    b.put("label", "SYNTHETIC / NOT SCIENTIFICALLY VALIDATED");
    b.put("evaluator", "NOT_RUN");
    b.put("paper_only", "true");
    b.put(
        "recommendation_id",
        OmegaEnvelope.digest(List.of("recommendation", action, decision, parent, symbol)));
    return b;
  }

  static Map<String, Object> message(
      long seq, String type, String correlation, Map<String, Object> payload) {
    return Map.of(
        "id", OmegaEnvelope.messageId(type, correlation, NONE, payload),
        "seq", Long.toString(seq),
        "type", type,
        "correlation_id", correlation,
        "causation_id", NONE,
        "created_at", OmegaEnvelope.iso(Instant.now()),
        "payload", payload);
  }

  @SafeVarargs
  private Map<String, Object> deliver(Map<String, Object>... messages) throws Exception {
    Map<String, Object> batch = new LinkedHashMap<>();
    for (int i = 0; i < messages.length; i++) {
      batch.put(String.format("%05d", i), messages[i]);
    }
    return OmegaEnvelope.map(call("DELIVER", Map.of("messages", batch)), "receipts");
  }

  private Map<String, Object> call(String type, Map<String, Object> payload) throws Exception {
    HttpResponse<byte[]> r =
        post(request(type, nonce(), Instant.now(), OMEGA.getPrivate(), payload));
    assertThat(r.statusCode()).isEqualTo(200);
    return OmegaEnvelope.open(
            r.body(),
            "auratrade",
            "omega",
            "auratrade-test",
            AURATRADE.getPublic(),
            Instant.now(),
            Duration.ofMinutes(1))
        .payload();
  }

  private static byte[] request(
      String type, String nonce, Instant at, PrivateKey key, Map<String, Object> payload) {
    return OmegaEnvelope.seal(type, nonce, "omega", "auratrade", "omega-test", key, at, payload);
  }

  private HttpResponse<byte[]> post(byte[] body) throws Exception {
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + port + "/api/v1/omega-link/exchange"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build(),
            HttpResponse.BodyHandlers.ofByteArray());
  }

  static String nonce() {
    byte[] b = new byte[32];
    new java.security.SecureRandom().nextBytes(b);
    return HexFormat.of().formatHex(b);
  }

  private String state(String id) {
    return jdbc.sql("select state from omega_recommendation where recommendation_id = :id")
        .param("id", id)
        .query(String.class)
        .single();
  }

  private String one(String sql) {
    return jdbc.sql(sql).query(String.class).single();
  }

  private long count(String sql) {
    return jdbc.sql(sql).query(Long.class).single();
  }

  static KeyPair pair() {
    try {
      return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Raw base64 DER is accepted like PEM; owner-only where the file system has permissions. */
  static String write(Path dir, String name, byte[] der) {
    try {
      Path f = Files.writeString(dir.resolve(name), Base64.getEncoder().encodeToString(der));
      f.toFile().deleteOnExit();
      if (Files.getFileStore(f).supportsFileAttributeView("posix")) {
        Files.setPosixFilePermissions(
            f, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
      }
      return f.toString();
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }
}
