package com.auratrade.omegabridge;

import com.auratrade.marketdata.EodCandleJob;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.omegabridge.OmegaEnvelope.Refused;
import com.auratrade.paperbroker.PaperRepository;
import com.auratrade.paperbroker.PaperTradingService;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * AuraTrade's end of the Omega link: a durable outbox and inbox behind one signed endpoint.
 *
 * <p>Omega makes every request, so all work here happens inside a request and needs no timer. A
 * message is acknowledged once it is stored. Stored messages are applied in sequence, each in its
 * own transaction; a gap holds the later ones. AuraTrade keeps account risk, portfolio and paper
 * execution: a recommendation is untrusted input that at most becomes a proposal a person decides.
 *
 * <p>No recommendation can be qualified yet, so each one is recorded as research-only, except for
 * the one labelled paper-test account named in the settings.
 */
@Service
class OmegaLinkService {

  private static final Logger log = LoggerFactory.getLogger(OmegaLinkService.class);
  private static final int SESSIONS_PER_PULL = 20;
  private static final int MAX_DELIVERED = 200;
  private static final int PAGE_BYTES = 3 << 20;
  private static final Set<String> INBOUND =
      Set.of(
          "ENTER",
          "EXIT",
          "INVALIDATE",
          "UPDATE",
          "EXPIRE",
          "ABSTENTION",
          "TOP10_FORECAST",
          "TOP10_OUTCOME",
          "NEWS_WATCH",
          "NEWS_PICKS",
          "LIVE_LIST",
          "SHARE_NEWS",
          "SELF_REVIEW",
          "BREAKING_NEWS");

  /** Types only a Track B database accepts. */
  private static final Set<String> TRACK_B_ONLY =
      Set.of(
          "TOP10_FORECAST",
          "TOP10_OUTCOME",
          "NEWS_WATCH",
          "NEWS_PICKS",
          "LIVE_LIST",
          "SHARE_NEWS",
          "SELF_REVIEW",
          "BREAKING_NEWS");

  private static final Set<String> MESSAGE_KEYS =
      Set.of("id", "seq", "type", "correlation_id", "causation_id", "created_at", "payload");
  private static final Set<String> RECOMMENDATION_KEYS =
      Set.of(
          "schema",
          "version",
          "action",
          "side",
          "symbol",
          "weight",
          "horizon_sessions",
          "decision_id",
          "decision_trace",
          "created_at",
          "valid_until",
          "model_version",
          "world_version",
          "policy_sha256",
          "reason",
          "parent_id",
          "provenance",
          "label",
          "evaluator",
          "paper_only",
          "recommendation_id");
  private static final Set<String> UPDATE_KEYS =
      Set.of(
          "recommendation_id",
          "revision",
          "symbol",
          "expected_residual",
          "low",
          "high",
          "world_version",
          "label");
  private static final Set<String> EXPIRE_KEYS =
      Set.of("recommendation_id", "symbol", "valid_until", "label");
  private static final Set<String> ABSTENTION_KEYS =
      Set.of("decision", "symbol", "reason", "objections", "decision_trace", "session", "label");

  record Counts(long pending, long settled, long dead) {}

  record Reconciliation(Instant checkedAt, String status, String issues) {}

  record Status(
      boolean enabled,
      String track,
      Long fixtureAccountId,
      LocalDate lastAllowedSession,
      Counts sent,
      Counts received,
      Instant lastSentAt,
      Instant lastReceivedAt,
      Reconciliation reconciliation,
      List<String> limits) {}

  record RecommendationView(
      String recommendationId,
      String type,
      String symbol,
      BigDecimal weight,
      Instant createdAt,
      Instant validUntil,
      String eligibility,
      String state,
      String reason,
      String omegaReason,
      Long entryOrderId,
      Long exitOrderId,
      String forecast) {}

  record TraceRow(
      String direction,
      long seq,
      String id,
      String type,
      String correlationId,
      String causationId,
      Instant createdAt,
      String status,
      String reason,
      String payload) {}

  private record Rec(
      String id,
      String messageId,
      String symbol,
      Long instrumentId,
      Instant validUntil,
      String eligibility,
      String state,
      String reason,
      Long accountId,
      Long entryOrderId,
      Long exitOrderId,
      String exitId,
      String exitMessageId,
      Instant invalidatedAt) {

    /** An account acted on it: the labelled test account, or the activated Track B account. */
    boolean traded() {
      return !"RESEARCH_ONLY".equals(eligibility);
    }
  }

  private final OmegaLinkProperties props;
  private final JdbcClient jdbc;
  private final TransactionTemplate tx;
  private final Clock clock;
  private final TradingCalendar calendar;
  private final JobRunRepository runs;
  private final PaperRepository paper;
  private final PaperTradingService trading;
  private final AuditLog audit;
  private final OmegaObservations observations;
  private final TrackB trackB;
  private final PrivateKey key;
  private final PublicKey peerKey;

  OmegaLinkService(
      OmegaLinkProperties props,
      JdbcClient jdbc,
      PlatformTransactionManager txm,
      Clock clock,
      TradingCalendar calendar,
      JobRunRepository runs,
      PaperRepository paper,
      PaperTradingService trading,
      MarketDataProvider provider,
      AuditLog audit,
      TrackB trackB) {
    this.trackB = trackB;
    this.props = props;
    this.jdbc = jdbc;
    this.tx = new TransactionTemplate(txm);
    this.clock = clock;
    this.calendar = calendar;
    this.runs = runs;
    this.paper = paper;
    this.trading = trading;
    this.audit = audit;
    this.observations = new OmegaObservations(jdbc, props, provider.name());
    if (props.enabled()) {
      try {
        requirePrivate(props.privateKey());
        this.key = OmegaHandoffService.loadPrivateKey(props.privateKey());
        this.peerKey = OmegaHandoffService.loadPublicKey(props.peerPublicKey());
      } catch (Exception e) {
        throw new IllegalStateException("auratrade.omega.link: cannot use the configured keys", e);
      }
    } else {
      this.key = null;
      this.peerKey = null;
    }
  }

