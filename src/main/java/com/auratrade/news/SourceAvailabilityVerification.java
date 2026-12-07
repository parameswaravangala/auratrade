package com.auratrade.news;

import com.auratrade.news.MarketIntelligenceIngestionService.EventInput;
import com.auratrade.news.MarketIntelligenceIngestionService.EventType;
import com.auratrade.news.MarketIntelligenceIngestionService.Materiality;
import com.auratrade.news.MarketIntelligenceIngestionService.SourceDocument;
import com.auratrade.platform.audit.AuditLog;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Records an owner-attested release timestamp as a new immutable evidence revision. */
@Service
public class SourceAvailabilityVerification {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  public record Result(
      UUID originalTraceId,
      UUID revisedTraceId,
      Instant availableAt,
      MarketIntelligenceAssessmentService.Assessment assessment) {}

  private record Evidence(SourceDocument source, EventInput event, boolean availabilityUnknown) {}

  private final JdbcClient jdbc;
  private final MarketIntelligenceIngestionService ingestion;
  private final MarketIntelligenceAssessmentService assessment;
  private final AuditLog audit;
  private final Clock clock;

  public record Candidate(
      UUID traceId,
      String title,
      String source,
      String sourceUrl,
      OffsetDateTime reportedPublication,
      OffsetDateTime firstSeen,
      String rawPublicationTime) {}

  public List<Candidate> pending() {
    return jdbc.sql(
            """
            select e.trace_id, s.title, s.source_name, s.canonical_url, s.published_at,
                   s.source_seen_at, s.raw_payload ->> 'publicationDate' as raw_publication
            from market_intelligence_event e
            join market_intelligence_source_document s on s.id = e.source_document_id
            where e.interpretation_status = 'QUARANTINED'
              and s.quarantine_reason = 'Source availability timestamp is unknown'
              and not exists (
                select 1 from market_intelligence_source_document newer
                where newer.raw_payload #>> '{availabilityVerification,originalTraceId}' = e.trace_id::text
              )
            order by s.source_seen_at desc, e.id desc
            limit 30
            """)
        .query((rs, row) ->
            new Candidate(
                rs.getObject("trace_id", UUID.class),
                rs.getString("title"),
                rs.getString("source_name"),
                rs.getString("canonical_url"),
                rs.getObject("published_at", OffsetDateTime.class),
                rs.getObject("source_seen_at", OffsetDateTime.class),
                rs.getString("raw_publication")))
        .list();
  }

  SourceAvailabilityVerification(
      JdbcClient jdbc,
      MarketIntelligenceIngestionService ingestion,
      MarketIntelligenceAssessmentService assessment,
      AuditLog audit,
      Clock clock) {
    this.jdbc = jdbc;
    this.ingestion = ingestion;
    this.assessment = assessment;
    this.audit = audit;
    this.clock = clock;
  }

