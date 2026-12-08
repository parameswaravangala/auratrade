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
}
