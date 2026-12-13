package com.auratrade.news;

import com.auratrade.marketdata.Resolution;
import com.auratrade.marketdata.ShareRef;
import com.auratrade.marketdata.SymbolResolverService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Evidence-first ingestion boundary for Market Intelligence source adapters.
 *
 * <p>It stores immutable source revisions, deduplicates identical deliveries, and links issuer
 * mentions only through the canonical symbol resolver. It deliberately performs no LLM calls, alert
 * delivery, or trading actions.
 */
@Service
public class MarketIntelligenceIngestionService {

  public enum EventType {
    CORPORATE_ANNOUNCEMENT,
    FINANCIAL_RESULTS,
    REGULATORY_ACTION,
    ORDER_OR_CONTRACT,
    MANAGEMENT_CHANGE,
    SHAREHOLDING_CHANGE,
    LITIGATION,
    MACRO_OR_POLICY,
    OTHER
  }

  public enum Materiality {
    LOW,
    MEDIUM,
    HIGH,
    UNKNOWN
  }

  public record SourceDocument(
      String sourceName,
      String externalId,
      String canonicalUrl,
      String title,
      Instant publishedAt,
      Instant sourceSeenAt,
      Instant sourceAvailableAt,
      String licenceName,
      String licenceUrl,
      String rawPayloadJson,
      String normalizedText) {}

  public record EventInput(
      EventType eventType,
      Materiality materiality,
      String subjectName,
      String factsJson,
      Instant eventAt) {}

  public record IngestResult(
      long sourceDocumentId,
      long eventId,
      String resolutionStatus,
      Long instrumentId,
      boolean sourceDocumentCreated,
      boolean eventCreated,
      String contentHash,
      UUID traceId) {}

  private record StoredEvent(long id, String resolutionStatus, Long instrumentId, UUID traceId) {}

  private final JdbcClient jdbc;
  private final SymbolResolverService resolver;
  private final Clock clock;

  public MarketIntelligenceIngestionService(
      JdbcClient jdbc, SymbolResolverService resolver, Clock clock) {
    this.jdbc = jdbc;
    this.resolver = resolver;
    this.clock = clock;
  }

  @Transactional
  public IngestResult ingest(MarketIntelligenceSourceAdapter.DeliveryV1 delivery) {
    Objects.requireNonNull(delivery, "delivery");
    return ingest(delivery.source(), delivery.event());
  }

  @Transactional
  public IngestResult ingest(SourceDocument source, EventInput event) {
    Instant ingestionStartedAt = clock.instant();
    validate(source, event);
    String hash = sha256(source.rawPayloadJson());
    var inserted =
        jdbc.sql(
                """
                insert into market_intelligence_source_document
                  (source_name, external_id, canonical_url, title, published_at, source_seen_at,
                   source_available_at, licence_name, licence_url, content_hash, raw_payload,
                   normalized_text, ingestion_status, quarantine_reason)
                values (:source, :externalId, :url, :title, :published, :seen, :available,
                        :licence, :licenceUrl, :hash, cast(:payload as jsonb), :normalized,
                        case when cast(:available as timestamptz) is null then 'QUARANTINED' else 'NORMALIZED' end,
                        case when cast(:available as timestamptz) is null then 'Source availability timestamp is unknown' end)
                on conflict (source_name, external_id, content_hash) do nothing
                returning id
                """)
            .param("source", source.sourceName().trim())
            .param("externalId", source.externalId().trim())
            .param("url", source.canonicalUrl().trim())
            .param("title", source.title().trim())
            .param("published", timestamp(source.publishedAt()))
            .param("seen", Timestamp.from(source.sourceSeenAt()))
            .param("available", timestamp(source.sourceAvailableAt()))
            .param("licence", source.licenceName().trim())
            .param("licenceUrl", blankToNull(source.licenceUrl()))
            .param("hash", hash)
            .param("payload", source.rawPayloadJson())
            .param("normalized", blankToNull(source.normalizedText()))
            .query(Long.class)
            .optional();
    boolean sourceCreated = inserted.isPresent();
    long sourceId =
        inserted.orElseGet(() ->
            jdbc.sql(
                    """
                    select id from market_intelligence_source_document
                    where source_name=:source and external_id=:externalId and content_hash=:hash
                    """)
                .param("source", source.sourceName().trim())
                .param("externalId", source.externalId().trim())
                .param("hash", hash)
                .query(Long.class)
                .single());

    String subject = event.subjectName().trim();
    var existing = findEvent(sourceId, subject);
    if (existing.isPresent()) {
      StoredEvent stored = existing.get();
      recordDuplicate(stored.id(), ingestionStartedAt);
      return new IngestResult(
          sourceId,
          stored.id(),
          stored.resolutionStatus(),
          stored.instrumentId(),
          sourceCreated,
          false,
          hash,
          stored.traceId());
    }

    Resolution resolution = resolver.resolve(subject);
    String resolutionStatus;
    Long instrumentId = null;
    String outcome;
    String detail;
    if (resolution instanceof Resolution.Resolved match) {
      resolutionStatus = "RESOLVED";
      instrumentId = match.share().instrumentId();
      outcome = match.kind().name();
      detail =
          match.share().tradingSymbol() + " (" + match.share().name() + "), score=" + match.score();
    } else if (resolution instanceof Resolution.Ambiguous ambiguous) {
      resolutionStatus = "AMBIGUOUS";
      outcome = "AMBIGUOUS";
      detail =
          ambiguous.candidates().stream()
              .map(ShareRef::tradingSymbol)
              .sorted()
              .collect(java.util.stream.Collectors.joining(","));
    } else {
      resolutionStatus = "UNRESOLVED";
      outcome = "UNRESOLVED";
      detail = ((Resolution.Unresolved) resolution).reason();
    }

    var eventInserted =
        jdbc.sql(
                """
                insert into market_intelligence_event
                  (source_document_id, event_type, materiality, subject_name, resolution_status,
                   instrument_id, resolution_evidence, facts, event_at, published_at, source_available_at,
                   interpretation_status, ingestion_started_at, ingestion_recorded_at)
                select id, :eventType, :materiality, :subject, :resolution, :instrument,
                       jsonb_build_object('outcome',:outcome,'detail',:detail),
                       cast(:facts as jsonb), :eventAt, published_at, source_available_at,
                       case when source_available_at is null then 'QUARANTINED' else 'NOT_REQUESTED' end,
                       :ingestionStarted, clock_timestamp()
                from market_intelligence_source_document
                where id = :sourceId
                on conflict (source_document_id, subject_name) do nothing
                returning id, resolution_status, instrument_id, trace_id
                """)
            .param("sourceId", sourceId)
            .param("eventType", event.eventType().name())
            .param("materiality", event.materiality().name())
            .param("subject", subject)
            .param("resolution", resolutionStatus)
            .param("instrument", instrumentId)
            .param("outcome", outcome)
            .param("detail", detail)
            .param(
                "facts",
                event.factsJson() == null || event.factsJson().isBlank() ? "{}" : event.factsJson())
            .param("eventAt", timestamp(event.eventAt()))
            .param("ingestionStarted", Timestamp.from(ingestionStartedAt))
            .query((rs, rowNum) -> storedEvent(rs))
            .optional();
    StoredEvent stored = eventInserted.orElseGet(() -> findEvent(sourceId, subject).orElseThrow());
    if (eventInserted.isEmpty()) {
      recordDuplicate(stored.id(), ingestionStartedAt);
    }
    return new IngestResult(
        sourceId,
        stored.id(),
        stored.resolutionStatus(),
        stored.instrumentId(),
        sourceCreated,
        eventInserted.isPresent(),
        hash,
        stored.traceId());
  }

