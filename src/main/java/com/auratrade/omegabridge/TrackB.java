package com.auratrade.omegabridge;

import com.auratrade.omegabridge.OmegaEnvelope.Refused;
import com.auratrade.paperbroker.PaperRepository;
import com.auratrade.paperbroker.PaperScopeGuard;
import com.auratrade.platform.audit.AuditLog;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Track B on this side of the link (ADR 0090): the owner's activation of one paper account, and the
 * ledger of Omega's daily top-10 forecasts. A forecast is research: it is stored as received, never
 * changed, and never becomes an order.
 */
@Service
class TrackB {

  static final String PROVENANCE = "PROSPECTIVE";
  private static final String LABEL = "RESEARCH ONLY / NOT SCIENTIFICALLY VALIDATED";
  private static final Set<String> ISSUED = Set.of("PUBLISHED", "DEGRADED");
  private static final Set<String> OUTCOMES =
      Set.of("PUBLISHED", "DEGRADED", "UNAVAILABLE", "MISSED", "UNRESOLVED");
  private static final Set<String> FORECAST_KEYS =
      Set.of(
          "schema",
          "version",
          "session",
          "status",
          "reason",
          "issued_at",
          "cutoff",
          "expires_at",
          "contract_sha256",
          "model",
          "data_sha256",
          "coverage",
          "picks",
          "scope",
          "provenance",
          "label",
          "actionable",
          "forecast_id");
  private static final Set<String> PICK_KEYS =
      Set.of("symbol", "score", "probability", "excess_return", "low", "high", "evidence");
  private static final Set<String> OUTCOME_KEYS =
      Set.of(
          "schema",
          "version",
          "session",
          "forecast_id",
          "scored_at",
          "status",
          "hits",
          "ndcg",
          "top",
          "coverage",
          "contract_sha256",
          "provenance",
          "label",
          "outcome_id");

  record Activation(
      long accountId, String account, boolean active, String note, String by, Instant at) {}

  /** {@code provenInTime}: this server had it by the cutoff, whatever the message says. */
  record Forecast(
      LocalDate session,
      String status,
      String reason,
      Instant issuedAt,
      Instant cutoff,
      Instant receivedAt,
      boolean provenInTime,
      String model,
      List<String> picks,
      String outcomeStatus,
      Integer hits,
      BigDecimal ndcg,
      List<String> top) {}

  private final JdbcClient jdbc;
  private final PaperRepository paper;
  private final PaperScopeGuard scopeGuard;
  private final AuditLog audit;
  private final TransactionTemplate tx;
  private final Clock clock;

  TrackB(
      JdbcClient jdbc,
      PaperRepository paper,
      PaperScopeGuard scopeGuard,
      AuditLog audit,
      PlatformTransactionManager txm,
      Clock clock) {
    this.jdbc = jdbc;
    this.paper = paper;
    this.scopeGuard = scopeGuard;
    this.audit = audit;
    this.tx = new TransactionTemplate(txm);
    this.clock = clock;
  }

  // ---------------------------------------------------------------- activation

  Optional<Activation> activation() {
    return jdbc.sql(
            """
            select x.account_id, a.name, x.active, x.note, x.changed_by, x.changed_at
            from omega_track_b_activation x join paper_account a on a.id = x.account_id
            order by x.id desc limit 1
            """)
        .query((rs, n) ->
            new Activation(
                rs.getLong(1),
                rs.getString(2),
                rs.getBoolean(3),
                rs.getString(4),
                rs.getString(5),
                rs.getTimestamp(6).toInstant()))
        .optional();
  }

  /** The account that may receive proposals now, or 0. */
  long account() {
    return activation().filter(Activation::active).map(Activation::accountId).orElse(0L);
  }