  @Transactional
  public Result verify(
      UUID trace, Instant availableAt, String evidenceUrl, String reason, String actor) {
    Instant checkedAt = clock.instant();
    if (availableAt == null
        || availableAt.isAfter(checkedAt)
        || reason == null
        || reason.isBlank()
        || reason.length() > 1000) {
      throw new IllegalArgumentException(
          "Provide a non-future release time and an evidence reason");
    }
    var original =
        jdbc.sql(
                """
                select s.*, e.event_type, e.materiality, e.subject_name, e.facts::text as event_facts,
                       e.event_at, e.interpretation_status
                from market_intelligence_event e
                join market_intelligence_source_document s on s.id = e.source_document_id
                where e.trace_id = :trace
                for update of e
                """)
            .param("trace", trace)
            .query((rs, row) -> {
              OffsetDateTime published = rs.getObject("published_at", OffsetDateTime.class);
              OffsetDateTime eventAt = rs.getObject("event_at", OffsetDateTime.class);
              return new Evidence(
                  new SourceDocument(
                      rs.getString("source_name"),
                      rs.getString("external_id"),
                      rs.getString("canonical_url"),
                      rs.getString("title"),
                      published == null ? null : published.toInstant(),
                      checkedAt,
                      availableAt,
                      rs.getString("licence_name"),
                      rs.getString("licence_url"),
                      rs.getString("raw_payload"),
                      rs.getString("normalized_text")),
                  new EventInput(
                      EventType.valueOf(rs.getString("event_type")),
                      Materiality.valueOf(rs.getString("materiality")),
                      rs.getString("subject_name"),
                      rs.getString("event_facts"),
                      eventAt == null ? null : eventAt.toInstant()),
                  "QUARANTINED".equals(rs.getString("interpretation_status"))
                      && "Source availability timestamp is unknown"
                          .equals(rs.getString("quarantine_reason")));
            })
            .optional()
            .orElseThrow(() -> new NoSuchElementException("Event trace was not found"));
    if (!original.availabilityUnknown()) {
      throw new IllegalStateException("The event is not awaiting source availability evidence");
    }
    var source = original.source();
    URI evidence = validatePublisherLink(source.canonicalUrl(), evidenceUrl);
    if (source.publishedAt() != null && availableAt.isBefore(source.publishedAt())) {
      throw new IllegalArgumentException(
          "Verified release cannot precede the reported publication time");
    }
    var revised = JSON.createObjectNode();
    revised.set("sourcePayload", JSON.readTree(source.rawPayloadJson()));
    var verification = revised.putObject("availabilityVerification");
    verification.put("originalTraceId", trace.toString());
    verification.put("availableAt", availableAt.toString());
    verification.put("evidenceUrl", evidence.toASCIIString());
    verification.put("reason", reason.strip());
    boolean conflicting =
        jdbc.sql(
                """
                select exists (
                  select 1 from market_intelligence_source_document
                  where raw_payload #>> '{availabilityVerification,originalTraceId}' = :trace
                    and raw_payload -> 'availabilityVerification' <> cast(:verification as jsonb)
                )
                """)
            .param("trace", trace.toString())
            .param("verification", verification.toString())
            .query(Boolean.class)
            .single();
    if (conflicting) {
      throw new IllegalStateException("This trace already has different availability evidence");
    }
    var accepted =
        ingestion.ingest(
            new SourceDocument(
                source.sourceName(),
                source.externalId(),
                source.canonicalUrl(),
                source.title(),
                source.publishedAt(),
                checkedAt,
                availableAt,
                source.licenceName(),
                source.licenceUrl(),
                JSON.writeValueAsString(revised),
                source.normalizedText()),
            original.event());
    if (accepted.eventCreated()) {
      audit.record(
          actor,
          "SOURCE_AVAILABILITY_ATTESTED",
          "MARKET_INTELLIGENCE_EVENT",
          accepted.traceId(),
          null,
          AuditLog.details(
              "originalTraceId",
              trace.toString(),
              "availableAt",
              availableAt.toString(),
              "evidenceUrl",
              evidence.toASCIIString(),
              "reason",
              reason.strip()));
    }
    return new Result(
        trace, accepted.traceId(), availableAt, assessment.screen(accepted.traceId()));
  }

  private static URI validatePublisherLink(String original, String supplied) {
    URI source = URI.create(original);
    URI evidence = URI.create(supplied == null ? "" : supplied.strip());
    if (!"https".equalsIgnoreCase(evidence.getScheme())
        || evidence.getHost() == null
        || source.getHost() == null
        || evidence.getUserInfo() != null
        || !normalizedHost(evidence).equals(normalizedHost(source))) {
      throw new IllegalArgumentException(
          "Provide an HTTPS evidence URL on the original publisher's host");
    }
    return evidence;
  }

  private static String normalizedHost(URI url) {
    return url.getHost().toLowerCase(Locale.ROOT).replaceFirst("^www\\.", "");
  }
}
