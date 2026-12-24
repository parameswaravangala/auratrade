package com.auratrade.intelligence;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Persistence for immutable strategy versions, terminal runs, and per-instrument outcomes. */
final class StrategyRunRepository {
  record RunRow(
      long id,
      String status,
      int evaluationCount,
      int coveredCount,
      BigDecimal coveragePct,
      int tooNewCount) {}

  record RunInsert(
      String strategyId,
      String version,
      LocalDate session,
      String status,
      String provider,
      String universeScope,
      int universeCount,
      String universeHash,
      LocalDate dataAsOf,
      long regimeReadSeq,
      String regimeSnapshotIdsJson,
      String canonicalInputsJson,
      String inputHash,
      String idempotencyKey,
      int evaluationCount,
      int coveredCount,
      int passedCount,
      int partialCount,
      int failedCount,
      int notEvaluatedCount,
      int skippedCount,
      int errorCount,
      BigDecimal coveragePct,
      String failureCode,
      String failureDetail,
      Long supersedesRunId,
      String appVersion,
      Instant startedAt,
      Instant completedAt) {}

  record EvaluationInsert(
      long instrumentId,
      String symbol,
      String status,
      BigDecimal score,
      String explanation,
      String conditionsJson,
      String planJson,
      String errorDetail) {}

  private final JdbcClient jdbc;
  private final NamedParameterJdbcTemplate batch;

  StrategyRunRepository(JdbcClient jdbc, NamedParameterJdbcTemplate batch) {
    this.jdbc = jdbc;
    this.batch = batch;
  }

  void ensureVersion(
      String id,
      String version,
      String name,
      String description,
      String descriptorJson,
      String parametersJson,
      Instant now) {
    jdbc.sql(
            """
            insert into strategy_version
              (strategy_id, version, name, description, descriptor, parameters, registered_at)
            values (:id, :version, :name, :description, cast(:descriptor as jsonb),
                    cast(:parameters as jsonb), :now)
            on conflict (strategy_id, version) do nothing
            """)
        .param("id", id)
        .param("version", version)
        .param("name", name)
        .param("description", description)
        .param("descriptor", descriptorJson)
        .param("parameters", parametersJson)
        .param("now", Timestamp.from(now))
        .update();
    boolean matches =
        jdbc.sql(
                """
                select name = :name and description = :description
                   and descriptor = cast(:descriptor as jsonb)
                   and parameters = cast(:parameters as jsonb)
                from strategy_version where strategy_id = :id and version = :version
                """)
            .param("id", id)
            .param("version", version)
            .param("name", name)
            .param("description", description)
            .param("descriptor", descriptorJson)
            .param("parameters", parametersJson)
            .query(Boolean.class)
            .single();
    if (!matches)
      throw new IllegalStateException(
          "immutable strategy version changed without a version bump: " + id + "@" + version);
  }

  Optional<RunRow> findByIdempotencyKey(String key) {
    return jdbc.sql(
            "select id, status, evaluation_count, covered_count, coverage_pct,"
                + " coalesce((canonical_inputs->>'tooNewCount')::int, 0) "
                + "from strategy_run where idempotency_key = :key")
        .param("key", key)
        .query((rs, n) ->
            new RunRow(
                rs.getLong(1),
                rs.getString(2),
                rs.getInt(3),
                rs.getInt(4),
                rs.getBigDecimal(5),
                rs.getInt(6)))
        .optional();
  }

  Optional<Long> latestRunId(String id, String version, LocalDate session) {
    return jdbc.sql(
            """
            select id from strategy_run
            where strategy_id = :id and strategy_version = :version and session_date = :session
            order by id desc limit 1
            """)
        .param("id", id)
        .param("version", version)
        .param("session", session)
        .query(Long.class)
        .optional();
  }

  boolean latestRunCompleted(String id, String version, LocalDate session) {
    return jdbc.sql(
            """
            select status = 'COMPLETED' from strategy_run
            where strategy_id = :id and strategy_version = :version and session_date = :session
            order by id desc limit 1
            """)
        .param("id", id)
        .param("version", version)
        .param("session", session)
        .query(Boolean.class)
        .optional()
        .orElse(false);
  }