  /** Turning it off always works; turning it on needs an ordinary, active, unprotected account. */
  Activation set(long accountId, boolean active, String note, String by) {
    if (note == null || note.isBlank() || note.length() > 500) {
      throw new IllegalArgumentException("Give a note of 1 to 500 characters.");
    }
    if (active) {
      scopeGuard.refuseWhileScoped("Track B activation");
    }
    tx.executeWithoutResult(s -> {
      jdbc.sql("select 1 from pg_advisory_xact_lock(hashtext('auratrade-track-b'))")
          .query(Integer.class)
          .single();
      PaperRepository.Account a =
          paper
              .account(accountId)
              .orElseThrow(() -> new IllegalArgumentException("no paper account " + accountId));
      long current = account();
      if (active) {
        if (!a.status().equals("ACTIVE")) {
          throw new IllegalStateException("The account is " + a.status() + ", not ACTIVE.");
        }
        if (current != 0 && current != accountId) {
          throw new IllegalStateException("Turn Track B off for account " + current + " first.");
        }
        if (jdbc.sql("select exists (select 1 from paper_test_eligibility where account_id = :a)")
                .param("a", accountId)
                .query(Boolean.class)
                .single()
            || !paper.historicalExposure(accountId).isEmpty()) {
          throw new IllegalStateException(
              "The account is protected paper-test or historical evidence (OM-27).");
        }
      } else if (current != accountId) {
        throw new IllegalStateException("Track B is not on for this account.");
      }
      jdbc.sql(
              """
              insert into omega_track_b_activation (account_id, active, note, changed_by, changed_at)
              values (:a, :on, :note, :by, :at)
              """)
          .param("a", accountId)
          .param("on", active)
          .param("note", note.strip())
          .param("by", by)
          .param("at", Timestamp.from(clock.instant()))
          .update();
      audit.record(
          by,
          active ? "TRACK_B_ACTIVATED" : "TRACK_B_DEACTIVATED",
          "PAPER_ACCOUNT",
          accountId,
          accountId,
          AuditLog.details("note", note.strip()));
    });
    return activation().orElseThrow();
  }

  // ---------------------------------------------------------------- the forecast ledger

  /** Runs in the inbox transaction of {@code messageId}. */
  void forecast(String messageId, String correlation, Instant receivedAt, Map<String, Object> b) {
    LocalDate session = common(b, FORECAST_KEYS, "omega.gainers.forecast", correlation);
    String status = OmegaEnvelope.text(b, "status");
    Instant issued = OmegaEnvelope.instant(OmegaEnvelope.text(b, "issued_at"));
    Instant cutoff = session.atTime(LocalTime.of(3, 30)).toInstant(ZoneOffset.UTC); // 09:00 IST
    boolean given = ISSUED.contains(status);
    if (!"ELIGIBLE_UNIVERSE".equals(b.get("scope"))
        || !"false".equals(b.get("actionable"))
        || !given && !Set.of("UNAVAILABLE", "MISSED").contains(status)
        || !cutoff.equals(OmegaEnvelope.instant(OmegaEnvelope.text(b, "cutoff")))) {
      throw new Refused("FORECAST");
    }
    if (given && issued.isAfter(cutoff)) {
      throw new Refused("AFTER_CUTOFF");
    }
    Map<String, Object> picks = new TreeMap<>(OmegaEnvelope.map(b, "picks"));
    if (!List.copyOf(picks.keySet()).equals(ranks(given ? 10 : 0))) {
      throw new Refused("PICKS");
    }
    Set<String> symbols = new HashSet<>();
    for (String rank : picks.keySet()) {
      Map<String, Object> p = OmegaEnvelope.map(picks, rank);
      if (!p.keySet().equals(PICK_KEYS) || !symbols.add(OmegaEnvelope.text(p, "symbol"))) {
        throw new Refused("PICKS");
      }
    }
    int added =
        jdbc.sql(
                """
                insert into omega_top10_forecast (session, forecast_id, message_id, status, reason,
                    issued_at, cutoff, received_at, model, coverage, contract_sha256, data_sha256, picks)
                values (:session, :id, :message, :status, :reason, :issued, :cutoff, :received, :model,
                    :coverage, :contract, :data, cast(:picks as jsonb))
                on conflict do nothing
                """)
            .param("session", session)
            .param("id", correlation)
            .param("message", messageId)
            .param("status", status)
            .param("reason", OmegaEnvelope.text(b, "reason"))
            .param("issued", Timestamp.from(issued))
            .param("cutoff", Timestamp.from(cutoff))
            .param("received", Timestamp.from(receivedAt))
            .param("model", OmegaEnvelope.text(b, "model"))
            .param("coverage", decimal(b, "coverage"))
            .param("contract", OmegaEnvelope.hex64(OmegaEnvelope.text(b, "contract_sha256")))
            .param("data", OmegaEnvelope.hex64(OmegaEnvelope.text(b, "data_sha256")))
            .param("picks", OmegaCanonical.of(picks))
            .update();
    if (added != 1) {
      throw new Refused("FORECAST_FROZEN"); // a second forecast for a session never replaces one
    }
  }

