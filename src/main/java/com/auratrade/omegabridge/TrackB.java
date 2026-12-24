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
 * ledger of Omega's daily top-10 forecasts and of its news to watch. Both are research: stored as
 * received, never changed, and never an order.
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

  private static final String NEWS_LABEL = "NEWS TO WATCH / RESEARCH ONLY / NOT A RECOMMENDATION";
  private static final int MAX_STORIES = 15;
  private static final String FLASH_LABEL = "HEADLINES / NOT A RECOMMENDATION";
  private static final int MAX_HEADLINES = 30;
  private static final String LINK = "none|https?://\\S{1,500}";
  private static final int MAX_SHARE_STORIES = 40;
  private static final Set<String> SHARE_NEWS_KEYS =
      Set.of(
          "schema", "version", "share_id", "made_at", "items", "provenance", "label", "actionable");
  private static final Set<String> SHARE_STORY_KEYS =
      Set.of("symbol", "headline", "link", "at", "source", "reason", "effect", "grave");
  private static final Set<String> FLASH_KEYS =
      Set.of(
          "schema",
          "version",
          "breaking_id",
          "made_at",
          "items",
          "provenance",
          "label",
          "actionable");
  private static final Set<String> HEADLINE_KEYS =
      Set.of("headline", "link", "at", "sources", "publishers");
  private static final Set<String> NEWS_KEYS =
      Set.of(
          "schema",
          "version",
          "session",
          "news_id",
          "made_at",
          "frozen",
          "stories",
          "items",
          "moves",
          "provenance",
          "label",
          "actionable");
  private static final Set<String> ITEM_KEYS =
      Set.of("headline", "link", "at", "tone", "sources", "shares");

  private static final Set<String> PICKED_KEYS =
      Set.of(
          "schema",
          "version",
          "session",
          "picks_id",
          "made_at",
          "items",
          "provenance",
          "label",
          "actionable");
  private static final Set<String> NEWS_PICK_KEYS =
      Set.of("symbol", "rank", "headline", "source", "reason");

  private static final Set<String> LIVE_KEYS =
      Set.of(
          "schema",
          "version",
          "session",
          "list_id",
          "made_at",
          "items",
          "dropped",
          "provenance",
          "label",
          "actionable");
  private static final Set<String> LIVE_PICK_KEYS =
      Set.of("symbol", "rank", "headline", "source", "reason", "added_at", "moved");

  private static final Set<String> REVIEW_KEYS =
      Set.of(
          "schema",
          "version",
          "session",
          "review_id",
          "made_at",
          "using",
          "market",
          "results",
          "picks",
          "missed",
          "sessions",
          "next_look",
          "leads",
          "change",
          "provenance",
          "label",
          "actionable");

  /** The plain list, and the fixed changes Omega may make to it. */
  private static final String CHANGE =
      "no_jumpers(\\+fresh_only)?(\\+company_only)?|fresh_only(\\+company_only)?|company_only";

  private static final String RATE = "-?[0-9]{1,12}\\.[0-9]{8}";
  private static final String COUNT = "0|[1-9][0-9]{0,4}";

  /** A pick and its result from the open to the close, or a share that was missed and its gain. */
  record Reviewed(String symbol, BigDecimal change, String headline, String why) {}

  /** How one change would have done that day, and its average lead over the plain list so far. */
  record Tried(String rule, BigDecimal result, BigDecimal lead) {}

  record Decided(LocalDate day, String rule, String why) {}

  /** Omega's review of its list of a session; {@code result} is after costs, {@code market} not. */
  record SelfReview(
      LocalDate session,
      Instant madeAt,
      Instant receivedAt,
      String using,
      BigDecimal result,
      BigDecimal market,
      List<Reviewed> picks,
      List<Reviewed> missed,
      int sessions,
      int nextLook,
      List<Tried> tried,
      Decided change) {}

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

  record Headline(String headline, String link, Instant at, String sources, int publishers) {}

  record Breaking(Instant madeAt, List<Headline> items) {}

  /** A share a story may matter to; {@code move} is its last session's change, when known. */
  record NewsShare(String symbol, String reason, BigDecimal move) {}

  record NewsItem(
      String headline,
      String link,
      Instant at,
      String tone,
      String sources,
      List<NewsShare> shares) {}

  /** {@code frozenAt} is when Omega fixed that session's list before 09:00, if it did. */
  record News(
      LocalDate session, Instant madeAt, Instant frozenAt, int stories, List<NewsItem> items) {}

  /** {@code rank} is the share's place in the forecast's own ranking; no headline means no news. */
  record NewsPick(String symbol, int rank, String headline, String source, String reason) {}

  /** The experimental second list of a session. {@code provenInTime} as for a forecast. */
  record NewsPicks(
      LocalDate session,
      Instant madeAt,
      Instant receivedAt,
      boolean provenInTime,
      List<NewsPick> picks) {}

  /**
   * {@code movedBefore} is the share's change that day before Omega added it: null when it is not
   * known, and always null for a share of the morning list ({@code morning}).
   */
  record LivePick(
      String symbol,
      int rank,
      String headline,
      String source,
      String reason,
      Instant addedAt,
      boolean morning,
      BigDecimal movedBefore) {}

  record Dropped(String symbol, String reason) {}

  /** The list of a session as it stands now; {@code dropped} left it with this version. */
  record LiveList(
      LocalDate session,
      Instant madeAt,
      Instant receivedAt,
      List<LivePick> picks,
      List<Dropped> dropped,
      List<Dropped> left) {}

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

  /** One version of a session's news to watch. Runs in the inbox transaction. */
  void news(String messageId, String correlation, Instant receivedAt, Map<String, Object> b) {
    if (!b.keySet().equals(NEWS_KEYS)) {
      throw new Refused("PAYLOAD_FIELDS");
    }
    if (!PROVENANCE.equals(b.get("provenance"))) {
      throw new Refused("TRACK");
    }
    LocalDate session = session(b);
    Instant made = OmegaEnvelope.instant(OmegaEnvelope.text(b, "made_at"));
    String frozen = OmegaEnvelope.text(b, "frozen");
    String stories = OmegaEnvelope.text(b, "stories");
    if (!"omega.gainers.news".equals(b.get("schema"))
        || !"1".equals(b.get("version"))
        || !NEWS_LABEL.equals(b.get("label"))
        || !"false".equals(b.get("actionable"))
        || !correlation.equals(b.get("news_id"))
        || !correlation.equals(OmegaEnvelope.digest(List.of("news", session.toString())))
        || !Set.of("true", "false").contains(frozen)
        || !stories.matches("[0-9]{1,6}")
        || made.isBefore(session.atStartOfDay().toInstant(ZoneOffset.UTC))
        || made.isAfter(session.atTime(LocalTime.of(10, 0)).toInstant(ZoneOffset.UTC))
        || frozen.equals("true")
            && made.isAfter(session.atTime(LocalTime.of(3, 30)).toInstant(ZoneOffset.UTC))) {
      throw new Refused("NEWS");
    }
    Map<String, Object> items = new TreeMap<>(OmegaEnvelope.map(b, "items"));
    Map<String, Object> moves = OmegaEnvelope.map(b, "moves");
    if (items.size() > MAX_STORIES || !List.copyOf(items.keySet()).equals(ranks(items.size()))) {
      throw new Refused("NEWS");
    }
    Set<String> linked = new HashSet<>();
    for (String rank : items.keySet()) {
      Map<String, Object> item = OmegaEnvelope.map(items, rank);
      if (!item.keySet().equals(ITEM_KEYS)
          || OmegaEnvelope.text(item, "headline").isBlank()
          || !OmegaEnvelope.text(item, "link").matches(LINK)
          || !Set.of("good", "bad", "unclear").contains(OmegaEnvelope.text(item, "tone"))
          || OmegaEnvelope.text(item, "sources").isBlank()
          || OmegaEnvelope.instant(OmegaEnvelope.text(item, "at")).isAfter(made)) {
        throw new Refused("NEWS");
      }
      Map<String, Object> shares = OmegaEnvelope.map(item, "shares");
      if (shares.isEmpty()) {
        throw new Refused("NEWS");
      }
      shares.keySet().forEach(s -> OmegaEnvelope.text(shares, s));
      linked.addAll(shares.keySet());
    }
    if (!linked.equals(moves.keySet())
        || !moves.keySet().stream()
            .allMatch(
                s -> OmegaEnvelope.text(moves, s).matches("unknown|-?[0-9]{1,12}\\.[0-9]{8}"))) {
      throw new Refused("NEWS");
    }
    int added =
        jdbc.sql(
                """
                insert into omega_news_watch (message_id, session, made_at, frozen, received_at,
                    stories, items, moves)
                values (:message, :session, :made, :frozen, :received, :stories,
                    cast(:items as jsonb), cast(:moves as jsonb))
                on conflict do nothing
                """)
            .param("message", messageId)
            .param("session", session)
            .param("made", Timestamp.from(made))
            .param("frozen", frozen.equals("true"))
            .param("received", Timestamp.from(receivedAt))
            .param("stories", Integer.parseInt(stories))
            .param("items", OmegaCanonical.of(items))
            .param("moves", OmegaCanonical.of(moves))
            .update();
    if (added != 1) {
      throw new Refused("NEWS_FROZEN");
    }
  }

  /** The second list of a session, made with news. Runs in the inbox transaction. */
  void newsPicks(String messageId, String correlation, Instant receivedAt, Map<String, Object> b) {
    if (!b.keySet().equals(PICKED_KEYS)) {
      throw new Refused("PAYLOAD_FIELDS");
    }
    if (!PROVENANCE.equals(b.get("provenance"))) {
      throw new Refused("TRACK");
    }
    LocalDate session = session(b);
    Instant made = OmegaEnvelope.instant(OmegaEnvelope.text(b, "made_at"));
    Map<String, Object> items = new TreeMap<>(OmegaEnvelope.map(b, "items"));
    if (!"omega.gainers.news-picks".equals(b.get("schema"))
        || !"1".equals(b.get("version"))
        || !LABEL.equals(b.get("label"))
        || !"false".equals(b.get("actionable"))
        || !correlation.equals(b.get("picks_id"))
        || !correlation.equals(OmegaEnvelope.digest(List.of("news-picks", session.toString())))
        || made.isBefore(session.atStartOfDay().toInstant(ZoneOffset.UTC))
        || made.isAfter(cutoff(session))
        || !List.copyOf(items.keySet()).equals(ranks(10))) {
      throw new Refused("NEWS_PICKS");
    }
    Set<String> symbols = new HashSet<>();
    for (String place : items.keySet()) {
      Map<String, Object> pick = OmegaEnvelope.map(items, place);
      if (!pick.keySet().equals(NEWS_PICK_KEYS)
          || !symbols.add(OmegaEnvelope.text(pick, "symbol"))
          || !OmegaEnvelope.text(pick, "rank").matches("[1-9][0-9]{0,4}")
          || OmegaEnvelope.text(pick, "headline").isBlank()
          || OmegaEnvelope.text(pick, "source").isBlank()
          || OmegaEnvelope.text(pick, "reason").isBlank()) {
        throw new Refused("NEWS_PICKS");
      }
    }
    int added =
        jdbc.sql(
                """
                insert into omega_news_picks (message_id, session, made_at, received_at, items)
                values (:message, :session, :made, :received, cast(:items as jsonb))
                on conflict do nothing
                """)
            .param("message", messageId)
            .param("session", session)
            .param("made", Timestamp.from(made))
            .param("received", Timestamp.from(receivedAt))
            .param("items", OmegaCanonical.of(items))
            .update();
    if (added != 1) {
      throw new Refused("NEWS_PICKS_FROZEN");
    }
  }

  List<NewsPicks> newsPicks(int limit) {
    return jdbc.sql(
            """
            select session, made_at, received_at, items::text
            from omega_news_picks order by session desc limit :limit
            """)
        .param("limit", limit)
        .query((rs, row) -> {
          LocalDate session = rs.getObject(1, LocalDate.class);
          Instant received = rs.getTimestamp(3).toInstant();
          Map<String, Object> items = new TreeMap<>(OmegaEnvelope.parse(rs.getString(4)));
          return new NewsPicks(
              session,
              rs.getTimestamp(2).toInstant(),
              received,
              !received.isAfter(cutoff(session)),
              items.keySet().stream().map(p -> newsPick(OmegaEnvelope.map(items, p))).toList());
        })
        .list();
  }

  /** One version of the list during its session. Runs in the inbox transaction. */
  void liveList(String messageId, String correlation, Instant receivedAt, Map<String, Object> b) {
    if (!b.keySet().equals(LIVE_KEYS)) {
      throw new Refused("PAYLOAD_FIELDS");
    }
    if (!PROVENANCE.equals(b.get("provenance"))) {
      throw new Refused("TRACK");
    }
    LocalDate session = session(b);
    String madeAt = OmegaEnvelope.text(b, "made_at");
    Instant made = OmegaEnvelope.instant(madeAt);
    Map<String, Object> items = new TreeMap<>(OmegaEnvelope.map(b, "items"));
    Map<String, Object> dropped = new TreeMap<>(OmegaEnvelope.map(b, "dropped"));
    if (!"omega.gainers.live-list".equals(b.get("schema"))
        || !"1".equals(b.get("version"))
        || !LABEL.equals(b.get("label"))
        || !"false".equals(b.get("actionable"))
        || !correlation.equals(b.get("list_id"))
        || !correlation.equals(
            OmegaEnvelope.digest(List.of("live-list", session.toString(), madeAt)))
        || !made.isAfter(cutoff(session))
        || made.isAfter(session.atTime(LocalTime.of(10, 0)).toInstant(ZoneOffset.UTC))
        || !List.copyOf(items.keySet()).equals(ranks(10))) {
      throw new Refused("LIVE_LIST");
    }
    Set<String> symbols = new HashSet<>();
    for (String place : items.keySet()) {
      Map<String, Object> pick = OmegaEnvelope.map(items, place);
      if (!pick.keySet().equals(LIVE_PICK_KEYS)) {
        throw new Refused("LIVE_LIST");
      }
      Instant added = OmegaEnvelope.instant(OmegaEnvelope.text(pick, "added_at"));
      if (!symbols.add(OmegaEnvelope.text(pick, "symbol"))
          || !OmegaEnvelope.text(pick, "rank").matches("[1-9][0-9]{0,4}")
          || OmegaEnvelope.text(pick, "headline").isBlank()
          || OmegaEnvelope.text(pick, "source").isBlank()
          || OmegaEnvelope.text(pick, "reason").isBlank()
          || added.isAfter(made)
          || added.isBefore(session.atTime(LocalTime.of(3, 0)).toInstant(ZoneOffset.UTC))
          || !OmegaEnvelope.text(pick, "moved").matches("none|unknown|-?[0-9]{1,12}\\.[0-9]{8}")) {
        throw new Refused("LIVE_LIST");
      }
    }
    for (String symbol : dropped.keySet()) {
      if (symbols.contains(symbol) || OmegaEnvelope.text(dropped, symbol).isBlank()) {
        throw new Refused("LIVE_LIST");
      }
    }
    int added =
        jdbc.sql(
                """
                insert into omega_live_list (message_id, session, made_at, received_at, items, dropped)
                values (:message, :session, :made, :received, cast(:items as jsonb),
                    cast(:dropped as jsonb))
                on conflict do nothing
                """)
            .param("message", messageId)
            .param("session", session)
            .param("made", Timestamp.from(made))
            .param("received", Timestamp.from(receivedAt))
            .param("items", OmegaCanonical.of(items))
            .param("dropped", OmegaCanonical.of(dropped))
            .update();
    if (added != 1) {
      throw new Refused("LIVE_LIST_FROZEN");
    }
  }

  /**
   * Why each share left the list that session; the last time counts when it left more than once.
   */
  private List<Dropped> left(LocalDate session) {
    return jdbc.sql(
            """
            select distinct on (d.key) d.key, d.value
            from omega_live_list l, jsonb_each_text(l.dropped) d
            where l.session = :session order by d.key, l.made_at desc
            """)
        .param("session", session)
        .query((rs, row) -> new Dropped(rs.getString(1), rs.getString(2)))
        .list();
  }

  /** The newest version of the newest session that has one. */
  Optional<LiveList> liveList() {
    return jdbc.sql(
            """
            select session, made_at, received_at, items::text, dropped::text
            from omega_live_list order by session desc, made_at desc limit 1
            """)
        .query((rs, row) -> {
          Map<String, Object> items = new TreeMap<>(OmegaEnvelope.parse(rs.getString(4)));
          Map<String, Object> dropped = new TreeMap<>(OmegaEnvelope.parse(rs.getString(5)));
          LocalDate session = rs.getObject(1, LocalDate.class);
          return new LiveList(
              session,
              rs.getTimestamp(2).toInstant(),
              rs.getTimestamp(3).toInstant(),
              items.keySet().stream().map(p -> livePick(OmegaEnvelope.map(items, p))).toList(),
              dropped.keySet().stream()
                  .map(s -> new Dropped(s, OmegaEnvelope.text(dropped, s)))
                  .toList(),
              left(session));
        })
        .optional();
  }

  private static LivePick livePick(Map<String, Object> pick) {
    NewsPick p = newsPick(pick);
    String moved = OmegaEnvelope.text(pick, "moved");
    boolean morning = moved.equals("none");
    return new LivePick(
        p.symbol(),
        p.rank(),
        p.headline(),
        p.source(),
        p.reason(),
        OmegaEnvelope.instant(OmegaEnvelope.text(pick, "added_at")),
        morning,
        morning || moved.equals("unknown") ? null : new BigDecimal(moved));
  }

  private static NewsPick newsPick(Map<String, Object> pick) {
    return new NewsPick(
        OmegaEnvelope.text(pick, "symbol"),
        Integer.parseInt(OmegaEnvelope.text(pick, "rank")),
        given(pick, "headline"),
        given(pick, "source"),
        given(pick, "reason"));
  }

  private static String given(Map<String, Object> pick, String key) {
    String text = OmegaEnvelope.text(pick, key);
    return text.equals("none") ? null : text;
  }

  /** 09:00 IST. */
  private static Instant cutoff(LocalDate session) {
    return session.atTime(LocalTime.of(3, 30)).toInstant(ZoneOffset.UTC);
  }

  /** Omega's review of its own list, once per session. Runs in the inbox transaction. */
  void selfReview(String messageId, String correlation, Instant receivedAt, Map<String, Object> b) {
    if (!b.keySet().equals(REVIEW_KEYS)) {
      throw new Refused("PAYLOAD_FIELDS");
    }
    if (!PROVENANCE.equals(b.get("provenance"))) {
      throw new Refused("TRACK");
    }
    LocalDate session = session(b);
    Instant made = OmegaEnvelope.instant(OmegaEnvelope.text(b, "made_at"));
    Map<String, Object> results = OmegaEnvelope.map(b, "results");
    Map<String, Object> leads = OmegaEnvelope.map(b, "leads");
    Map<String, Object> change = OmegaEnvelope.map(b, "change");
    if (!"omega.gainers.self-review".equals(b.get("schema"))
        || !"1".equals(b.get("version"))
        || !LABEL.equals(b.get("label"))
        || !"false".equals(b.get("actionable"))
        || !correlation.equals(b.get("review_id"))
        || !correlation.equals(OmegaEnvelope.digest(List.of("self-review", session.toString())))
        || !made.isAfter(session.atTime(LocalTime.of(10, 0)).toInstant(ZoneOffset.UTC))
        || !OmegaEnvelope.text(b, "using").matches("plain|" + CHANGE)
        || !results.containsKey("plain")
        || !results.containsKey(OmegaEnvelope.text(b, "using"))
        || !results.keySet().stream().allMatch(r -> r.matches("plain|" + CHANGE))
        || !results.keySet().stream()
            .allMatch(r -> OmegaEnvelope.text(results, r).matches("none|" + RATE))
        || !results.keySet().containsAll(leads.keySet())
        || leads.containsKey("plain")
        || !leads.keySet().stream().allMatch(r -> OmegaEnvelope.text(leads, r).matches(RATE))
        || !OmegaEnvelope.text(b, "market").matches(RATE)
        || !OmegaEnvelope.text(b, "sessions").matches(COUNT)
        || !OmegaEnvelope.text(b, "next_look").matches(COUNT)
        || !change.keySet().equals(Set.of("day", "rule", "why"))
        || !validChange(change)
        || !reviewed(b, "picks", "result", Set.of("symbol", "result", "headline", "why"))
        || !reviewed(b, "missed", "gain", Set.of("symbol", "gain", "why"))) {
      throw new Refused("SELF_REVIEW");
    }
    int added =
        jdbc.sql(
                """
                insert into omega_self_review (message_id, session, made_at, received_at, body)
                values (:message, :session, :made, :received, cast(:body as jsonb))
                on conflict (session) do nothing
                """)
            .param("message", messageId)
            .param("session", session)
            .param("made", Timestamp.from(made))
            .param("received", Timestamp.from(receivedAt))
            .param("body", OmegaCanonical.of(b))
            .update();
    if (added != 1) {
      throw new Refused("SELF_REVIEW_FROZEN");
    }
  }

  private static boolean validChange(Map<String, Object> change) {
    String day = OmegaEnvelope.text(change, "day");
    String rule = OmegaEnvelope.text(change, "rule");
    if (day.equals("none") || rule.equals("none")) {
      return day.equals(rule);
    }
    session(Map.of("session", day));
    return rule.matches("plain|" + CHANGE);
  }

  private static boolean reviewed(
      Map<String, Object> b, String list, String value, Set<String> keys) {
    Map<String, Object> rows = new TreeMap<>(OmegaEnvelope.map(b, list));
    return rows.size() <= 10
        && List.copyOf(rows.keySet()).equals(ranks(rows.size()))
        && rows.keySet().stream()
            .map(place -> OmegaEnvelope.map(rows, place))
            .allMatch(x ->
                x.keySet().equals(keys)
                    && OmegaEnvelope.text(x, value).matches(RATE)
                    && keys.stream().noneMatch(k -> OmegaEnvelope.text(x, k).isBlank()));
  }

  /** The newest reviews first. */
  List<SelfReview> selfReviews(int limit) {
    return jdbc.sql(
            """
            select session, made_at, received_at, body::text
            from omega_self_review order by session desc limit :limit
            """)
        .param("limit", limit)
        .query((rs, row) -> {
          Map<String, Object> b = OmegaEnvelope.parse(rs.getString(4));
          Map<String, Object> results = OmegaEnvelope.map(b, "results");
          Map<String, Object> leads = OmegaEnvelope.map(b, "leads");
          Map<String, Object> change = OmegaEnvelope.map(b, "change");
          String using = OmegaEnvelope.text(b, "using");
          String day = OmegaEnvelope.text(change, "day");
          return new SelfReview(
              rs.getObject(1, LocalDate.class),
              rs.getTimestamp(2).toInstant(),
              rs.getTimestamp(3).toInstant(),
              using,
              rate(results, using),
              rate(b, "market"),
              reviewedRows(b, "picks", "result"),
              reviewedRows(b, "missed", "gain"),
              Integer.parseInt(OmegaEnvelope.text(b, "sessions")),
              Integer.parseInt(OmegaEnvelope.text(b, "next_look")),
              new TreeMap<>(results)
                  .keySet().stream()
                      .map(r -> new Tried(r, rate(results, r), rate(leads, r)))
                      .toList(),
              day.equals("none")
                  ? null
                  : new Decided(
                      LocalDate.parse(day),
                      OmegaEnvelope.text(change, "rule"),
                      OmegaEnvelope.text(change, "why")));
        })
        .list();
  }

  private static BigDecimal rate(Map<String, Object> b, String key) {
    return !b.containsKey(key) || "none".equals(b.get(key))
        ? null
        : new BigDecimal(OmegaEnvelope.text(b, key));
  }

  private static List<Reviewed> reviewedRows(Map<String, Object> b, String list, String value) {
    Map<String, Object> rows = new TreeMap<>(OmegaEnvelope.map(b, list));
    return rows.keySet().stream()
        .map(place -> OmegaEnvelope.map(rows, place))
        .map(x ->
            new Reviewed(
                OmegaEnvelope.text(x, "symbol"),
                rate(x, value),
                x.containsKey("headline") ? given(x, "headline") : null,
                given(x, "why")))
        .toList();
  }

  /** The current breaking headlines. Runs in the inbox transaction. */
  /** News by company: what the holding suggestions read. Runs in the inbox transaction. */
  void shareNews(String messageId, String correlation, Instant receivedAt, Map<String, Object> b) {
    if (!b.keySet().equals(SHARE_NEWS_KEYS)) {
      throw new Refused("PAYLOAD_FIELDS");
    }
    if (!PROVENANCE.equals(b.get("provenance"))) {
      throw new Refused("TRACK");
    }
    String madeAt = OmegaEnvelope.text(b, "made_at");
    Instant made = OmegaEnvelope.instant(madeAt);
    Map<String, Object> items = new TreeMap<>(OmegaEnvelope.map(b, "items"));
    if (!"omega.gainers.share-news".equals(b.get("schema"))
        || !"1".equals(b.get("version"))
        || !NEWS_LABEL.equals(b.get("label"))
        || !"false".equals(b.get("actionable"))
        || !correlation.equals(b.get("share_id"))
        || !correlation.equals(OmegaEnvelope.digest(List.of("share-news", madeAt)))
        || items.isEmpty()
        || items.size() > MAX_SHARE_STORIES
        || !List.copyOf(items.keySet()).equals(ranks(items.size()))) {
      throw new Refused("SHARE_NEWS");
    }
    for (String place : items.keySet()) {
      Map<String, Object> story = OmegaEnvelope.map(items, place);
      if (!story.keySet().equals(SHARE_STORY_KEYS)) {
        throw new Refused("SHARE_NEWS");
      }
      String effect = OmegaEnvelope.text(story, "effect");
      String grave = OmegaEnvelope.text(story, "grave");
      String link = OmegaEnvelope.text(story, "link");
      Instant at = OmegaEnvelope.instant(OmegaEnvelope.text(story, "at"));
      if (OmegaEnvelope.text(story, "symbol").isBlank()
          || OmegaEnvelope.text(story, "headline").isBlank()
          || OmegaEnvelope.text(story, "source").isBlank()
          || OmegaEnvelope.text(story, "reason").isBlank()
          || !link.matches(LINK)
          || !Set.of("good", "bad", "unclear").contains(effect)
          || !Set.of("true", "false").contains(grave)
          || grave.equals("true") && !effect.equals("bad")
          || at.isAfter(made)) {
        throw new Refused("SHARE_NEWS");
      }
      jdbc.sql(
              """
              insert into omega_share_news (message_id, place, made_at, received_at, symbol, at,
                  headline, link, source, reason, effect, grave)
              values (:message, :place, :made, :received, :symbol, :at, :headline, :link, :source,
                  :reason, :effect, :grave)
              """)
          .param("message", messageId)
          .param("place", place)
          .param("made", Timestamp.from(made))
          .param("received", Timestamp.from(receivedAt))
          .param("symbol", OmegaEnvelope.text(story, "symbol"))
          .param("at", Timestamp.from(at))
          .param("headline", OmegaEnvelope.text(story, "headline"))
          .param("link", link.equals("none") ? null : link)
          .param("source", OmegaEnvelope.text(story, "source"))
          .param("reason", OmegaEnvelope.text(story, "reason"))
          .param("effect", effect)
          .param("grave", grave.equals("true"))
          .update();
    }
  }

  void breaking(String messageId, String correlation, Instant receivedAt, Map<String, Object> b) {
    if (!b.keySet().equals(FLASH_KEYS)) {
      throw new Refused("PAYLOAD_FIELDS");
    }
    if (!PROVENANCE.equals(b.get("provenance"))) {
      throw new Refused("TRACK");
    }
    String madeAt = OmegaEnvelope.text(b, "made_at");
    Instant made = OmegaEnvelope.instant(madeAt);
    Map<String, Object> items = new TreeMap<>(OmegaEnvelope.map(b, "items"));
    if (!"omega.gainers.breaking".equals(b.get("schema"))
        || !"1".equals(b.get("version"))
        || !FLASH_LABEL.equals(b.get("label"))
        || !"false".equals(b.get("actionable"))
        || !correlation.equals(b.get("breaking_id"))
        || !correlation.equals(OmegaEnvelope.digest(List.of("breaking", madeAt)))
        || items.size() > MAX_HEADLINES
        || !List.copyOf(items.keySet()).equals(ranks(items.size()))) {
      throw new Refused("BREAKING");
    }
    for (String rank : items.keySet()) {
      Map<String, Object> item = OmegaEnvelope.map(items, rank);
      if (!item.keySet().equals(HEADLINE_KEYS)
          || OmegaEnvelope.text(item, "headline").isBlank()
          || !OmegaEnvelope.text(item, "link").matches(LINK)
          || OmegaEnvelope.text(item, "sources").isBlank()
          || !OmegaEnvelope.text(item, "publishers").matches("[1-9][0-9]?")
          || OmegaEnvelope.instant(OmegaEnvelope.text(item, "at")).isAfter(made)) {
        throw new Refused("BREAKING");
      }
    }
    int added =
        jdbc.sql(
                """
                insert into omega_breaking_news (message_id, made_at, received_at, items)
                values (:message, :made, :received, cast(:items as jsonb)) on conflict do nothing
                """)
            .param("message", messageId)
            .param("made", Timestamp.from(made))
            .param("received", Timestamp.from(receivedAt))
            .param("items", OmegaCanonical.of(items))
            .update();
    if (added != 1) {
      throw new Refused("BREAKING_FROZEN");
    }
  }

  Breaking latestBreaking() {
    return jdbc.sql(
            "select made_at, items::text from omega_breaking_news order by made_at desc limit 1")
        .query((rs, row) -> {
          Map<String, Object> items = new TreeMap<>(OmegaEnvelope.parse(rs.getString(2)));
          return new Breaking(
              rs.getTimestamp(1).toInstant(),
              items.keySet().stream().map(r -> headline(OmegaEnvelope.map(items, r))).toList());
        })
        .optional()
        .orElse(new Breaking(null, List.of()));
  }

  private static Headline headline(Map<String, Object> item) {
    String link = OmegaEnvelope.text(item, "link");
    return new Headline(
        OmegaEnvelope.text(item, "headline"),
        link.equals("none") ? null : link,
        OmegaEnvelope.instant(OmegaEnvelope.text(item, "at")),
        OmegaEnvelope.text(item, "sources"),
        Integer.parseInt(OmegaEnvelope.text(item, "publishers")));
  }

  Optional<News> latestNews() {
    return jdbc.sql(
            """
            select n.session, n.made_at, n.stories, n.items::text, n.moves::text,
                   (select f.made_at from omega_news_watch f where f.session = n.session and f.frozen)
            from omega_news_watch n order by n.session desc, n.made_at desc limit 1
            """)
        .query((rs, row) -> {
          Map<String, Object> items = new TreeMap<>(OmegaEnvelope.parse(rs.getString(4)));
          Map<String, Object> moves = OmegaEnvelope.parse(rs.getString(5));
          Timestamp frozen = rs.getTimestamp(6);
          return new News(
              rs.getObject(1, LocalDate.class),
              rs.getTimestamp(2).toInstant(),
              frozen == null ? null : frozen.toInstant(),
              rs.getInt(3),
              items.keySet().stream()
                  .map(rank -> newsItem(OmegaEnvelope.map(items, rank), moves))
                  .toList());
        })
        .optional();
  }

  private static NewsItem newsItem(Map<String, Object> item, Map<String, Object> moves) {
    String link = OmegaEnvelope.text(item, "link");
    Map<String, Object> shares = new TreeMap<>(OmegaEnvelope.map(item, "shares"));
    return new NewsItem(
        OmegaEnvelope.text(item, "headline"),
        link.equals("none") ? null : link,
        OmegaEnvelope.instant(OmegaEnvelope.text(item, "at")),
        OmegaEnvelope.text(item, "tone"),
        OmegaEnvelope.text(item, "sources"),
        shares.keySet().stream()
            .map(s -> {
              String move = OmegaEnvelope.text(moves, s);
              return new NewsShare(
                  s,
                  OmegaEnvelope.text(shares, s),
                  move.equals("unknown") ? null : new BigDecimal(move));
            })
            .toList());
  }

  private static LocalDate session(Map<String, Object> b) {
    try {
      return LocalDate.parse(OmegaEnvelope.text(b, "session"));
    } catch (java.time.format.DateTimeParseException e) {
      throw new Refused("SESSION");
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
    LocalDate session = session(b);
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
