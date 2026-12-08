package com.auratrade.intelligence;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Bounded research-only view of the latest revision of each recommendation identity. */
final class CurrentRecommendationReader {
  private final JdbcClient jdbc;

  CurrentRecommendationReader(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  record Current(
      long id,
      int revision,
      long runId,
      long instrumentId,
      String symbol,
      String state,
      Integer rank,
      Instant publishedAt,
      Instant validUntil,
      String planJson,
      String warningsJson) {}

  /**
   * Read one exact strategy version and signal session. Terminal revisions are never replaced by
   * older published revisions when filtering. Rank is the original evaluation rank.
   */
  List<Current> find(
      String strategy, String version, String style, LocalDate session, String state, int limit) {
    if (strategy == null || strategy.isBlank() || version == null || version.isBlank()) {
      throw new IllegalArgumentException("strategy version required");
    }
    if (!"SWING".equals(style) && !"INTRADAY".equals(style)) {
      throw new IllegalArgumentException("invalid trading style");
    }
    if (session == null || limit < 1 || limit > 100) {
      throw new IllegalArgumentException("invalid recommendation query");
    }
    return jdbc.sql(
            """
            select h.id,rr.revision,rr.run_id,h.instrument_id,e.symbol,rr.state,
                   rr.rank_in_run,rr.published_at,rr.valid_until,e.trade_plan::text,rr.warnings::text
            from recommendation h
            join lateral (
              select * from recommendation_revision x
              where x.recommendation_id=h.id order by x.revision desc limit 1
            ) rr on true
            join strategy_evaluation e on e.run_id=rr.run_id and e.instrument_id=rr.instrument_id
            where h.strategy_id=:strategy and h.strategy_version=:version
              and h.style=:style and h.signal_session=:session
              and (:state='ALL' or rr.state=:state)
            order by rr.rank_in_run nulls last,h.id
            limit :limit
            """)
        .param("strategy", strategy)
        .param("version", version)
        .param("style", style)
        .param("session", session)
        .param("state", state == null ? "ALL" : state)
        .param("limit", limit)
        .query((rs, n) ->
            new Current(
                rs.getLong(1),
                rs.getInt(2),
                rs.getLong(3),
                rs.getLong(4),
                rs.getString(5),
                rs.getString(6),
                rs.getObject(7, Integer.class),
                rs.getTimestamp(8).toInstant(),
                rs.getTimestamp(9).toInstant(),
                rs.getString(10),
                rs.getString(11)))
        .list();
  }

  record Overview(
      long id,
      int revision,
      long runId,
      long instrumentId,
      String symbol,
      String strategy,
      String version,
      String style,
      String state,
      Integer rank,
      LocalDate signalSession,
      Instant firstPublishedAt,
      Instant publishedAt,
      Instant validUntil,
      int planRevision,
      String planJson,
      String targetPricesJson,
      String warningsJson) {}

  /** Latest persisted state; the last published plan remains visible after withdrawal. */
  List<Overview> recent(String style, String state, int limit) {
    if (!"SWING".equals(style) && !"INTRADAY".equals(style)) {
      throw new IllegalArgumentException("invalid trading style");
    }
    if (limit < 1 || limit > 100) {
      throw new IllegalArgumentException("invalid recommendation limit");
    }
    if (!java.util.Set.of(
            "ALL", "PUBLISHED", "TRIGGERED", "INVALIDATED", "EXPIRED", "WITHDRAWN", "STALE")
        .contains(state)) {
      throw new IllegalArgumentException("invalid recommendation state");
    }
    return jdbc.sql(
            """
            select h.id,rr.revision,rr.run_id,h.instrument_id,e.symbol,h.strategy_id,
                   h.strategy_version,h.style,rr.state,rr.rank_in_run,h.signal_session,
                   h.first_published_at,rr.published_at,rr.valid_until,p.revision,
                   e.trade_plan::text,
                   case when h.style='SWING' then coalesce((
                     select jsonb_agg(
                       (e.trade_plan->'entry'->>'trigger')::numeric +
                       (t->>'rMultiple')::numeric *
                       ((e.trade_plan->'entry'->>'trigger')::numeric -
                        (e.trade_plan->>'stop')::numeric) order by ord)
                     from jsonb_array_elements(
                       coalesce(e.trade_plan->'targets','[]'::jsonb))
                       with ordinality as targets(t,ord)
                   ),'[]'::jsonb)
                   when e.trade_plan->'target' is not null
                     then jsonb_build_array(e.trade_plan->'target')
                   else '[]'::jsonb end::text,
                   rr.warnings::text
            from recommendation h
            join lateral (
              select * from recommendation_revision
              where recommendation_id=h.id order by revision desc limit 1
            ) rr on true
            join lateral (
              select * from recommendation_revision
              where recommendation_id=h.id and state='PUBLISHED'
              order by revision desc limit 1
            ) p on true
            join strategy_evaluation e on e.run_id=p.run_id and e.instrument_id=h.instrument_id
            where h.style=:style and (:state='ALL' or rr.state=:state)
            order by rr.published_at desc,h.id desc
            limit :limit
            """)
        .param("style", style)
        .param("state", state)
        .param("limit", limit)
        .query((rs, n) ->
            new Overview(
                rs.getLong(1),
                rs.getInt(2),
                rs.getLong(3),
                rs.getLong(4),
                rs.getString(5),
                rs.getString(6),
                rs.getString(7),
                rs.getString(8),
                rs.getString(9),
                rs.getObject(10, Integer.class),
                rs.getObject(11, LocalDate.class),
                rs.getTimestamp(12).toInstant(),
                rs.getTimestamp(13).toInstant(),
                rs.getTimestamp(14).toInstant(),
                rs.getInt(15),
                rs.getString(16),
                rs.getString(17),
                rs.getString(18)))
        .list();
  }
}
