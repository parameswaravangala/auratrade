package com.auratrade.intelligence;

import com.auratrade.platform.time.MarketClock;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Measures only the observations joined to an exact recommendation revision in a stored report. */
@Service
final class EodReportLatency {
  record Stage(
      String name,
      long samples,
      long missing,
      long invalid,
      Double p50Ms,
      Double p95Ms,
      Double p99Ms) {}

  record Strategy(
      String strategyId,
      String strategyVersion,
      String evaluationStatus,
      long published,
      long unpublished) {}

  record Report(
      long reportId,
      LocalDate session,
      Instant observedThrough,
      List<Stage> stages,
      List<Strategy> strategies) {}

  private final JdbcClient jdbc;
  private final MarketClock clock;

  EodReportLatency(JdbcClient jdbc, MarketClock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  Optional<Report> latest(LocalDate session) {
    Instant asOf = clock.instant();
    return latestReportId(session, asOf)
        .map(id -> new Report(id, session, asOf, stages(id, asOf), strategies(id)));
  }

  Optional<Long> latestReportId(LocalDate session) {
    return latestReportId(session, clock.instant());
  }

  private Optional<Long> latestReportId(LocalDate session, Instant asOf) {
    return jdbc.sql(
            """
            select id from eod_intelligence_report where session_date = :session and recorded_at <= :asOf
            order by recorded_at desc, id desc limit 1
            """)
        .param("session", session)
        .param("asOf", Timestamp.from(asOf))
        .query(Long.class)
        .optional();
  }

  private List<Strategy> strategies(long report) {
    return jdbc.sql(
            """
            select input->>'strategyId' as strategy, input->>'strategyVersion' as version,
                   input->>'evaluationStatus' as evaluation_status,
                   count(*) filter (where input->>'recommendationId' is not null) as published,
                   count(*) filter (where input->>'recommendationId' is null) as unpublished
            from eod_intelligence_report report
            cross join lateral jsonb_array_elements(report.evidence) input
            where report.id = :report and input->>'evaluationStatus' is not null
            group by strategy, version, evaluation_status
            order by strategy, version, evaluation_status
            """)
        .param("report", report)
        .query((row, n) ->
            new Strategy(
                row.getString("strategy"),
                row.getString("version"),
                row.getString("evaluation_status"),
                row.getLong("published"),
                row.getLong("unpublished")))
        .list();
  }

  private List<Stage> stages(long report, Instant asOf) {
    return jdbc.sql(
            """
            with linked as (
              select distinct
                     (input->'validatedEvent'->>'traceId')::uuid as trace_id,
                     (input->'validatedEvent'->>'draftVersion')::uuid as draft_version,
                     (input->>'recommendationId')::bigint as recommendation_id,
                     (input->>'revision')::int as revision
              from eod_intelligence_report report
              cross join lateral jsonb_array_elements(report.evidence) input
              where report.id = :report and input->>'recommendationId' is not null
            ), observed as (
              select linked.trace_id, linked.recommendation_id, linked.revision,
                     released.released_at, publication.published_at, delivered.received_at
              from linked
              left join market_intelligence_event event on event.trace_id = linked.trace_id
              left join specialist_validated_release released on released.event_id = event.id
                and released.draft_version = linked.draft_version and released.released_at <= :asOf
              left join recommendation_revision publication on publication.recommendation_id = linked.recommendation_id
                and publication.revision = linked.revision and publication.published_at <= :asOf
              left join recommendation_outbox outbox on outbox.recommendation_id = publication.recommendation_id
                and outbox.revision = publication.revision
              left join lateral (
                select min(n.recommendation_delivered_at) as received_at from user_notification n
                 where n.recommendation_event_id = outbox.id and n.recommendation_delivered_at <= :asOf
              ) delivered on true
            ), intervals as (
              select 'EVENT_RELEASE_TO_RECOMMENDATION' as stage,
                     extract(epoch from (published_at - released_at)) * 1000 as elapsed
              from observed
              union all
              select 'RECOMMENDATION_TO_INBOX',
                     extract(epoch from (max(received_at) - max(published_at))) * 1000
              from observed group by recommendation_id, revision
            ), names(stage) as (
              values ('EVENT_RELEASE_TO_RECOMMENDATION'), ('RECOMMENDATION_TO_INBOX')
            )
            select names.stage, count(intervals.elapsed) filter (where intervals.elapsed >= 0) as samples,
                   count(intervals.stage) filter (where intervals.elapsed is null) as missing,
                   count(intervals.elapsed) filter (where intervals.elapsed < 0) as invalid,
                   percentile_cont(.50) within group (order by intervals.elapsed)
                     filter (where intervals.elapsed >= 0) as p50,
                   percentile_cont(.95) within group (order by intervals.elapsed)
                     filter (where intervals.elapsed >= 0) as p95,
                   percentile_cont(.99) within group (order by intervals.elapsed)
                     filter (where intervals.elapsed >= 0) as p99
            from names left join intervals using (stage)
            group by names.stage order by names.stage
            """)
        .param("report", report)
        .param("asOf", Timestamp.from(asOf))
        .query((row, n) ->
            new Stage(
                row.getString("stage"),
                row.getLong("samples"),
                row.getLong("missing"),
                row.getLong("invalid"),
                row.getObject("p50", Double.class),
                row.getObject("p95", Double.class),
                row.getObject("p99", Double.class)))
        .list();
  }
}
