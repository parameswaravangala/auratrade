package com.auratrade.intelligence;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Preserves validated event use in end-of-day strategy evaluations, including unpublished outcomes.
 */
@Service
final class EodIntelligenceReport {
  private final JdbcClient jdbc;

  EodIntelligenceReport(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  void record(LocalDate session, Instant recordedAt) {
    jdbc.sql(
            """
            with rows as (
              select s.id as run_id, s.strategy_id, s.strategy_version, s.input_hash,
                     e.instrument_id, e.evaluation_status, e.explanation,
                     published.recommendation_id, published.revision, published.published_at,
                     event->>'traceId' as trace_id, event as validated_event
              from strategy_run s
              join strategy_evaluation e on e.run_id = s.id
              cross join lateral jsonb_array_elements(e.validated_events) event
              left join lateral (
                select r.recommendation_id, r.revision, r.published_at
                from recommendation_revision r join recommendation h on h.id = r.recommendation_id
                where r.run_id = e.run_id and r.instrument_id = e.instrument_id
                  and h.signal_session = :session
                  and r.session_date = :session and r.state = 'PUBLISHED' and r.published_at <= :asOf
                order by r.published_at desc, r.recommendation_id, r.revision desc limit 1
              ) published on true
              where s.session_date = :session and s.completed_at <= :asOf
            ), snapshot as (
              select
                jsonb_agg(jsonb_build_object(
                  'recommendationId', recommendation_id, 'revision', revision, 'runId', run_id,
                  'strategyId', strategy_id, 'strategyVersion', strategy_version, 'inputHash', input_hash,
                  'instrumentId', instrument_id, 'evaluationStatus', evaluation_status,
                  'evaluationReason', explanation, 'recommendationPublishedAt', published_at,
                  'validatedEvent', validated_event) order by run_id, instrument_id, trace_id) as evidence,
                jsonb_agg(distinct trace_id order by trace_id) as trace_ids
              from rows
              having count(*) > 0
            )
            insert into eod_intelligence_report (session_date, recorded_at, evidence, trace_ids, snapshot_hash)
            select :session, :asOf, evidence, trace_ids, encode(sha256(convert_to(evidence::text,'UTF8')), 'hex')
            from snapshot
            on conflict (session_date, snapshot_hash) do nothing
            """)
        .param("session", session)
        .param("asOf", Timestamp.from(recordedAt))
        .update();
  }
}