  private void recordDuplicate(long eventId, Instant receivedAt) {
    jdbc.sql(
            "insert into market_intelligence_duplicate_delivery (event_id, received_at) values (:event, :at)")
        .param("event", eventId)
        .param("at", Timestamp.from(receivedAt))
        .update();
  }

  private Optional<StoredEvent> findEvent(long sourceId, String subject) {
    return jdbc.sql(
            """
            select id, resolution_status, instrument_id, trace_id
            from market_intelligence_event
            where source_document_id = :sourceId and subject_name = :subject
            """)
        .param("sourceId", sourceId)
        .param("subject", subject)
        .query((rs, rowNum) -> storedEvent(rs))
        .optional();
  }

  private static StoredEvent storedEvent(ResultSet rs) throws SQLException {
    return new StoredEvent(
        rs.getLong("id"),
        rs.getString("resolution_status"),
        rs.getObject("instrument_id", Long.class),
        rs.getObject("trace_id", UUID.class));
  }

  private static void validate(SourceDocument source, EventInput event) {
    Objects.requireNonNull(source, "source");
    Objects.requireNonNull(event, "event");
    requireText(source.sourceName(), "sourceName");
    requireText(source.externalId(), "externalId");
    requireText(source.title(), "title");
    requireText(source.licenceName(), "licenceName");
    requireText(source.rawPayloadJson(), "rawPayloadJson");
    requireText(event.subjectName(), "subjectName");
    Objects.requireNonNull(event.eventType(), "eventType");
    Objects.requireNonNull(event.materiality(), "materiality");
    Objects.requireNonNull(source.sourceSeenAt(), "sourceSeenAt");
    requireHttpUrl(source.canonicalUrl(), "canonicalUrl");
    if (source.licenceUrl() != null && !source.licenceUrl().isBlank()) {
      requireHttpUrl(source.licenceUrl(), "licenceUrl");
    }
  }

  private static void requireHttpUrl(String value, String field) {
    if (value == null
        || !(value.trim().toLowerCase(Locale.ROOT).startsWith("https://")
            || value.trim().toLowerCase(Locale.ROOT).startsWith("http://"))) {
      throw new IllegalArgumentException(field + " must be an http(s) URL");
    }
  }

  private static void requireText(String value, String field) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(field + " is required");
    }
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.trim();
  }

  private static Timestamp timestamp(Instant value) {
    return value == null ? null : Timestamp.from(value);
  }

  private static String sha256(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException("SHA-256 is unavailable", impossible);
    }
  }
}
