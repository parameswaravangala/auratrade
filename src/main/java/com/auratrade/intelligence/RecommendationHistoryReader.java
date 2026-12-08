package com.auratrade.intelligence;

import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Read-only research history. No execution eligibility is implied by a published state. */
final class RecommendationHistoryReader {
  private final JdbcClient jdbc;

  RecommendationHistoryReader(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  record Revision(
      int revision,
      long runId,
      String state,
      Instant observedAt,
      Instant publishedAt,
      Instant validUntil,
      String reason,
      String warningsJson,
      String lifecycleEvidenceJson,
      Long marketEvidenceId) {}

  /** Bounded, newest-first history. The revision cursor is exclusive. */
  List<Revision> history(long recommendationId, int beforeRevision, int limit) {
    if (recommendationId <= 0 || beforeRevision <= 0 || limit < 1 || limit > 100) {
      throw new IllegalArgumentException("invalid history request");
    }
    return jdbc.sql(
            """
            select revision,run_id,state,observed_at,published_at,valid_until,change_reason,
                   warnings::text,lifecycle_evidence::text,market_evidence_id
            from recommendation_revision
            where recommendation_id=:id and revision<:before
            order by revision desc limit :limit
            """)
        .param("id", recommendationId)
        .param("before", beforeRevision)
        .param("limit", limit)
        .query((rs, n) ->
            new Revision(
                rs.getInt(1),
                rs.getLong(2),
                rs.getString(3),
                rs.getTimestamp(4).toInstant(),
                rs.getTimestamp(5).toInstant(),
                rs.getTimestamp(6).toInstant(),
                rs.getString(7),
                rs.getString(8),
                rs.getString(9),
                rs.getObject(10, Long.class)))
        .list();
  }
}
