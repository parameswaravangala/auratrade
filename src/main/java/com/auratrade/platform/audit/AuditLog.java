package com.auratrade.platform.audit;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes and reads {@code audit_event} (ADR 0079). Rows are only ever inserted; the database
 * rejects updates and deletes. Callers write inside their own transaction where they have one, so a
 * change and its audit row commit together. Time comes from the injected clock.
 */
public class AuditLog {

  public static final String CORRELATION_ID = "correlationId";

  /** One audit row. {@code details} is a small JSON object written by code. */
  public record Entry(
      long id,
      Instant at,
      String actor,
      String action,
      String targetType,
      String targetId,
      Long accountId,
      Map<String, Object> details) {}

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

  private final JdbcClient jdbc;
  private final Clock clock;

  public AuditLog(JdbcClient jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  /**
   * Records one action.
   *
   * @param details may be null; null values inside are kept as JSON null
   */
  public void record(
      String actor,
      String action,
      String targetType,
      Object targetId,
      Long accountId,
      Map<String, ?> details) {
    String who = actor == null || actor.isBlank() ? "system" : actor.strip();
    if (who.length() > 100) {
      who = who.substring(0, 100);
    }
    Map<String, Object> recorded = new LinkedHashMap<>();
    if (details != null) {
      recorded.putAll(details);
    }
    String correlationId = MDC.get(CORRELATION_ID);
    if (correlationId != null) {
      recorded.put(CORRELATION_ID, correlationId);
    }
    jdbc.sql(
            """
            insert into audit_event (at, actor, action, target_type, target_id, account_id, details)
            values (:at, :actor, :action, :tt, :tid, :acc, cast(:d as jsonb))
            """)
        .param("at", Timestamp.from(clock.instant()))
        .param("actor", who)
        .param("action", action)
        .param("tt", targetType)
        .param("tid", targetId == null ? null : targetId.toString())
        .param("acc", accountId)
        .param("d", JSON.writeValueAsString(recorded))
        .update();
  }

  /** Builds a details map that keeps insertion order and allows null values. */
  public static Map<String, Object> details(Object... keyValues) {
    Map<String, Object> m = new LinkedHashMap<>();
    for (int i = 0; i + 1 < keyValues.length; i += 2) {
      m.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
    }
    return m;
  }

  /** Newest first, optionally only one account's rows or one actor's. */
  public List<Entry> recent(int limit, Long accountId, String actor) {
    return jdbc.sql(
            """
            select id, at, actor, action, target_type, target_id, account_id, details::text
              from audit_event
             where (cast(:acc as bigint) is null or account_id = :acc)
               and (cast(:actor as text) is null or actor = :actor)
             order by at desc, id desc
             limit :limit
            """)
        .param("acc", accountId)
        .param("actor", actor)
        .param("limit", Math.max(1, Math.min(limit, 500)))
        .query(AuditLog::entry)
        .list();
  }

  /** What was done to one target in [since, until), newest first. */
  public List<Entry> forTarget(
      String targetType, String targetId, Instant since, Instant until, int limit) {
    return jdbc.sql(
            """
            select id, at, actor, action, target_type, target_id, account_id, details::text
              from audit_event
             where target_type = :type and target_id = :target and at >= :since and at < :until
             order by at desc, id desc
             limit :limit
            """)
        .param("type", targetType)
        .param("target", targetId)
        .param("since", Timestamp.from(since))
        .param("until", Timestamp.from(until))
        .param("limit", Math.max(1, Math.min(limit, 500)))
        .query(AuditLog::entry)
        .list();
  }

  public java.util.Optional<Entry> latestPaperEvaluation(long accountId, Instant asOf) {
    return jdbc.sql(
            """
            select a.id, a.at, a.actor, a.action, a.target_type, a.target_id, a.account_id, a.details::text
            from audit_event a
            where a.account_id = :account and a.action = 'PAPER_EVALUATED' and a.at <= :asOf
            order by a.at desc, a.id desc limit 1
            """)
        .param("account", accountId)
        .param("asOf", Timestamp.from(asOf))
        .query(AuditLog::entry)
        .optional();
  }

  /** Evaluations and journaled order decisions for one account's trading-session cohort. */
  public List<Entry> paperActivity(long accountId, LocalDate session) {
    return jdbc.sql(
            """
            select a.id, a.at, a.actor, a.action, a.target_type, a.target_id, a.account_id, a.details::text
            from audit_event a
            where a.account_id = :account
              and ((a.action = 'PAPER_EVALUATED'
                    and (a.details ->> 'session' = :day or a.details ->> 'orderSession' = :day
                      or exists (
                        select 1 from paper_order o
                        left join paper_strategy_exit x on x.exit_order_id = o.id
                        where o.account_id = :account and o.fill_date = :session
                          and a.details -> 'entryOrders'
                              @> jsonb_build_array(coalesce(x.entry_order_id, o.id))
                      )))
                or (a.action in ('RECOMMENDATION_DECISION_PREVIEW', 'PAPER_RUNTIME',
                                 'ACCOUNT_STATUS_CHANGED')
                    and (a.at at time zone 'Asia/Kolkata')::date = :session)
                or (a.action = 'PAPER_TRIGGERED'
                    and cast(cast(a.details ->> 'observedAt' as timestamptz)
                      at time zone 'Asia/Kolkata' as date) = :session)
                or (a.target_type = 'PAPER_ORDER'
                    and a.action in ('ORDER_APPROVED', 'ORDER_REJECTED', 'ORDER_FILLED')
                    and exists (
                      select 1 from paper_order o
                      where o.account_id = :account and cast(o.id as text) = a.target_id
                        and (o.fill_date = :session or (a.action = 'ORDER_APPROVED' and exists (
                          select 1 from paper_strategy_authorization p
                          where p.entry_order_id = o.id
                            and (p.first_session = :session or (o.status = 'APPROVED'
                              and :session between p.first_session and p.last_session))
                        )))
                    )))
            order by a.at desc, a.id desc limit 500
            """)
        .param("account", accountId)
        .param("session", session)
        .param("day", session.toString())
        .query(AuditLog::entry)
        .list();
  }

  private static Entry entry(ResultSet rs, int row) throws SQLException {
    return new Entry(
        rs.getLong(1),
        rs.getTimestamp(2).toInstant(),
        rs.getString(3),
        rs.getString(4),
        rs.getString(5),
        rs.getString(6),
        rs.getObject(7, Long.class),
        JSON.readValue(rs.getString(8), MAP));
  }
}
