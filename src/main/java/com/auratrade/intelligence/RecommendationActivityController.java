package com.auratrade.intelligence;

import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Authenticated research evidence, independent of trading and transport acknowledgements. */
@RestController
@RequestMapping("/api/v1/recommendations")
final class RecommendationActivityController {
  private final JdbcClient jdbc;

  RecommendationActivityController(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  record Activity(
      long id,
      long recommendationId,
      int revision,
      String symbol,
      String strategy,
      String version,
      String style,
      String state,
      String reason,
      Instant publishedAt) {}

  @GetMapping("/activity")
  List<Activity> activity() {
    return jdbc.sql(
            """
            select o.id,h.id,r.revision,i.trading_symbol,h.strategy_id,h.strategy_version,
                   h.style,r.state,r.change_reason,r.published_at
            from recommendation_outbox o
            join recommendation_revision r on r.recommendation_id=o.recommendation_id
              and r.revision=o.revision
            join recommendation h on h.id=r.recommendation_id
            join instrument i on i.id=h.instrument_id
            order by o.recorded_at desc,o.id desc limit 100
            """)
        .query((rs, n) ->
            new Activity(
                rs.getLong(1),
                rs.getLong(2),
                rs.getInt(3),
                rs.getString(4),
                rs.getString(5),
                rs.getString(6),
                rs.getString(7),
                rs.getString(8),
                rs.getString(9),
                rs.getTimestamp(10).toInstant()))
        .list();
  }

  record DecisionTrace(
      String evaluationJson,
      String runJson,
      String strategyJson,
      String marketEvidenceJson) {}

  @GetMapping("/{id}/revisions/{revision}/trace")
  DecisionTrace trace(@PathVariable long id, @PathVariable int revision) {
    return jdbc.sql(
            """
            select to_jsonb(e)::text,
                   jsonb_build_object(
                     'runId',s.id,'session',s.session_date,'status',s.status,
                     'provider',s.provider,'dataAsOf',s.data_as_of,
                     'universeScope',s.universe_scope,'universeCount',s.universe_count,
                     'universeHash',s.universe_hash,'coveragePct',s.coverage_pct,
                     'regimeSnapshotIds',s.regime_snapshot_ids,'regimeReadSeq',s.regime_read_seq,
                     'inputHash',s.input_hash,'startedAt',s.started_at,
                     'completedAt',s.completed_at,'appVersion',s.app_version)::text,
                   jsonb_build_object(
                     'strategyId',v.strategy_id,'version',v.version,
                     'descriptor',v.descriptor,'parameters',v.parameters)::text,
                   to_jsonb(m)::text
            from recommendation_revision r
            join recommendation h on h.id=r.recommendation_id
            join strategy_run s on s.id=r.run_id
            join strategy_evaluation e on e.run_id=r.run_id and e.instrument_id=r.instrument_id
            join strategy_version v on v.strategy_id=h.strategy_id and v.version=h.strategy_version
            left join recommendation_market_evidence m on m.id=r.market_evidence_id
              and m.recommendation_id=r.recommendation_id
            where r.recommendation_id=:id and r.revision=:revision
            """)
        .param("id", id)
        .param("revision", revision)
        .query((rs, n) ->
            new DecisionTrace(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)))
        .optional()
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
  }

  @GetMapping("/{id}/history")
  List<RecommendationHistoryReader.Revision> history(@PathVariable long id) {
    return new RecommendationHistoryReader(jdbc).history(id, Integer.MAX_VALUE, 100);
  }
}
