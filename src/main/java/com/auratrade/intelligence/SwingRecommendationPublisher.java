package com.auratrade.intelligence;

import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.strategy.TradingStyle;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Unwired Slice 4 research publication path. No account or order dependencies. */
final class SwingRecommendationPublisher {
  private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final TradingCalendar calendar;
  private final ObjectMapper json;
  private final Clock clock;

  SwingRecommendationPublisher(
      JdbcClient jdbc,
      TransactionTemplate transactions,
      TradingCalendar calendar,
      ObjectMapper json,
      Clock clock) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.calendar = calendar;
    this.json = json;
    this.clock = clock;
  }

  record Result(long recommendationId, int revision, boolean changed) {}

  private record Source(
      String strategy,
      String version,
      LocalDate session,
      Instant completed,
      String status,
      String style,
      String plan,
      int rank) {}

  private record Previous(
      int revision, String state, Instant observed, String plan, int rank, boolean partial) {}

  /** Publish one stored passing evaluation. Header and revision commit together. */
  Result publish(long runId, long instrumentId) {
    return transactions.execute(tx -> publishInTransaction(runId, instrumentId));
  }

  private Result publishInTransaction(long runId, long instrumentId) {
    Source source =
        jdbc.sql(
                """
                select r.strategy_id, r.strategy_version, r.session_date, r.completed_at,
                       r.status, v.descriptor->>'style', e.trade_plan::text,
                       (select count(*) from strategy_evaluation p
                        where p.run_id = r.id and p.evaluation_status = 'PASSED'
                          and (p.score > e.score or
                               (p.score = e.score and p.instrument_id < e.instrument_id))) + 1
                from strategy_run r
                join strategy_version v on v.strategy_id = r.strategy_id
                  and v.version = r.strategy_version
                join strategy_evaluation e on e.run_id = r.id
                where r.id = :run and e.instrument_id = :instrument
                  and e.evaluation_status = 'PASSED'
                  and r.status in ('COMPLETED', 'PARTIAL')
                  and r.data_as_of = r.session_date
                """)
            .param("run", runId)
            .param("instrument", instrumentId)
            .query((rs, n) ->
                new Source(
                    rs.getString(1),
                    rs.getString(2),
                    rs.getObject(3, LocalDate.class),
                    rs.getTimestamp(4).toInstant(),
                    rs.getString(5),
                    rs.getString(6),
                    rs.getString(7),
                    rs.getInt(8)))
            .optional()
            .orElseThrow(() -> new IllegalArgumentException("no publishable evaluation"));
    if (!"SWING".equals(source.style()) || !calendar.isTradingDay(source.session())) {
      throw new IllegalArgumentException("not a valid swing session");
    }
    JsonNode plan = json.readTree(source.plan());
    int validSessions = plan.path("entry").path("validSessions").asInt();
    if (validSessions < 1 || validSessions > 252) {
      throw new IllegalArgumentException("invalid entry validity");
    }
    LocalDate expirySession = source.session();
    for (int i = 0; i < validSessions; i++) {
      expirySession = calendar.nextTradingDay(expirySession);
      if (calendar.isSpecialSession(expirySession)) {
        throw new IllegalArgumentException("special session hours unavailable");
      }
    }
    Instant expiry = expirySession.atTime(TradingCalendar.SESSION_CLOSE).atZone(IST).toInstant();
    Instant now = clock.instant();
    if (now.isBefore(source.completed()) || !now.isBefore(expiry)) {
      throw new IllegalArgumentException("evaluation outside publication validity");
    }
    String setup = source.session().toString();
    jdbc.sql(
            """
            insert into recommendation
              (strategy_id, strategy_version, instrument_id, style,
               signal_session, setup_key, first_published_at)
            values (:strategy, :version, :instrument, 'SWING', :session, :setup, :now)
            on conflict (strategy_id, strategy_version, instrument_id, setup_key) do nothing
            """)
        .param("strategy", source.strategy())
        .param("version", source.version())
        .param("instrument", instrumentId)
        .param("session", source.session())
        .param("setup", setup)
        .param("now", Timestamp.from(now))
        .update();
    long id =
        jdbc.sql(
                """
                select id from recommendation
                where strategy_id = :strategy and strategy_version = :version
                  and instrument_id = :instrument and setup_key = :setup
                for update
                """)
            .param("strategy", source.strategy())
            .param("version", source.version())
            .param("instrument", instrumentId)
            .param("setup", setup)
            .query(Long.class)
            .single();
    // A superseded run must not overwrite a more recent evaluation.
    long latest =
        jdbc.sql(
                """
                select max(id) from strategy_run
                where strategy_id = :strategy and strategy_version = :version
                  and session_date = :session
                """)
            .param("strategy", source.strategy())
            .param("version", source.version())
            .param("session", source.session())
            .query(Long.class)
            .single();
    if (latest != runId) {
      throw new IllegalArgumentException("superseded evaluation");
    }
    var previous =
        jdbc.sql(
                """
                select rr.revision, rr.state, rr.observed_at, e.trade_plan::text,
                       rr.rank_in_run, rr.warnings @> '["PARTIAL_RUN"]'::jsonb
                from recommendation_revision rr
                join strategy_evaluation e on e.run_id = rr.run_id
                  and e.instrument_id = rr.instrument_id
                where rr.recommendation_id = :id
                order by rr.revision desc limit 1
                """)
            .param("id", id)
            .query((rs, n) ->
                new Previous(
                    rs.getInt(1),
                    rs.getString(2),
                    rs.getTimestamp(3).toInstant(),
                    rs.getString(4),
                    rs.getInt(5),
                    rs.getBoolean(6)))
            .optional();
    boolean partial = "PARTIAL".equals(source.status());
    var next = observation(plan, source.completed(), source.rank(), partial);
    int revision = 1;
    if (previous.isPresent()) {
      Previous before = previous.get();
      if (!"PUBLISHED".equals(before.state())) {
        return new Result(id, before.revision(), false);
      }
      var prior =
          observation(
              json.readTree(before.plan()), before.observed(), before.rank(), before.partial());
      var decision =
          RecommendationPolicy.decide(
              TradingStyle.SWING, prior, next, new BigDecimal("0.25"), 5, Duration.ofMinutes(5));
      if (decision != RecommendationPolicy.Decision.REVISE) {
        return new Result(id, before.revision(), false);
      }
      revision = before.revision() + 1;
    }
    String eventKey =
        java.util.HexFormat.of()
            .formatHex(
                digest(
                    (runId + ":" + instrumentId + ":PUBLISHED")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    jdbc.sql(
            """
            insert into recommendation_revision
              (recommendation_id, revision, run_id, instrument_id, state, session_date,
               observed_at, published_at, valid_until, change_reason, event_key, rank_in_run, warnings)
            values (:id, :revision, :run, :instrument, 'PUBLISHED', :session,
              :observed, :now, :expiry, :reason, :event, :rank, cast(:warnings as jsonb))
            """)
        .param("id", id)
        .param("revision", revision)
        .param("run", runId)
        .param("instrument", instrumentId)
        .param("session", source.session())
        .param("observed", Timestamp.from(source.completed()))
        .param("now", Timestamp.from(now))
        .param("expiry", Timestamp.from(expiry))
        .param("reason", revision == 1 ? "NEW" : "MATERIAL_CHANGE")
        .param("event", eventKey)
        .param("rank", source.rank())
        .param("warnings", partial ? "[\"PARTIAL_RUN\"]" : "[]")
        .update();
    return new Result(id, revision, true);
  }

  private static RecommendationPolicy.Observation observation(
      JsonNode plan, Instant observed, int rank, boolean partial) {
    BigDecimal trigger = new BigDecimal(plan.path("entry").path("trigger").asText());
    BigDecimal stop = new BigDecimal(plan.path("stop").asText());
    BigDecimal risk = trigger.subtract(stop);
    List<BigDecimal> targets = new ArrayList<>();
    for (JsonNode target : plan.path("targets")) {
      targets.add(trigger.add(risk.multiply(new BigDecimal(target.path("rMultiple").asText()))));
    }
    return new RecommendationPolicy.Observation(
        RecommendationPolicy.State.PUBLISHED,
        observed,
        trigger,
        stop,
        targets,
        rank,
        partial ? Set.of("PARTIAL_RUN") : Set.of());
  }

  private static byte[] digest(byte[] bytes) {
    try {
      return java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
