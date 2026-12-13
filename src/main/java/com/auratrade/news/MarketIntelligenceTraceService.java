package com.auratrade.news;

import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Summarizes comparable observations without substituting timestamps for gaps. */
@Service
public class MarketIntelligenceTraceService {

  public record Latency(
      String source,
      String eventType,
      String stage,
      long samples,
      long missing,
      long invalid,
      Double p50Ms,
      Double p95Ms,
      Double p99Ms) {}

  private final JdbcClient jdbc;

  private final Clock clock;

  MarketIntelligenceTraceService(JdbcClient jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  /** Last 24 hours of persisted event observations, grouped by source, event type and stage. */
  public List<Latency> recentLatency() {
    return jdbc.sql(
            """
            with observations as (
              select s.source_name, e.event_type, stage.name,
                     extract(epoch from (stage.ended - stage.started)) * 1000 as elapsed_ms
              from market_intelligence_event e
              join market_intelligence_source_document s on s.id = e.source_document_id
              cross join lateral (values
                ('PUBLICATION_TO_DETECTION', e.published_at, s.source_seen_at),
                ('AVAILABILITY_TO_DETECTION', e.source_available_at, s.source_seen_at),
                ('DETECTION_TO_RECORDED', s.source_seen_at, e.ingestion_recorded_at),
                ('INGESTION_TO_RECORDED', e.ingestion_started_at, e.ingestion_recorded_at)
              ) stage(name, started, ended)
              where e.created_at >= now() - interval '24 hours'
            )
            select source_name, event_type, name,
                   count(*) filter (where elapsed_ms >= 0) as samples,
                   count(*) filter (where elapsed_ms is null) as missing,
                   count(*) filter (where elapsed_ms < 0) as invalid,
                   percentile_cont(0.50) within group (order by elapsed_ms)
                     filter (where elapsed_ms >= 0) as p50,
                   percentile_cont(0.95) within group (order by elapsed_ms)
                     filter (where elapsed_ms >= 0) as p95,
                   percentile_cont(0.99) within group (order by elapsed_ms)
                     filter (where elapsed_ms >= 0) as p99
            from observations
            group by source_name, event_type, name
            order by source_name, event_type, name
            """)
        .query((rs, rowNum) ->
            new Latency(
                rs.getString("source_name"),
                rs.getString("event_type"),
                rs.getString("name"),
                rs.getLong("samples"),
                rs.getLong("missing"),
                rs.getLong("invalid"),
                rs.getObject("p50", Double.class),
                rs.getObject("p95", Double.class),
                rs.getObject("p99", Double.class)))
        .list();
  }

  public record Provenance(
      String source,
      String title,
      String canonicalUrl,
      String licence,
      String licenceUrl,
      Instant publisherTime,
      Instant firstSeenAt,
      Instant sourceAvailableAt) {}

  public record Stage(
      String name,
      String state,
      Instant startedAt,
      Instant recordedAt,
      Long durationMs,
      String reason) {}

  public record Specialist(
      String role, String model, String modelRunId, Integer attempts, UUID draftVersion) {}

  public record Operator(String reviewer, String decision, String reason, Instant decidedAt) {}

  public record Advisory(long recommendationId, int revision, Instant recordedAt) {}

  public record ReleaseEvidence(
      String summary,
      Instant releasedAt,
      String mode,
      String independentUrl,
      String qualificationVersion) {}

  public record EvaluationUse(
      long runId,
      String strategyId,
      LocalDate session,
      Instant evaluationAsOf,
      String evaluationStatus,
      String evaluationReason,
      Long recommendationId,
      Integer revision,
      Instant recommendationPublishedAt) {}

  public record ReportUse(long reportId, LocalDate session, Instant recordedAt) {}

  public record RiskUse(
      long auditId,
      long recommendationId,
      int revision,
      Instant decidedAt,
      String outcome,
      String reason,
      RiskMarketEvidence marketEvidence) {}

  public record RiskMarketEvidence(
      String expectedDailySession,
      String dailySession,
      BigDecimal averageTradedValue,
      BigDecimal minimumTradedValue,
      String latestCompleteMinute) {}

  public record Trace(
      UUID traceId,
      String subject,
      String eventType,
      String resolution,
      Provenance provenance,
      List<Stage> stages,
      Specialist specialist,
      Operator operator,
      ReleaseEvidence validatedRelease,
      List<Advisory> advisories,
      List<EvaluationUse> evaluationUses,
      List<ReportUse> reports,
      List<RiskUse> riskDecisions) {}

  private static final String OBSERVATIONS =
      """
      with observed as (
        select e.trace_id, e.event_type, e.subject_name, s.source_name, s.title, s.source_seen_at,
               case
                 when e.interpretation_status = 'PUBLISHED' then 'AURATRADE_PUBLICATION'
                 when v.verdict = 'QUARANTINED' then 'INDEPENDENT_VERIFICATION'
                 when o.reviewer is not null then 'OPERATOR_REVIEW'
                 when v.verdict is not null then 'INDEPENDENT_VERIFICATION'
                 when r.state is not null then 'SPECIALIST_DRAFT'
                 when a.stage is not null then 'ELIGIBILITY'
                 when s.ingestion_status <> 'RECEIVED' then 'NORMALIZATION'
                 else 'SOURCE'
               end as stage,
               case
                 when e.interpretation_status in ('PUBLISHED', 'QUARANTINED') then e.interpretation_status
                 when v.verdict = 'QUARANTINED' then v.verdict
                 when o.decision is not null then o.decision
                 when o.reviewer is not null then 'CLAIMED'
                 when v.verdict is not null then v.verdict
                 when r.state is not null then r.state
                 when a.stage is not null then a.stage
                 else s.ingestion_status
               end as outcome,
               case
                 when e.interpretation_status = 'PUBLISHED' or o.decision is not null then null
                 when v.verdict = 'QUARANTINED' then null
                 when v.verdict is not null then v.verified_at
                 when r.state in ('REVIEW_REQUIRED', 'RETRYABLE') then r.finished_at
                 when r.state = 'RUNNING' then r.started_at
                 else null
               end as waiting_since
        from market_intelligence_event e
        join market_intelligence_source_document s on s.id = e.source_document_id
        left join market_intelligence_assessment a on a.event_id = e.id
        left join market_intelligence_shadow_review r on r.event_id = e.id
        left join specialist_operator_review o on o.event_id = r.event_id and o.draft_version = r.lease_token
        left join specialist_independent_verification v on v.event_id = r.event_id and v.draft_version = r.lease_token
        where s.source_seen_at >= :start and s.source_seen_at < :end
              and (cast(:source as text) is null or lower(s.source_name) = lower(:source))
      )
      """;

  public record TraceSummary(
      UUID traceId,
      String source,
      String title,
      String subject,
      String eventType,
      Instant firstSeenAt,
      String stage,
      String outcome) {}

  public record StageCount(
      String stage, long count, long quarantined, long retryable, Instant oldestWaitingSince) {}

  public record Overview(
      Instant asOf,
      boolean shadowDraftsEnabled,
      List<StageCount> stages,
      List<TraceSummary> traces) {}

  public Overview overview(
      LocalDate day, String source, String stage, String outcome, boolean draftsEnabled) {
    Instant now = clock.instant();
    Instant start =
        day == null ? now.minus(Duration.ofDays(1)) : day.atStartOfDay(MarketZones.IST).toInstant();
    Instant end = day == null ? now : day.plusDays(1).atStartOfDay(MarketZones.IST).toInstant();
    var stages =
        observations(
                """
                select stage, count(*) as count,
                       count(*) filter (where outcome = 'QUARANTINED') as quarantined,
                       count(*) filter (where outcome = 'RETRYABLE') as retryable,
                       min(waiting_since) as oldest
                from observed group by stage order by stage
                """,
                start,
                end,
                source)
            .query((r, i) ->
                new StageCount(
                    r.getString("stage"),
                    r.getLong("count"),
                    r.getLong("quarantined"),
                    r.getLong("retryable"),
                    time(r, "oldest")))
            .list();
    var rows =
        observations(
                """
                select * from observed
                where (cast(:stage as text) is null or stage = :stage)
                  and (cast(:outcome as text) is null or outcome = :outcome)
                order by source_seen_at desc, trace_id desc limit 100
                """,
                start,
                end,
                source)
            .param("stage", stage)
            .param("outcome", outcome)
            .query((r, i) ->
                new TraceSummary(
                    r.getObject("trace_id", UUID.class),
                    r.getString("source_name"),
                    r.getString("title"),
                    r.getString("subject_name"),
                    r.getString("event_type"),
                    time(r, "source_seen_at"),
                    r.getString("stage"),
                    r.getString("outcome")))
            .list();
    return new Overview(now, draftsEnabled, stages, rows);
  }

  private JdbcClient.StatementSpec observations(
      String query, Instant start, Instant end, String source) {
    return jdbc.sql(OBSERVATIONS + query)
        .param("start", Timestamp.from(start))
        .param("end", Timestamp.from(end))
        .param("source", source);
  }

  public Optional<Trace> find(UUID traceId) {
    return jdbc.sql(
            """
            select e.trace_id, e.subject_name, e.event_type, e.resolution_status,
                   e.interpretation_status, e.ingestion_started_at, e.ingestion_recorded_at,
                   s.source_name, s.title, s.canonical_url, s.licence_name, s.licence_url,
                   s.published_at, s.source_seen_at, s.source_available_at, s.ingestion_status,
                   s.quarantine_reason, a.screened_at, a.specialist, a.stage, a.reason,
                   draft.state as draft_state, draft.started_at, draft.finished_at,
                   draft.model, draft.model_run_id, draft.attempts, draft.lease_token,
                   draft.reason as draft_reason, op.reviewer, op.decision,
                   verification.verdict, verification.verified_at,
                   verification.reason as verification_reason,
                   released.released_at, released.release_mode, released.summary as release_summary,
                   released.independent_url, released.qualification_version,
                   op.reason as decision_reason, op.decided_at
            from market_intelligence_event e
            join market_intelligence_source_document s on s.id = e.source_document_id
            left join market_intelligence_assessment a on a.event_id = e.id
            left join market_intelligence_shadow_review draft on draft.event_id = e.id
            left join specialist_operator_review op
              on op.event_id = e.id and op.draft_version = draft.lease_token
            left join specialist_independent_verification verification
              on verification.event_id = e.id and verification.draft_version = draft.lease_token
            left join specialist_validated_release released on released.event_id = e.id
            where e.trace_id = :trace
            """)
        .param("trace", traceId)
        .query((row, index) -> detail(row))
        .optional()
        .map(trace ->
            new Trace(
                trace.traceId(),
                trace.subject(),
                trace.eventType(),
                trace.resolution(),
                trace.provenance(),
                trace.stages(),
                trace.specialist(),
                trace.operator(),
                trace.validatedRelease(),
                advisories(traceId),
                evaluationUses(traceId),
                reports(traceId),
                riskUses(traceId)));
  }

  private static Trace detail(ResultSet row) throws SQLException {
    UUID id = row.getObject("trace_id", UUID.class);
    var source =
        new Provenance(
            row.getString("source_name"),
            row.getString("title"),
            row.getString("canonical_url"),
            row.getString("licence_name"),
            row.getString("licence_url"),
            time(row, "published_at"),
            time(row, "source_seen_at"),
            time(row, "source_available_at"));
    String reviewer = row.getString("reviewer");
    String decision = row.getString("decision");
    Instant decidedAt = time(row, "decided_at");
    var operator =
        reviewer == null
            ? null
            : new Operator(reviewer, decision, row.getString("decision_reason"), decidedAt);
    String shadow = row.getString("draft_state");
    String specialistName = row.getString("specialist");
    var specialist =
        specialistName == null
            ? null
            : new Specialist(
                specialistName,
                row.getString("model"),
                row.getString("model_run_id"),
                row.getObject("attempts", Integer.class),
                row.getObject("lease_token", UUID.class));
    String release = row.getString("interpretation_status");
    Instant releasedAt = time(row, "released_at");
    var releaseEvidence =
        releasedAt == null
            ? null
            : new ReleaseEvidence(
                row.getString("release_summary"),
                releasedAt,
                row.getString("release_mode"),
                row.getString("independent_url"),
                row.getString("qualification_version"));
    List<Stage> stages =
        List.of(
            stage("SOURCE", "OBSERVED", null, source.firstSeenAt(), null),
            stage(
                "NORMALIZATION",
                row.getString("ingestion_status"),
                time(row, "ingestion_started_at"),
                time(row, "ingestion_recorded_at"),
                row.getString("quarantine_reason")),
            stage(
                "ELIGIBILITY",
                row.getString("stage"),
                null,
                time(row, "screened_at"),
                row.getString("reason")),
            stage(
                "SPECIALIST_DRAFT",
                shadow,
                time(row, "started_at"),
                time(row, "finished_at"),
                row.getString("draft_reason")),
            stage(
                "INDEPENDENT_VERIFICATION",
                row.getString("verdict"),
                row.getString("verdict") == null ? null : time(row, "finished_at"),
                time(row, "verified_at"),
                row.getString("verdict") == null
                    ? "Independent verification evidence is unavailable"
                    : row.getString("verification_reason")),
            stage(
                "OPERATOR_REVIEW",
                decision == null && reviewer != null ? "CLAIMED" : decision,
                null,
                decidedAt,
                row.getString("decision_reason")),
            stage(
                "AURATRADE_PUBLICATION",
                release,
                null,
                releasedAt,
                releasedAt == null
                    ? "AuraTrade release time and validation mode are unavailable"
                    : "Validated release · " + releaseEvidence.mode()));
    return new Trace(
        id,
        row.getString("subject_name"),
        row.getString("event_type"),
        row.getString("resolution_status"),
        source,
        stages,
        specialist,
        operator,
        releaseEvidence,
        List.of(),
        List.of(),
        List.of(),
        List.of());
  }

  private List<RiskUse> riskUses(UUID traceId) {
    return jdbc.sql(
            """
            select a.id, (a.details->>'decisionAt')::timestamptz as decided_at,
                   (decision->'candidate'->>'recommendationId')::bigint as recommendation_id,
                   (decision->'candidate'->>'revision')::int as revision,
                   decision->>'outcome' as outcome, decision->>'reason' as reason,
                   jsonb_typeof(decision->'marketEvidence') = 'object' as has_market_evidence,
                   decision#>>'{marketEvidence,expectedDailySession}' as expected_session,
                   decision#>>'{marketEvidence,dailySession}' as daily_session,
                   (decision#>>'{marketEvidence,averageTradedValue}')::numeric as traded_value,
                   (decision#>>'{marketEvidence,minimumTradedValue}')::numeric as minimum_value,
                   decision#>>'{marketEvidence,latestCompleteMinute}' as latest_minute
            from audit_event a
            cross join lateral jsonb_array_elements(a.details->'preview'->'decisions') decision
            where a.action = 'RECOMMENDATION_DECISION_PREVIEW'
              and a.details @> jsonb_build_object('preview', jsonb_build_object('decisions',
                    jsonb_build_array(jsonb_build_object('candidate',
                    jsonb_build_object('validatedEventTraceIds', jsonb_build_array(cast(:trace as text)))))))
              and decision->'candidate'->'validatedEventTraceIds' @> jsonb_build_array(cast(:trace as text))
            order by decided_at desc, a.id desc, recommendation_id
            limit 30
            """)
        .param("trace", traceId.toString())
        .query((row, index) ->
            new RiskUse(
                row.getLong("id"),
                row.getLong("recommendation_id"),
                row.getInt("revision"),
                time(row, "decided_at"),
                row.getString("outcome"),
                row.getString("reason"),
                row.getBoolean("has_market_evidence")
                    ? new RiskMarketEvidence(
                        row.getString("expected_session"),
                        row.getString("daily_session"),
                        row.getBigDecimal("traded_value"),
                        row.getBigDecimal("minimum_value"),
                        row.getString("latest_minute"))
                    : null))
        .list();
  }

  private List<ReportUse> reports(UUID traceId) {
    return jdbc.sql(
            """
            select id, session_date, recorded_at
            from eod_intelligence_report
            where trace_ids @> jsonb_build_array(cast(:trace as text))
            order by session_date desc, recorded_at desc, id desc limit 20
            """)
        .param("trace", traceId.toString())
        .query((row, index) ->
            new ReportUse(
                row.getLong("id"),
                row.getObject("session_date", LocalDate.class),
                time(row, "recorded_at")))
        .list();
  }

  private List<EvaluationUse> evaluationUses(UUID traceId) {
    return jdbc.sql(
            """
            select input.run_id, result.strategy_id, result.session_date,
                   input.evaluation_status, input.explanation,
                   (event->>'evaluationAsOf')::timestamptz as evaluation_as_of,
                   published.recommendation_id, published.revision, published.published_at
            from strategy_evaluation input
            join strategy_run result on result.id = input.run_id
            cross join lateral jsonb_array_elements(input.validated_events) event
            left join recommendation_revision published
              on published.run_id = input.run_id and published.instrument_id = input.instrument_id
             and published.state = 'PUBLISHED'
            where input.validated_events @> jsonb_build_array(jsonb_build_object('traceId', cast(:trace as text)))
              and event->>'traceId' = :trace
            order by evaluation_as_of desc, input.run_id desc, published.revision
            limit 100
            """)
        .param("trace", traceId.toString())
        .query((row, index) ->
            new EvaluationUse(
                row.getLong("run_id"),
                row.getString("strategy_id"),
                row.getObject("session_date", LocalDate.class),
                time(row, "evaluation_as_of"),
                row.getString("evaluation_status"),
                row.getString("explanation"),
                row.getObject("recommendation_id", Long.class),
                row.getObject("revision", Integer.class),
                time(row, "published_at")))
        .list();
  }

  private List<Advisory> advisories(UUID traceId) {
    return jdbc.sql(
            """
            select r.id, (n.recommendation_advisory_evidence ->> 'revision')::integer as revision,
                   min(n.created_at) as recorded_at
            from user_notification n
            join recommendation r on r.id::text = n.recommendation_advisory_evidence ->> 'recommendationId'
            where n.kind = 'RECOMMENDATION_NEWS_RISK'
              and n.recommendation_advisory_evidence ->> 'traceId' = :trace
            group by r.id, revision
            order by recorded_at desc, r.id
            limit 100
            """)
        .param("trace", traceId.toString())
        .query((row, index) ->
            new Advisory(row.getLong("id"), row.getInt("revision"), time(row, "recorded_at")))
        .list();
  }

  private static Stage stage(String name, String state, Instant start, Instant end, String reason) {
    Long duration =
        start != null && end != null && !end.isBefore(start)
            ? Duration.between(start, end).toMillis()
            : null;
    return new Stage(name, state == null ? "NOT_RECORDED" : state, start, end, duration, reason);
  }

  private static Instant time(ResultSet row, String field) throws SQLException {
    var date = row.getTimestamp(field);
    return date == null ? null : date.toInstant();
  }
}
