package com.auratrade.intelligence;

import com.auratrade.platform.time.MarketClock;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Coverage of the documents first observed during an IST session. */
@Service
final class EodEventCoverage {
  private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

  record Source(
      String source,
      long documentRevisions,
      long classifiedEvents,
      long assessedEvents,
      long quarantinedAtScreening,
      long recordedDuplicates,
      long highMaterialityEvents,
      long releasedEvents,
      long linkedEvents) {}

  record Report(LocalDate session, Instant observedThrough, List<Source> sources) {}

  private final JdbcClient jdbc;
  private final MarketClock clock;

  EodEventCoverage(JdbcClient jdbc, MarketClock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  Report forSession(LocalDate session) {
    Instant start = session.atStartOfDay(IST).toInstant();
    Instant end = session.plusDays(1).atStartOfDay(IST).toInstant();
    Instant now = clock.instant();
    Instant observedThrough = now.isBefore(end) ? now : end;
    List<Source> sources =
        jdbc.sql(
                """
                with snapshot as (
                  select evidence from eod_intelligence_report
                  where session_date = :session and recorded_at <= :observedThrough
                  order by recorded_at desc, id desc limit 1
                ), published_traces as (
                  select distinct input->'validatedEvent'->>'traceId' as trace
                  from snapshot cross join lateral jsonb_array_elements(snapshot.evidence) input
                  where input->>'recommendationId' is not null
                ), duplicates as (
                  select doc.source_name, count(*) as recorded_duplicates
                  from market_intelligence_duplicate_delivery delivery
                  join market_intelligence_event event on event.id = delivery.event_id
                  join market_intelligence_source_document doc on doc.id = event.source_document_id
                  where delivery.received_at >= :start and delivery.received_at < :end
                    and delivery.received_at <= :observedThrough
                  group by doc.source_name
                ), source_events as (
                select doc.source_name,
                       count(distinct doc.id) as document_revisions,
                       count(event.id) as classified_events,
                       count(assessment.event_id) as assessed_events,
                       count(assessment.event_id) filter (where assessment.stage = 'QUARANTINED') as quarantined_at_screening,
                       count(event.id) filter (where event.materiality = 'HIGH') as high_materiality_events,
                       count(release.event_id) as released_events,
                       count(event.id) filter (where published_traces.trace is not null) as linked_events
                from market_intelligence_source_document doc
                left join market_intelligence_event event on event.source_document_id = doc.id
                  and event.created_at <= :observedThrough and event.created_at < :end
                left join market_intelligence_assessment assessment on assessment.event_id = event.id
                  and assessment.screened_at <= :observedThrough and assessment.screened_at < :end
                left join specialist_validated_release release on release.event_id = event.id
                  and release.released_at <= :observedThrough and release.released_at < :end
                left join published_traces on published_traces.trace = cast(event.trace_id as text)
                where doc.source_seen_at >= :start and doc.source_seen_at < :end
                  and doc.source_seen_at <= :observedThrough
                  and doc.ingested_at <= :observedThrough and doc.ingested_at < :end
                group by doc.source_name
                )
                select source_name,
                       coalesce(document_revisions, 0) as document_revisions,
                       coalesce(classified_events, 0) as classified_events,
                       coalesce(assessed_events, 0) as assessed_events,
                       coalesce(quarantined_at_screening, 0) as quarantined_at_screening,
                       coalesce(recorded_duplicates, 0) as recorded_duplicates,
                       coalesce(high_materiality_events, 0) as high_materiality_events,
                       coalesce(released_events, 0) as released_events,
                       coalesce(linked_events, 0) as linked_events
                from source_events full join duplicates using (source_name)
                order by source_name
                """)
            .param("session", session)
            .param("start", Timestamp.from(start))
            .param("end", Timestamp.from(end))
            .param("observedThrough", Timestamp.from(observedThrough))
            .query((row, index) ->
                new Source(
                    row.getString("source_name"),
                    row.getLong("document_revisions"),
                    row.getLong("classified_events"),
                    row.getLong("assessed_events"),
                    row.getLong("quarantined_at_screening"),
                    row.getLong("recorded_duplicates"),
                    row.getLong("high_materiality_events"),
                    row.getLong("released_events"),
                    row.getLong("linked_events")))
            .list();
    return new Report(session, observedThrough, sources);
  }
}
