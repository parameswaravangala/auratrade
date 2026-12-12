package com.auratrade.news;

import com.auratrade.platform.audit.AuditLog;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ValidatedIntelligenceRelease {
  public record Release(
      UUID traceId,
      UUID draftVersion,
      String summary,
      OffsetDateTime releasedAt,
      String releaseMode,
      String independentUrl,
      String qualificationVersion) {}

  private final JdbcClient jdbc;
  private final AuditLog audit;
  private final Clock clock;
  private final List<String> sources;

  ValidatedIntelligenceRelease(
      JdbcClient jdbc,
      AuditLog audit,
      Clock clock,
      @Value("${auratrade.news.automatic-validation.qualified-sources:}") String sources) {
    this.jdbc = jdbc;
    this.audit = audit;
    this.clock = clock;
    this.sources =
        Arrays.stream(sources.split(","))
            .map(String::strip)
            .filter(source -> !source.isEmpty())
            .distinct()
            .toList();
  }

  @Transactional
  public Release release(UUID traceId, UUID draftVersion, String actor) {
    long eventId =
        jdbc.sql("select id from market_intelligence_event where trace_id = :trace for update")
            .param("trace", traceId)
            .query(Long.class)
            .optional()
            .orElseThrow(() -> new IllegalArgumentException("Unknown event trace"));
    var current =
        jdbc.sql(
                """
                select :trace as trace_id, r.*
                from specialist_validated_release r
                where event_id = :event
                """)
            .param("trace", traceId)
            .param("event", eventId)
            .query(Release.class)
            .optional();
    if (current.isPresent()) {
      if (current.get().draftVersion().equals(draftVersion)) {
        return current.get();
      }
      throw new IllegalStateException("This event already has a different validated release");
    }
    if (sources.isEmpty()) {
      throw new IllegalStateException("No sources are qualified for validated release");
    }
    var saved =
        jdbc.sql(
                """
                with evidence as (
                    select r.event_id, r.lease_token, r.summary, v.independent_url, v.qualification_version
                      from market_intelligence_shadow_review r
                      join market_intelligence_event e on e.id = r.event_id
                      join market_intelligence_assessment a on a.event_id = e.id
                      join market_intelligence_source_document s on s.id = e.source_document_id
                      join specialist_independent_verification v on
                        v.event_id = e.id and v.draft_version = r.lease_token
                      join specialist_operator_review o on
                        o.event_id = e.id and o.draft_version = r.lease_token
                      join specialist_verification_reference q on q.event_id = e.id
                     where r.event_id = :event and r.lease_token = :version
                       and e.interpretation_status = 'NOT_REQUESTED'
                       and r.state = 'REVIEW_REQUIRED' and o.decision = 'APPROVED' and v.verdict = 'VERIFIED'
                       and v.independent_url = q.independent_url and v.qualification_version = q.qualification_version
                       and q.source_hash = s.content_hash and q.expected_summary = r.summary
                       and q.qualified_at <= v.verified_at and v.verified_at <= :now and o.decided_at <= :now
                       and a.stage = 'PRELIMINARY' and s.source_name in (:sources)
                       and s.ingestion_status = 'NORMALIZED'
                       and s.source_available_at <= s.source_seen_at
                       and e.source_available_at <= s.source_seen_at and s.source_seen_at <= :now
                       and (e.published_at is null or e.published_at <= :now)
                       and (e.event_at is null or e.event_at <= :now)
                     for share of r, q
                ), release_mode as (
                    select mode from intelligence_publication_mode where singleton for share
                ), released as (
                    insert into specialist_validated_release
                      (event_id, draft_version, released_at, release_mode, released_by, summary,
                       independent_url, qualification_version)
                    select e.event_id, e.lease_token, :now, m.mode, :actor, e.summary,
                           e.independent_url, e.qualification_version
                    from evidence e cross join release_mode m
                    returning *
                )
                select :trace as trace_id, released.* from released
                """)
            .param("event", eventId)
            .param("version", draftVersion)
            .param("trace", traceId)
            .param("now", Timestamp.from(clock.instant()))
            .param("actor", actor)
            .param("sources", sources)
            .query(Release.class)
            .optional()
            .orElseThrow(() ->
                new IllegalStateException(
                    "The current draft needs qualified independent verification and operator approval"));
    jdbc.sql(
            """
            update market_intelligence_event
               set interpretation_status = 'PUBLISHED',
                   interpretation = jsonb_build_object('summary', cast(:summary as text),
                       'releaseMode', cast(:mode as text), 'draftVersion', cast(:version as text))
             where id = :event
            """)
        .param("summary", saved.summary())
        .param("mode", saved.releaseMode())
        .param("version", draftVersion)
        .param("event", eventId)
        .update();
    audit.record(
        actor,
        "VALIDATED_EVENT_RELEASED",
        "MARKET_INTELLIGENCE_EVENT",
        traceId,
        null,
        AuditLog.details(
            "draftVersion",
            draftVersion,
            "qualificationVersion",
            saved.qualificationVersion(),
            "publicationMode",
            saved.releaseMode()));
    return saved;
  }

  public List<Release> recent() {
    return jdbc.sql(
            """
            select e.trace_id, r.*
              from specialist_validated_release r
              join market_intelligence_event e on e.id = r.event_id
             order by r.released_at desc, e.id desc
             limit 50
            """)
        .query(Release.class)
        .list();
  }
}
