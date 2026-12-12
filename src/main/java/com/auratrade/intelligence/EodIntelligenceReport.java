package com.auratrade.intelligence;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Preserves the validated event evidence carried by published end-of-day recommendations. */
@Service
final class EodIntelligenceReport {
  private final JdbcClient jdbc;

  EodIntelligenceReport(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  void record(LocalDate session, Instant recordedAt) {
    jdbc.sql(
            """
            with latest_publications as (
              select distinct on (r.recommendation_id)
                     r.recommendation_id, r.revision, r.run_id, r.instrument_id, r.published_at
              from recommendation_revision r join recommendation h on h.id = r.recommendation_id
              where h.style = 'SWING' and h.signal_session = :session
                and r.session_date = :session and r.state = 'PUBLISHED' and r.published_at <= :asOf
              order by r.recommendation_id, r.revision desc
            ), rows as (
              select r.*, s.strategy_id, event->>'traceId' as trace_id, event as validated_event
                from latest_publications r
                join strategy_evaluation e on e.run_id = r.run_id and e.instrument_id = r.instrument_id
                join strategy_run s on s.id = r.run_id
                cross join lateral jsonb_array_elements(e.validated_events) event
            ), snapshot as (
              select
                jsonb_agg(jsonb_build_object(
                  'recommendationId', recommendation_id, 'revision', revision, 'runId', run_id,
                  'strategyId', strategy_id, 'recommendationPublishedAt', published_at,
                  'validatedEvent', validated_event) order by recommendation_id, revision, trace_id) as evidence,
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