  Optional<Long> insertRun(RunInsert r) {
    return jdbc.sql(
            """
            insert into strategy_run
              (strategy_id, strategy_version, session_date, status, provider, universe_scope,
               universe_count, universe_hash, data_as_of, regime_read_seq, regime_snapshot_ids,
               canonical_inputs, input_hash, idempotency_key, evaluation_count, covered_count,
               passed_count, partial_count, failed_count, not_evaluated_count, skipped_count,
               error_count, coverage_pct, failure_code, failure_detail, supersedes_run_id,
               app_version, started_at, completed_at)
            values
              (:strategyId, :version, :session, :status, :provider, :scope, :universeCount,
               :universeHash, :dataAsOf, :regimeReadSeq, cast(:regimeIds as jsonb),
               cast(:inputs as jsonb), :inputHash, :key, :evaluationCount, :coveredCount,
               :passedCount, :partialCount, :failedCount, :notEvaluatedCount, :skippedCount,
               :errorCount, :coveragePct, :failureCode, :failureDetail, :supersedesRunId,
               :appVersion, :startedAt, :completedAt)
            on conflict (idempotency_key) do nothing returning id
            """)
        .param("strategyId", r.strategyId())
        .param("version", r.version())
        .param("session", r.session())
        .param("status", r.status())
        .param("provider", r.provider())
        .param("scope", r.universeScope())
        .param("universeCount", r.universeCount())
        .param("universeHash", r.universeHash())
        .param("dataAsOf", r.dataAsOf())
        .param("regimeReadSeq", r.regimeReadSeq())
        .param("regimeIds", r.regimeSnapshotIdsJson())
        .param("inputs", r.canonicalInputsJson())
        .param("inputHash", r.inputHash())
        .param("key", r.idempotencyKey())
        .param("evaluationCount", r.evaluationCount())
        .param("coveredCount", r.coveredCount())
        .param("passedCount", r.passedCount())
        .param("partialCount", r.partialCount())
        .param("failedCount", r.failedCount())
        .param("notEvaluatedCount", r.notEvaluatedCount())
        .param("skippedCount", r.skippedCount())
        .param("errorCount", r.errorCount())
        .param("coveragePct", r.coveragePct())
        .param("failureCode", r.failureCode())
        .param("failureDetail", r.failureDetail())
        .param("supersedesRunId", r.supersedesRunId())
        .param("appVersion", r.appVersion())
        .param("startedAt", Timestamp.from(r.startedAt()))
        .param("completedAt", Timestamp.from(r.completedAt()))
        .query(Long.class)
        .optional();
  }

  void insertEvaluations(long runId, List<EvaluationInsert> evaluations, Instant eventCutoff) {
    if (evaluations.isEmpty()) return;
    var rows =
        evaluations.stream()
            .map(e ->
                new MapSqlParameterSource()
                    .addValue("runId", runId)
                    .addValue("instrumentId", e.instrumentId())
                    .addValue("symbol", e.symbol())
                    .addValue("status", e.status())
                    .addValue("score", e.score())
                    .addValue("explanation", e.explanation())
                    .addValue("conditions", e.conditionsJson())
                    .addValue("plan", e.planJson())
                    .addValue("eventCutoff", Timestamp.from(eventCutoff))
                    .addValue("error", e.errorDetail()))
            .toArray(MapSqlParameterSource[]::new);
    batch.batchUpdate(
        """
        insert into strategy_evaluation
          (run_id, instrument_id, symbol, evaluation_status, score, explanation,
           condition_results, trade_plan, error_detail, validated_events)
        values (:runId, :instrumentId, :symbol, :status, :score, :explanation,
                cast(:conditions as jsonb), cast(:plan as jsonb), :error,
                coalesce((
                  select jsonb_agg(jsonb_build_object(
                    'traceId', eligible.trace_id, 'draftVersion', eligible.draft_version,
                    'source', eligible.source_name, 'eventType', eligible.event_type,
                    'releasedAt', eligible.released_at, 'evaluationAsOf', cast(:eventCutoff as timestamptz),
                    'qualificationVersion', eligible.qualification_version)
                    order by eligible.released_at desc, eligible.trace_id)
                  from (
                    select e.trace_id, r.draft_version, s.source_name, e.event_type,
                           r.released_at, r.qualification_version
                    from market_intelligence_event e
                    join specialist_validated_release r on r.event_id = e.id
                    join market_intelligence_source_document s on s.id = e.source_document_id
                    where e.instrument_id = :instrumentId and e.resolution_status = 'RESOLVED'
                      and e.interpretation_status = 'PUBLISHED' and s.ingestion_status = 'NORMALIZED'
                      and r.released_at > cast(:eventCutoff as timestamptz) - interval '24 hours'
                      and r.released_at <= :eventCutoff
                      and greatest(e.created_at, s.ingested_at, s.source_seen_at) <= :eventCutoff
                    order by r.released_at desc, e.trace_id
                    limit 5
                  ) eligible
                ), '[]'::jsonb))
        """,
        rows);
  }
}