  /** Where the file system has POSIX permissions, a signing key others can read is refused. */
  private static void requirePrivate(Path file) throws java.io.IOException {
    if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
      for (PosixFilePermission p : Files.getPosixFilePermissions(file)) {
        if (!p.name().startsWith("OWNER_")) {
          throw new java.io.IOException("the private key is readable by others");
        }
      }
    }
  }

  boolean enabled() {
    return props.enabled();
  }

  // ---------------------------------------------------------------- the signed exchange

  byte[] exchange(byte[] raw) {
    Instant now = clock.instant();
    OmegaEnvelope in =
        OmegaEnvelope.open(
            raw,
            OmegaEnvelope.OMEGA,
            OmegaEnvelope.AURATRADE,
            props.peerKeyId(),
            peerKey,
            now,
            props.maxSkew());
    requireTrack();
    // One use only, and committed before any effect, so a captured request cannot be replayed.
    jdbc.sql("delete from omega_link_nonce where seen_at < :old")
        .param("old", Timestamp.from(now.minus(props.maxSkew().multipliedBy(4))))
        .update();
    if (jdbc.sql("insert into omega_link_nonce values (:n, :at) on conflict do nothing")
            .param("n", in.nonce())
            .param("at", Timestamp.from(now))
            .update()
        != 1) {
      throw new Refused("REPLAYED");
    }
    Map<String, Object> reply =
        switch (in.type()) {
          case "PULL" -> pull(in.payload());
          case "DELIVER" -> deliver(in.payload(), in.nonce());
          case "RECONCILE" -> reconcile(in.payload());
          default -> throw new Refused("TYPE");
        };
    return OmegaEnvelope.seal(
        in.type() + "_REPLY",
        in.nonce(),
        OmegaEnvelope.AURATRADE,
        OmegaEnvelope.OMEGA,
        props.keyId(),
        key,
        clock.instant(),
        reply);
  }

  private Map<String, Object> pull(Map<String, Object> body) {
    long after = number(OmegaEnvelope.text(body, "after"));
    Map<String, Object> results = OmegaEnvelope.map(body, "results");
    Instant now = clock.instant();
    tx.executeWithoutResult(s -> {
      for (String seq : results.keySet()) {
        String result = OmegaEnvelope.text(results, seq);
        boolean accepted = result.equals("ACCEPTED");
        if (!accepted && !result.matches("REJECTED:[A-Z0-9_]{1,80}")) {
          throw new Refused("RESULT");
        }
        int changed =
            jdbc.sql(
                    """
                    update omega_link_outbox set status = :status, reason = :reason, settled_at = :at
                    where seq = :seq and status = 'PENDING'
                    """)
                .param("status", accepted ? "ACCEPTED" : "DEAD")
                .param("reason", accepted ? null : result.substring("REJECTED:".length()))
                .param("at", Timestamp.from(now))
                .param("seq", number(seq))
                .update();
        if (changed == 1 && !accepted) {
          log.error("Omega refused our message {}: {}", seq, result);
        }
      }
    });
    work();
    // Rows are never deleted, so an Omega store that was lost can be rebuilt from sequence 1.
    Map<String, Object> page = new TreeMap<>();
    int size = 0;
    for (TraceRow m :
        rows(
            "omega_link_outbox",
            "seq > :after order by seq limit :limit",
            Map.of("after", after, "limit", props.pageSize()))) {
      size += m.payload().length() + 600;
      if (!page.isEmpty() && size > PAGE_BYTES) {
        break;
      }
      page.put(
          String.format("%05d", page.size()),
          Map.of(
              "id", m.id(),
              "seq", Long.toString(m.seq()),
              "type", m.type(),
              "correlation_id", m.correlationId(),
              "causation_id", m.causationId(),
              "created_at", OmegaEnvelope.iso(m.createdAt()),
              "payload", OmegaEnvelope.parse(m.payload())));
    }
    if (!page.isEmpty()) {
      jdbc.sql("update omega_link_outbox set attempts = attempts + 1 where seq > :a and seq <= :b")
          .param("a", after)
          .param("b", after + page.size())
          .update();
    }
    return Map.of("messages", page);
  }

  private Map<String, Object> deliver(Map<String, Object> body, String nonce) {
    Map<String, Object> messages = OmegaEnvelope.map(body, "messages");
    if (messages.size() > MAX_DELIVERED) {
      throw new Refused("BATCH_SIZE");
    }
    Map<String, Object> receipts = new TreeMap<>();
    for (String k : new TreeMap<>(messages).keySet()) {
      Map<String, Object> m = OmegaEnvelope.map(messages, k);
      String seq = OmegaEnvelope.text(m, "seq");
      long n = number(seq);
      String receipt;
      try {
        receipt = tx.execute(s -> store(m, n, nonce));
      } catch (Refused e) {
        log.error("Omega message {} not stored: {}", seq, e.code());
        receipt = e.code();
      }
      receipts.put(seq, receipt);
    }
    work();
    return Map.of("receipts", receipts);
  }

  private String store(Map<String, Object> m, long seq, String nonce) {
    lock("IN");
    if (!m.keySet().equals(MESSAGE_KEYS)) {
      throw new Refused("MESSAGE_FIELDS");
    }
    String id = OmegaEnvelope.hex64(OmegaEnvelope.text(m, "id"));
    String type = OmegaEnvelope.text(m, "type");
    String correlation = OmegaEnvelope.hex64(OmegaEnvelope.text(m, "correlation_id"));
    String causation = OmegaEnvelope.text(m, "causation_id");
    Map<String, Object> payload = OmegaEnvelope.map(m, "payload");
    if (!id.equals(OmegaEnvelope.messageId(type, correlation, causation, payload))) {
      throw new Refused("ID_MISMATCH");
    }
    var known =
        jdbc.sql(
                "select seq, message_id from omega_link_inbox where seq = :seq or message_id = :id")
            .param("seq", seq)
            .param("id", id)
            .query((rs, n) -> rs.getLong(1) == seq && rs.getString(2).equals(id))
            .list();
    if (!known.isEmpty()) {
      if (known.equals(List.of(true))) {
        return "DUPLICATE";
      }
      throw new Refused("SEQUENCE_CONFLICT");
    }
    jdbc.sql(
            """
            insert into omega_link_inbox (seq, message_id, type, correlation_id, causation_id, payload,
                created_at, received_at, request_nonce)
            values (:seq, :id, :type, :correlation, :causation, :payload, :created, :now, :nonce)
            """)
        .param("seq", seq)
        .param("id", id)
        .param("type", type)
        .param("correlation", correlation)
        .param("causation", causation)
        .param("payload", OmegaCanonical.of(payload))
        .param(
            "created", Timestamp.from(OmegaEnvelope.instant(OmegaEnvelope.text(m, "created_at"))))
        .param("now", Timestamp.from(clock.instant()))
        .param("nonce", nonce)
        .update();
    return "STORED";
  }

  /** Everything that is due, safe to repeat after a crash at any point. */
  private void work() {
    applyInbox();
    publishObservations();
    followOrders();
  }

  // ---------------------------------------------------------------- inbox

  /** The one account a recommendation may reach, or 0. */
  private long account() {
    return props.trackB() ? trackB.account() : props.fixtureAccountId();
  }

  /** A reset operation holds that account (ADR 0090): messages stay stored and wait. */
  private boolean heldByReset() {
    long account = account();
    return account > 0 && trading.heldByReset(account);
  }

  /** The first exchange decides which track this database belongs to; it never changes. */
  private void requireTrack() {
    jdbc.sql("insert into omega_link_track values (1, :track, :at) on conflict do nothing")
        .param("track", props.track())
        .param("at", Timestamp.from(clock.instant()))
        .update();
    String pinned = jdbc.sql("select track from omega_link_track").query(String.class).single();
    if (!pinned.equals(props.track())) {
      log.error("This database belongs to Omega track {}, not {}", pinned, props.track());
      throw new Refused("CROSS_TRACK");
    }
  }

  private void applyInbox() {
    if (heldByReset()) {
      return;
    }
    while (true) {
      Boolean more = applyNext();
      if (!Boolean.TRUE.equals(more)) {
        return;
      }
    }
  }

  private Boolean applyNext() {
    long[] at = {0};
    try {
      return tx.execute(s -> {
        long next = lock("IN");
        TraceRow m =
            rows("omega_link_inbox", "seq = :seq", Map.of("seq", next)).stream()
                .findFirst()
                .orElse(null);
        if (m == null) {
          return false;
        }
        at[0] = next;
        apply(m);
        settleInbox(next, "APPLIED", null);
        advance("IN", next + 1);
        return true;
      });
    } catch (Refused e) {
      return bury(at[0], e.code());
    } catch (RuntimeException e) {
      if (at[0] == 0) {
        throw e;
      }
      log.error("Omega message {} could not be applied", at[0], e);
      int attempts =
          jdbc.sql(
                  "update omega_link_inbox set attempts = attempts + 1, reason = :r"
                      + " where seq = :seq returning attempts")
              .param("r", e.getClass().getSimpleName())
              .param("seq", at[0])
              .query(Integer.class)
              .single();
      // A failure that may pass is retried on Omega's next request; later messages wait for it.
      return attempts >= props.maxAttempts() && bury(at[0], "PROCESSING_FAILED");
    }
  }

  private boolean bury(long seq, String code) {
    log.error("Omega message {} is a dead letter: {}", seq, code);
    tx.executeWithoutResult(s -> {
      if (lock("IN") == seq) {
        settleInbox(seq, "DEAD", code);
        advance("IN", seq + 1);
      }
    });
    return true;
  }

  private void settleInbox(long seq, String status, String reason) {
    jdbc.sql(
            "update omega_link_inbox set status = :s, reason = :r, applied_at = :at where seq = :seq")
        .param("s", status)
        .param("r", reason)
        .param("at", Timestamp.from(clock.instant()))
        .param("seq", seq)
        .update();
  }

  /**
   * Applies one dead letter again, out of sequence. A late recommendation is judged by today's
   * rules, so an old one expires instead of trading. What Omega refused is Omega's decision and
   * cannot be replayed from here.
   */
  String replayDead(String direction, long seq, String by) {
    if (!props.enabled()) {
      throw new Refused("LINK_DISABLED");
    }
    if (!direction.equals("in")) {
      throw new Refused("REFUSED_BY_OMEGA");
    }
    tx.executeWithoutResult(s -> {
      lock("IN");
      TraceRow m =
          rows("omega_link_inbox", "seq = :seq and status = 'DEAD'", Map.of("seq", seq)).stream()
              .findFirst()
              .orElseThrow(() -> new Refused("NOT_A_DEAD_LETTER"));
      apply(m);
      settleInbox(seq, "APPLIED", "replayed by " + by);
      audit.record(
          by,
          "OMEGA_DEAD_LETTER_REPLAYED",
          "OMEGA_MESSAGE",
          seq,
          null,
          AuditLog.details("type", m.type(), "messageId", m.id(), "was", m.reason()));
    });
    return "APPLIED";
  }

  private void apply(TraceRow m) {
    if (!INBOUND.contains(m.type())) {
      throw new Refused("TYPE");
    }
    if (TRACK_B_ONLY.contains(m.type()) && !props.trackB()) {
      throw new Refused("TRACK");
    }
    Map<String, Object> body = OmegaEnvelope.parse(m.payload());
    switch (m.type()) {
      case "ENTER" -> enter(m, body);
      case "EXIT", "INVALIDATE" -> leave(m, body);
      case "UPDATE" -> update(m, body);
      case "EXPIRE" -> expire(m, body);
      case "TOP10_FORECAST" -> trackB.forecast(m.id(), m.correlationId(), receivedAt(m), body);
      case "TOP10_OUTCOME" -> trackB.outcome(m.id(), m.correlationId(), body);
      case "NEWS_WATCH" -> trackB.news(m.id(), m.correlationId(), receivedAt(m), body);
      case "NEWS_PICKS" -> trackB.newsPicks(m.id(), m.correlationId(), receivedAt(m), body);
      case "LIVE_LIST" -> trackB.liveList(m.id(), m.correlationId(), receivedAt(m), body);
      case "SHARE_NEWS" -> trackB.shareNews(m.id(), m.correlationId(), receivedAt(m), body);
      case "SELF_REVIEW" -> trackB.selfReview(m.id(), m.correlationId(), receivedAt(m), body);
      case "BREAKING_NEWS" -> trackB.breaking(m.id(), m.correlationId(), receivedAt(m), body);
      default -> {
        requireKeys(body, ABSTENTION_KEYS); // kept as evidence; there is nothing to do
        OmegaEnvelope.map(body, "objections");
      }
    }
  }

  private Instant receivedAt(TraceRow m) {
    return jdbc.sql("select received_at from omega_link_inbox where message_id = :id")
        .param("id", m.id())
        .query(Timestamp.class)
        .single()
        .toInstant();
  }

  private static void requireKeys(Map<String, Object> body, Set<String> keys) {
    if (!body.keySet().equals(keys)) {
      throw new Refused("PAYLOAD_FIELDS");
    }
  }

  private void requireRecommendation(TraceRow m, Map<String, Object> b) {
    requireKeys(b, RECOMMENDATION_KEYS);
    String root =
        OmegaEnvelope.text(b, m.type().equals("ENTER") ? "recommendation_id" : "parent_id");
    String id =
        OmegaEnvelope.digest(
            List.of(
                "recommendation",
                m.type(),
                OmegaEnvelope.text(b, "decision_id"),
                OmegaEnvelope.text(b, "parent_id"),
                OmegaEnvelope.text(b, "symbol")));
    if (!"omega.cognition.paper-recommendation".equals(b.get("schema"))
        || !"1".equals(b.get("version"))
        || !m.type().equals(b.get("action"))
        || !"LONG".equals(b.get("side"))
        || !"true".equals(b.get("paper_only"))
        || !id.equals(b.get("recommendation_id"))
        || !root.equals(m.correlationId())) {
      throw new Refused("RECOMMENDATION");
    }
    if (props.trackB() != TrackB.PROVENANCE.equals(b.get("provenance"))) {
      throw new Refused("TRACK");
    }
  }

  private void enter(TraceRow m, Map<String, Object> b) {
    requireRecommendation(m, b);
    String symbol = OmegaEnvelope.text(b, "symbol");
    if (!props.trackB() && !props.sectors().containsKey(symbol)) {
      throw new Refused("UNKNOWN_SYMBOL");
    }
    String text = OmegaEnvelope.text(b, "weight");
    if (!text.matches("[01]\\.[0-9]{8}")) {
      throw new Refused("WEIGHT");
    }
    BigDecimal weight = new BigDecimal(text);
    if (weight.signum() <= 0 || weight.compareTo(BigDecimal.ONE) > 0) {
      throw new Refused("WEIGHT");
    }
    Instant validUntil = OmegaEnvelope.instant(OmegaEnvelope.text(b, "valid_until"));
    if (find(m.correlationId()).isPresent()) {
      throw new Refused("RECOMMENDATION_CONFLICT");
    }
    Instant now = clock.instant();
    long account = account();
    // Nothing is qualified. In Track A only the labelled test account may act, and only on test
    // output; in Track B only the account its owner activated, as research paper trading.
    boolean traded =
        account > 0
            && (props.trackB()
                || trading.paperTestEligible(account) && "SYNTHETIC".equals(b.get("provenance")));
    String state;
    String reason;
    Long order = null;
    // The earlier of Omega's two times: a message made before a reset never trades after it,
    // however late it is delivered, retried or replayed.
    Instant issued = OmegaEnvelope.instant(OmegaEnvelope.text(b, "created_at"));
    if (m.createdAt().isBefore(issued)) {
      issued = m.createdAt();
    }
    if (now.isAfter(validUntil)) {
      state = "EXPIRED";
      reason = "arrived after its validity ended";
    } else if (!traded) {
      state = "RESEARCH_ONLY";
      reason = "not qualified: no strategy evidence supports trading it";
    } else if (trading.predatesReset(account, issued)) {
      state = "BLOCKED";
      reason = "issued before the account's last reset";
    } else {
      var proposal =
          trading.proposeExternalEntry(
              account,
              symbol,
              weight,
              (props.trackB() ? "TRACK B RESEARCH" : "SYNTHETIC FIXTURE")
                  + ", not qualified. Omega "
                  + m.correlationId().substring(0, 12));
      order = proposal.orderId();
      state = order == null ? "BLOCKED" : "PROPOSED";
      reason =
          order == null
              ? String.join("; ", proposal.blockers())
              : "waiting for a person's decision before the open";
    }
    jdbc.sql(
            """
            insert into omega_recommendation (recommendation_id, message_id, symbol, weight, created_at,
                valid_until, eligibility, state, reason, account_id, entry_order_id, instrument_id, updated_at)
            values (:id, :message, :symbol, :weight, :created, :valid, :eligibility, :state, :reason,
                :account, :order, (select instrument_id from paper_order where id = :order), :now)
            """)
        .param("id", m.correlationId())
        .param("message", m.id())
        .param("symbol", symbol)
        .param("weight", weight)
        .param(
            "created", Timestamp.from(OmegaEnvelope.instant(OmegaEnvelope.text(b, "created_at"))))
        .param("valid", Timestamp.from(validUntil))
        .param(
            "eligibility",
            !traded ? "RESEARCH_ONLY" : props.trackB() ? "PAPER_TRACK_B" : "PAPER_FIXTURE")
        .param("state", state)
        .param("reason", reason)
        .param("account", traded ? account : null, java.sql.Types.BIGINT)
        .param("order", order, java.sql.Types.BIGINT)
        .param("now", Timestamp.from(now))
        .update();
  }

  private void leave(TraceRow m, Map<String, Object> b) {
    requireRecommendation(m, b);
    Rec r = known(m.correlationId());
    if (!r.symbol().equals(b.get("symbol"))) {
      throw new Refused("SYMBOL_MISMATCH");
    }
    String why = OmegaEnvelope.text(b, "reason");
    jdbc.sql(
            """
            update omega_recommendation set exit_id = :exit, exit_message_id = :message,
                invalidated_at = case when :invalidate then coalesce(invalidated_at, :at) else invalidated_at end
            where recommendation_id = :id
            """)
        .param("exit", OmegaEnvelope.text(b, "recommendation_id"))
        .param("message", m.id())
        .param("invalidate", m.type().equals("INVALIDATE"))
        .param("at", Timestamp.from(clock.instant()))
        .param("id", r.id())
        .update();
    if (!r.traded()) {
      if (r.state().equals("RESEARCH_ONLY")) {
        state(r.id(), "INVALIDATED", "Omega: " + why);
      }
      return;
    }
    if (r.entryOrderId() != null && paper.order(r.entryOrderId()).isEmpty()) {
      return; // the account was reset: a later holding of the same share is not this one's to sell
    }
    if (r.entryOrderId() != null
        && trading.withdrawExternal(r.entryOrderId(), "withdrawn by Omega: " + why)) {
      state(r.id(), "INVALIDATED", "Omega: " + why);
    } else if (m.type().equals("EXIT") && holds(r)) {
      proposeExit(r, why);
    }
    // Already filled when an invalidation arrives: Omega learns of the fill and asks for the exit.
  }

  private void proposeExit(Rec r, String why) {
    trading
        .proposeExternalExit(
            r.accountId(), r.instrumentId(), "Omega exit, SYNTHETIC FIXTURE: " + why)
        .ifPresent(order -> {
          jdbc.sql(
                  "update omega_recommendation set exit_order_id = :o where recommendation_id = :id")
              .param("o", order)
              .param("id", r.id())
              .update();
          state(r.id(), "EXITING", "exit proposed: " + why);
        });
  }

  private void update(TraceRow m, Map<String, Object> b) {
    requireKeys(b, UPDATE_KEYS);
    Rec r = known(m.correlationId());
    if (!r.id().equals(b.get("recommendation_id")) || !r.symbol().equals(b.get("symbol"))) {
      throw new Refused("RECOMMENDATION");
    }
    long revision = number(OmegaEnvelope.text(b, "revision"));
    jdbc.sql(
            """
            update omega_recommendation set forecast = :f, forecast_revision = :r, updated_at = :now
            where recommendation_id = :id and forecast_revision < :r
            """)
        .param("f", m.payload())
        .param("r", Math.toIntExact(revision))
        .param("now", Timestamp.from(clock.instant()))
        .param("id", r.id())
        .update();
  }

  private void expire(TraceRow m, Map<String, Object> b) {
    requireKeys(b, EXPIRE_KEYS);
    Rec r = known(m.correlationId());
    if (r.state().equals("RESEARCH_ONLY")
        || r.entryOrderId() != null
            && trading.withdrawExternal(r.entryOrderId(), "expired before it filled")) {
      state(r.id(), "EXPIRED", "validity ended");
    }
  }

  // ---------------------------------------------------------------- outbox

  private void publishObservations() {
    if (props.trackB()) {
      return; // Track B fetches its own market data; nothing Track A may see mixes with it
    }
    String provenance = props.fixtureAccountId() > 0 ? "SYNTHETIC" : "AURATRADE";
    Map<String, Object> config =
        Map.of("sectors", new TreeMap<>(props.sectors()), "provenance", provenance);
    tx.executeWithoutResult(s ->
        send(
            "CONFIG",
            "config|" + OmegaEnvelope.sha256(OmegaCanonical.of(config)),
            "config",
            "none",
            config));

    LocalDate done = runs.lastCompletedWindowEnd(EodCandleJob.NAME).orElse(null);
    if (done == null) {
      return;
    }
    LocalDate last = done.isAfter(props.to()) ? props.to() : done;
    int left = SESSIONS_PER_PULL;
    for (LocalDate d = firstUnsent(); d != null && !d.isAfter(last) && left-- > 0; ) {
      LocalDate session = d;
      tx.executeWithoutResult(s -> {
        lock("OUT");
        String key = "session|" + session;
        if (sent(key) || clock.instant().isBefore(OmegaObservations.closeOf(session))) {
          return;
        }
        Map<String, Object> body =
            Map.of(
                "session",
                OmegaEnvelope.iso(OmegaObservations.closeOf(session)),
                "observations",
                observations.session(session, clock.instant()));
        send("OBSERVATIONS", key, "session-" + session, "none", body);
      });
      d = calendar.nextTradingDay(session);
    }
    if (left <= 0) {
      return; // still catching up: news waits until the sessions before it are sent
    }
    tx.executeWithoutResult(s -> {
      lock("OUT");
      Map<String, Object> news = observations.alert(clock.instant());
      if (!news.isEmpty() && anySession()) {
        Map<String, Object> body = Map.of("observations", news);
        String sha = OmegaEnvelope.sha256(OmegaCanonical.of(body));
        send("ALERT", "alert|" + sha, "alert-" + sha.substring(0, 16), "none", body);
      } else {
        s.setRollbackOnly(); // nothing was sent, so nothing may be remembered as sent
      }
    });
  }

  private boolean anySession() {
    return jdbc.sql("select exists (select 1 from omega_link_outbox where type = 'OBSERVATIONS')")
        .query(Boolean.class)
        .single();
  }

  private LocalDate firstUnsent() {
    String last =
        jdbc.sql("select max(source_key) from omega_link_outbox where source_key like 'session|%'")
            .query(String.class)
            .optional()
            .orElse(null);
    if (last != null) {
      return calendar.nextTradingDay(LocalDate.parse(last.substring("session|".length())));
    }
    return calendar.isTradingDay(props.from())
        ? props.from()
        : calendar.nextTradingDay(props.from());
  }

  private boolean sent(String key) {
    return jdbc.sql("select exists (select 1 from omega_link_outbox where source_key = :k)")
        .param("k", key)
        .query(Boolean.class)
        .single();
  }

  /** Adds one message unless this fact was already sent. Runs in the caller's transaction. */
  private void send(
      String type, String key, String correlation, String causation, Map<String, Object> body) {
    long seq = lock("OUT");
    if (sent(key)) {
      return;
    }
    jdbc.sql(
            """
            insert into omega_link_outbox (seq, message_id, type, source_key, correlation_id, causation_id,
                payload, created_at)
            values (:seq, :id, :type, :key, :correlation, :causation, :payload, :now)
            """)
        .param("seq", seq)
        .param("id", OmegaEnvelope.messageId(type, correlation, causation, body))
        .param("type", type)
        .param("key", key)
        .param("correlation", correlation)
        .param("causation", causation)
        .param("payload", OmegaCanonical.of(body))
        .param("now", Timestamp.from(clock.instant()))
        .update();
    advance("OUT", seq + 1);
  }

  // ---------------------------------------------------------------- what the account did

  /** Reads the paper ledger and tells Omega what happened, once per fact. */
  private void followOrders() {
    if (heldByReset()) {
      return;
    }
    List<String> open =
        jdbc.sql(
                """
                select recommendation_id from omega_recommendation r
                where not exists (select 1 from omega_link_outbox o
                                  where o.source_key = 'feedback|' || r.recommendation_id || '|END')
                order by created_at, recommendation_id
                """)
            .query(String.class)
            .list();
    for (String id : open) {
      try {
        tx.executeWithoutResult(s -> {
          lock("OUT");
          follow(known(id));
        });
      } catch (RuntimeException e) {
        // For example the paper-test window has ended. The others go on; this one is tried again.
        log.error("Omega recommendation {} could not be followed", id, e);
      }
    }
  }

  private void follow(Rec r) {
    Instant now = clock.instant();
    if (r.entryOrderId() == null) {
      boolean expired = r.state().equals("EXPIRED");
      end(
          r,
          expired ? "EXPIRED" : "REJECTED",
          expired ? "EXPIRED" : r.traded() ? "ACCOUNT_RULES" : "UNQUALIFIED");
      return;
    }
    PaperRepository.Order entry = paper.order(r.entryOrderId()).orElse(null);
    if (entry == null) {
      // The account was reset by its owner: the order is archived, and nothing can be learned.
      state(r.id(), "DECLINED", "the account was reset");
      end(r, "REJECTED", "ACCOUNT_RESET");
      return;
    }
    switch (entry.status()) {
      case "PROPOSED", "APPROVED" -> {
        if (now.isAfter(r.validUntil())
            && trading.withdrawExternal(entry.id(), "expired before it filled")) {
          state(r.id(), "EXPIRED", "validity ended");
          end(r, "EXPIRED", "EXPIRED");
        }
      }
      case "REJECTED" -> {
        state(r.id(), "DECLINED", "declined by the account's owner");
        end(r, "REJECTED", "DECLINED_BY_OWNER");
      }
      case "EXPIRED" -> {
        state(r.id(), "EXPIRED", "not decided before the open");
        end(r, "EXPIRED", "NOT_DECIDED");
      }
      case "UNFILLED" -> {
        boolean invalidated = r.invalidatedAt() != null;
        if (!invalidated && !r.state().equals("EXPIRED")) {
          state(r.id(), "EXPIRED", "not filled: " + entry.statusNote());
        }
        end(r, "EXPIRED", invalidated ? "INVALIDATED" : "UNFILLED");
      }
      default -> followFill(r, entry);
    }
  }

  private void followFill(Rec r, PaperRepository.Order entry) {
    record Sold(long quantity, BigDecimal value, BigDecimal costs, LocalDate on, String reason) {}
    Map<String, Object> position =
        Map.of("a", r.accountId(), "i", r.instrumentId(), "d", entry.fillDate());
    long held =
        jdbc.sql(
                "select coalesce(sum(quantity), 0) from paper_position"
                    + " where account_id = :a and instrument_id = :i and entry_date = :d")
            .params(position)
            .query(Long.class)
            .single();
    Sold sold =
        jdbc.sql(
                """
                select coalesce(sum(quantity), 0), coalesce(sum(quantity * exit_price), 0),
                       coalesce(sum(costs), 0), max(exit_date), (array_agg(exit_reason order by id desc))[1]
                from paper_trade where account_id = :a and instrument_id = :i and entry_date = :d
                """)
            .params(position)
            .query((rs, n) ->
                new Sold(
                    rs.getLong(1),
                    rs.getBigDecimal(2),
                    rs.getBigDecimal(3),
                    rs.getObject(4, LocalDate.class),
                    rs.getString(5)))
            .single();
    BigDecimal bought = BigDecimal.valueOf(Math.max(1, held + sold.quantity()));
    BigDecimal value = entry.fillPrice().multiply(bought);
    if (!sent("feedback|" + r.id() + "|FILLED")) {
      BigDecimal equity =
          jdbc.sql(
                  """
                  select coalesce((select equity from paper_equity where account_id = :a
                                     and session_date < :d order by session_date desc limit 1),
                                  initial_capital) from paper_account where id = :a
                  """)
              .param("a", r.accountId())
              .param("d", entry.fillDate())
              .query(BigDecimal.class)
              .single();
      feedback(
          r,
          "FILLED",
          "FILLED",
          r.id(),
          r.messageId(),
          entry.fillPrice(),
          ratio(entry.fillCosts(), value),
          filledAt(entry.fillDate(), entry.filledAt()),
          ratio(value, equity).min(BigDecimal.ONE),
          entry.id(),
          "FILLED");
      if (r.state().equals("PROPOSED")) {
        state(r.id(), "OPEN", "held by the paper account");
      }
    }
    if (held == 0 && sold.quantity() > 0) {
      record Sale(long id, Timestamp at) {}
      Optional<Sale> sale =
          jdbc.sql(
                  """
                  select id, filled_at from paper_order where account_id = :a and instrument_id = :i
                    and side = 'SELL' and status = 'FILLED' and fill_date = :on order by id desc limit 1
                  """)
              .param("a", r.accountId())
              .param("i", r.instrumentId())
              .param("on", sold.on())
              .query((rs, n) -> new Sale(rs.getLong(1), rs.getTimestamp(2)))
              .optional();
      boolean asked = PaperTradingService.EXTERNAL_EXIT.equals(sold.reason()) && r.exitId() != null;
      state(r.id(), "CLOSED", asked ? "closed on Omega's exit" : "closed by the account's rules");
      feedback(
          r,
          "CLOSED",
          "END",
          asked ? r.exitId() : r.id(),
          asked ? r.exitMessageId() : r.messageId(),
          sold.value().divide(BigDecimal.valueOf(sold.quantity()), 8, RoundingMode.HALF_UP),
          ratio(sold.costs().subtract(entry.fillCosts()).max(BigDecimal.ZERO), sold.value()),
          filledAt(sold.on(), sale.map(Sale::at).map(Timestamp::toInstant).orElse(null)),
          BigDecimal.ZERO,
          sale.map(Sale::id).orElse(null),
          sold.reason());
    } else if (r.state().equals("EXITING")) {
      followExit(r);
    }
  }

  private void followExit(Rec r) {
    String status = paper.order(r.exitOrderId()).map(PaperRepository.Order::status).orElse("GONE");
    if (status.equals("REJECTED")) {
      state(r.id(), "OPEN", "the owner kept the position against Omega's exit");
    } else if (status.equals("EXPIRED") || status.equals("UNFILLED")) {
      proposeExit(r, "asked again, the last proposal " + status.toLowerCase(java.util.Locale.ROOT));
    }
  }

  private void end(Rec r, String state, String reason) {
    feedback(
        r,
        state,
        "END",
        r.id(),
        r.messageId(),
        BigDecimal.ZERO,
        BigDecimal.ZERO,
        clock.instant(),
        BigDecimal.ZERO,
        r.entryOrderId(),
        reason);
  }

  private void feedback(
      Rec r,
      String state,
      String key,
      String about,
      String causation,
      BigDecimal price,
      BigDecimal cost,
      Instant at,
      BigDecimal weight,
      Long order,
      String reason) {
    Map<String, Object> b = new TreeMap<>();
    b.put("schema", "omega.cognition.paper-feedback");
    b.put("version", "2");
    b.put("recommendation_id", about);
    b.put("state", state);
    b.put("symbol", r.symbol());
    b.put("price", OmegaObservations.num(price));
    b.put("cost", OmegaObservations.num(cost));
    b.put("at", OmegaEnvelope.iso(at));
    b.put(
        "provenance", !r.traded() ? "RESEARCH" : props.trackB() ? TrackB.PROVENANCE : "SYNTHETIC");
    b.put("weight", OmegaObservations.num(weight));
    b.put("order_ref", order == null ? "none" : "paper-order-" + order);
    b.put("reason", reason);
    b.put("feedback_id", OmegaEnvelope.sha256(OmegaCanonical.of(b)));
    send("FEEDBACK", "feedback|" + r.id() + "|" + key, r.id(), causation, b);
  }

  /** The recorded fill time, or the open of the session whose open was used. */
  private static Instant filledAt(LocalDate session, Instant recorded) {
    return recorded != null
        ? recorded
        : session.atTime(LocalTime.of(9, 15)).atZone(MarketZones.IST).toInstant();
  }

  private static BigDecimal ratio(BigDecimal part, BigDecimal whole) {
    return whole.signum() <= 0 || part == null
        ? BigDecimal.ZERO
        : part.divide(whole, 8, RoundingMode.HALF_UP);
  }

  private boolean holds(Rec r) {
    PaperRepository.Order entry = paper.order(r.entryOrderId()).orElse(null);
    return entry != null
        && "FILLED".equals(entry.status())
        && paper.positions(r.accountId()).stream()
            .anyMatch(p ->
                p.instrumentId() == r.instrumentId() && p.entryDate().equals(entry.fillDate()));
  }

  // ---------------------------------------------------------------- reconciliation

  private Map<String, Object> reconcile(Map<String, Object> peer) {
    work();
    return tx.execute(s -> {
      long outNext = lock("OUT");
      long inNext = lock("IN");
      long received = number(OmegaEnvelope.text(peer, "received_next")) - 1;
      long sent = number(OmegaEnvelope.text(peer, "sent_last"));
      List<String> issues = new java.util.ArrayList<>();
      boolean inFlight =
          received < outNext - 1
              || inNext - 1 < sent && number(OmegaEnvelope.text(peer, "undelivered")) > 0;
      if (received > outNext - 1) {
        issues.add("OMEGA_HOLDS_MESSAGES_WE_DID_NOT_SEND");
      } else if (!digest("omega_link_outbox", received).equals(peer.get("received_digest"))) {
        issues.add("RECEIVED_MESSAGES_DIFFER");
      }
      if (sent < inNext - 1) {
        issues.add("WE_HOLD_MESSAGES_OMEGA_DID_NOT_SEND");
      } else if (sent == inNext - 1
          && !digest("omega_link_inbox", sent).equals(peer.get("sent_digest"))) {
        issues.add("SENT_MESSAGES_DIFFER");
      } else if (sent > inNext - 1 && !inFlight) {
        issues.add("OMEGA_MESSAGES_MISSING_HERE");
      }
      if (!inFlight) {
        comparePositions(OmegaEnvelope.map(peer, "positions"), issues);
      }
      String status = !issues.isEmpty() ? "MISMATCH" : inFlight ? "IN_FLIGHT" : "MATCHED";
      String text = String.join(",", issues);
      jdbc.sql(
              "insert into omega_link_reconciliation (checked_at, status, issues, peer)"
                  + " values (:at, :s, :i, :p)")
          .param("at", Timestamp.from(clock.instant()))
          .param("s", status)
          .param("i", text)
          .param("p", OmegaCanonical.of(peer))
          .update();
      if (!issues.isEmpty()) {
        log.error("Omega link reconciliation failed: {}", text);
      }
      Map<String, Object> reply = new TreeMap<>();
      reply.put("status", status);
      reply.put("issues", text);
      reply.put("sent_last", Long.toString(outNext - 1));
      reply.put("received_last", Long.toString(inNext - 1));
      return reply;
    });
  }

  /** With nothing in flight, both sides must agree on what is waiting and what is held. */
  private void comparePositions(Map<String, Object> theirs, List<String> issues) {
    Map<String, String> ours = new TreeMap<>();
    jdbc.sql(
            "select recommendation_id, state from omega_recommendation"
                + " where state in ('PROPOSED', 'OPEN', 'EXITING')")
        .query((rs, n) -> ours.put(rs.getString(1), rs.getString(2)))
        .list();
    for (Map.Entry<String, String> e : ours.entrySet()) {
      Object other = theirs.get(e.getKey());
      boolean agrees =
          e.getValue().equals("PROPOSED")
              ? "PENDING".equals(other)
              : "OPEN".equals(other) || "EXITING".equals(other);
      if (!agrees) {
        issues.add("POSITION_DIFFERS:" + e.getKey().substring(0, 12));
      }
    }
    for (String id : theirs.keySet()) {
      if (!ours.containsKey(id)) {
        issues.add("POSITION_UNKNOWN_HERE:" + (id.length() > 12 ? id.substring(0, 12) : id));
      }
    }
  }

  private String digest(String table, long upTo) {
    return OmegaEnvelope.digest(
        jdbc.sql("select message_id from " + table + " where seq <= :n order by seq")
            .param("n", upTo)
            .query(String.class)
            .list());
  }

  // ---------------------------------------------------------------- reads

  Status status() {
    List<String> limits = new java.util.ArrayList<>();
    if (props.trackB()) {
      limits.add(
          "Track B is operational research: nothing here is qualified, and it cannot qualify"
              + " anything. A proposal reaches only the activated paper account and waits for"
              + " a decision: yours, or the account's autonomy switch if you turned it on.");
    } else {
      limits.add(
          "No recommendation is qualified, so none may trade outside the labelled test account.");
      limits.add("Omega accepts market dates up to " + OmegaLinkProperties.LAST_ALLOWED + " only.");
    }
    if (props.enabled() && props.assumedSpread() != null) {
      limits.add("The bid-ask spread sent to Omega is an assumption, not a measurement.");
    }
    return new Status(
        props.enabled(),
        props.track(),
        account() > 0 ? account() : null,
        props.to(),
        counts("omega_link_outbox", "ACCEPTED"),
        counts("omega_link_inbox", "APPLIED"),
        time("select max(created_at) from omega_link_outbox"),
        time("select max(received_at) from omega_link_inbox"),
        jdbc.sql(
                "select checked_at, status, issues from omega_link_reconciliation order by id desc limit 1")
            .query((rs, n) ->
                new Reconciliation(
                    rs.getTimestamp(1).toInstant(), rs.getString(2), rs.getString(3)))
            .optional()
            .orElse(null),
        List.copyOf(limits));
  }

  private Counts counts(String table, String settled) {
    return jdbc.sql(
            "select count(*) filter (where status not in (:s, 'DEAD')), count(*) filter (where status = :s),"
                + " count(*) filter (where status = 'DEAD') from "
                + table)
        .param("s", settled)
        .query((rs, n) -> new Counts(rs.getLong(1), rs.getLong(2), rs.getLong(3)))
        .single();
  }

  private Instant time(String sql) {
    return jdbc.sql(sql)
        .query((rs, n) -> Optional.ofNullable(rs.getTimestamp(1)).map(Timestamp::toInstant))
        .single()
        .orElse(null);
  }

  /** Recommendations and abstentions, newest first. */
  List<RecommendationView> recommendations(int limit) {
    return jdbc.sql(
            """
            select r.recommendation_id, 'ENTER', r.symbol, r.weight, r.created_at, r.valid_until,
                   r.eligibility, r.state, r.reason, (m.payload::jsonb)->>'reason', r.entry_order_id,
                   r.exit_order_id, r.forecast
            from omega_recommendation r join omega_link_inbox m on m.message_id = r.message_id
            union all
            select m.correlation_id, 'ABSTENTION', (m.payload::jsonb)->>'symbol', null, m.created_at, null,
                   'RESEARCH_ONLY', 'ABSTAINED', (m.payload::jsonb)->>'reason', null, null, null, null
            from omega_link_inbox m where m.type = 'ABSTENTION' and m.status = 'APPLIED'
            order by 5 desc, 1 limit :limit
            """)
        .param("limit", limit)
        .query((rs, n) ->
            new RecommendationView(
                rs.getString(1),
                rs.getString(2),
                rs.getString(3),
                rs.getBigDecimal(4),
                rs.getTimestamp(5).toInstant(),
                rs.getTimestamp(6) == null ? null : rs.getTimestamp(6).toInstant(),
                rs.getString(7),
                rs.getString(8),
                rs.getString(9),
                rs.getString(10),
                rs.getObject(11, Long.class),
                rs.getObject(12, Long.class),
                rs.getString(13)))
        .list();
  }

  List<TraceRow> trace(String correlation) {
    List<TraceRow> all = new java.util.ArrayList<>();
    for (String table : List.of("omega_link_inbox", "omega_link_outbox")) {
      all.addAll(rows(table, "correlation_id = :c order by seq", Map.of("c", correlation)));
    }
    all.sort(java.util.Comparator.comparing(TraceRow::createdAt));
    return all;
  }

  List<TraceRow> deadLetters() {
    List<TraceRow> all = new java.util.ArrayList<>();
    for (String table : List.of("omega_link_inbox", "omega_link_outbox")) {
      all.addAll(rows(table, "status = 'DEAD' order by seq desc limit 100", Map.of()));
    }
    return all;
  }

  // ---------------------------------------------------------------- helpers

  private List<TraceRow> rows(String table, String where, Map<String, ?> params) {
    String direction = table.endsWith("inbox") ? "omega->auratrade" : "auratrade->omega";
    return jdbc.sql(
            "select seq, message_id, type, correlation_id, causation_id, created_at, status, reason, payload"
                + " from "
                + table
                + " where "
                + where)
        .params(params)
        .query((rs, n) ->
            new TraceRow(
                direction,
                rs.getLong(1),
                rs.getString(2),
                rs.getString(3),
                rs.getString(4),
                rs.getString(5),
                rs.getTimestamp(6).toInstant(),
                rs.getString(7),
                rs.getString(8),
                rs.getString(9)))
        .list();
  }

  private long lock(String stream) {
    return jdbc.sql("select next_seq from omega_link_stream where name = :n for update")
        .param("n", stream)
        .query(Long.class)
        .single();
  }

  private void advance(String stream, long next) {
    jdbc.sql("update omega_link_stream set next_seq = :s where name = :n")
        .param("s", next)
        .param("n", stream)
        .update();
  }

  private Rec known(String id) {
    return find(id).orElseThrow(() -> new Refused("UNKNOWN_RECOMMENDATION"));
  }

  private Optional<Rec> find(String id) {
    return jdbc.sql("select * from omega_recommendation where recommendation_id = :id")
        .param("id", id)
        .query((rs, n) ->
            new Rec(
                rs.getString("recommendation_id"),
                rs.getString("message_id"),
                rs.getString("symbol"),
                rs.getObject("instrument_id", Long.class),
                rs.getTimestamp("valid_until").toInstant(),
                rs.getString("eligibility"),
                rs.getString("state"),
                rs.getString("reason"),
                rs.getObject("account_id", Long.class),
                rs.getObject("entry_order_id", Long.class),
                rs.getObject("exit_order_id", Long.class),
                rs.getString("exit_id"),
                rs.getString("exit_message_id"),
                Optional.ofNullable(rs.getTimestamp("invalidated_at"))
                    .map(Timestamp::toInstant)
                    .orElse(null)))
        .optional();
  }

  private void state(String id, String state, String reason) {
    jdbc.sql(
            """
            update omega_recommendation set state = :s, reason = :r, updated_at = :at
            where recommendation_id = :id
            """)
        .param("s", state)
        .param("r", reason)
        .param("at", Timestamp.from(clock.instant()))
        .param("id", id)
        .update();
  }

  private static long number(String text) {
    if (!text.matches("0|[1-9][0-9]{0,17}")) {
      throw new Refused("NUMBER");
    }
    return Long.parseLong(text);
  }
}