  void outcome(String messageId, String correlation, Map<String, Object> b) {
    LocalDate session = common(b, OUTCOME_KEYS, "omega.gainers.outcome", correlation);
    Instant scored = OmegaEnvelope.instant(OmegaEnvelope.text(b, "scored_at"));
    String hits = OmegaEnvelope.text(b, "hits");
    Map<String, Object> top = new TreeMap<>(OmegaEnvelope.map(b, "top"));
    String status = OmegaEnvelope.text(b, "status");
    if (!OUTCOMES.contains(status)
        || status.equals("UNRESOLVED") && !top.isEmpty()
        || !hits.matches("[0-9]|10")
        || top.size() > 10
        || !List.copyOf(top.keySet()).equals(ranks(top.size()))
        || !scored.isAfter(session.atTime(LocalTime.of(10, 0)).toInstant(ZoneOffset.UTC))) {
      throw new Refused("OUTCOME");
    }
    int changed =
        jdbc.sql(
                """
                update omega_top10_forecast set outcome_message_id = :message, outcome_status = :status,
                    scored_at = :scored, hits = :hits, ndcg = :ndcg, top = cast(:top as jsonb)
                where forecast_id = :id and outcome_message_id is null and contract_sha256 = :contract
                """)
            .param("message", messageId)
            .param("status", status)
            .param("scored", Timestamp.from(scored))
            .param("hits", Integer.parseInt(hits))
            .param("ndcg", decimal(b, "ndcg"))
            .param("top", OmegaCanonical.of(top))
            .param("contract", b.get("contract_sha256"))
            .param("id", correlation)
            .update();
    if (changed != 1) {
      throw new Refused("NO_OPEN_FORECAST");
    }
  }

  private static LocalDate common(
      Map<String, Object> b, Set<String> keys, String schema, String correlation) {
    if (!b.keySet().equals(keys)) {
      throw new Refused("PAYLOAD_FIELDS");
    }
    if (!PROVENANCE.equals(b.get("provenance"))) {
      throw new Refused("TRACK");
    }
    LocalDate session;
    try {
      session = LocalDate.parse(OmegaEnvelope.text(b, "session"));
    } catch (java.time.format.DateTimeParseException e) {
      throw new Refused("SESSION");
    }
    if (!schema.equals(b.get("schema"))
        || !"1".equals(b.get("version"))
        || !LABEL.equals(b.get("label"))
        || !correlation.equals(b.get("forecast_id"))
        || !correlation.equals(OmegaEnvelope.digest(List.of("forecast", session.toString())))) {
      throw new Refused("FORECAST");
    }
    return session;
  }

  private static BigDecimal decimal(Map<String, Object> b, String key) {
    String text = OmegaEnvelope.text(b, key);
    if (!text.matches("[0-9]{1,12}\\.[0-9]{8}")) {
      throw new Refused("NUMBER");
    }
    return new BigDecimal(text);
  }

  private static List<String> ranks(int n) {
    return java.util.stream.IntStream.rangeClosed(1, n).mapToObj("%02d"::formatted).toList();
  }

  List<Forecast> forecasts(int limit) {
    return jdbc.sql(
            """
            select session, status, reason, issued_at, cutoff, received_at, model,
                   (select coalesce(array_agg(p.value ->> 'symbol' order by p.key), '{}')
                      from jsonb_each(picks) p),
                   outcome_status, hits, ndcg,
                   (select coalesce(array_agg(t.value order by t.key), '{}') from jsonb_each_text(top) t)
            from omega_top10_forecast order by session desc limit :limit
            """)
        .param("limit", limit)
        .query((rs, n) -> {
          Instant cutoff = rs.getTimestamp(5).toInstant();
          Instant received = rs.getTimestamp(6).toInstant();
          return new Forecast(
              rs.getObject(1, LocalDate.class),
              rs.getString(2),
              rs.getString(3),
              rs.getTimestamp(4).toInstant(),
              cutoff,
              received,
              !received.isAfter(cutoff),
              rs.getString(7),
              List.of((String[]) rs.getArray(8).getArray()),
              rs.getString(9),
              rs.getObject(10, Integer.class),
              rs.getBigDecimal(11),
              rs.getArray(12) == null ? List.of() : List.of((String[]) rs.getArray(12).getArray()));
        })
        .list();
  }
}
