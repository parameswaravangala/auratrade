package com.auratrade.news;

import com.auratrade.marketdata.Resolution;
import com.auratrade.marketdata.ShareRef;
import com.auratrade.marketdata.SymbolResolverService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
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
      String contentHash) {}

  private final JdbcClient jdbc;
  private final SymbolResolverService resolver;

  public MarketIntelligenceIngestionService(JdbcClient jdbc, SymbolResolverService resolver) {
    this.jdbc = jdbc;
    this.resolver = resolver;
  }

  @Transactional
  public IngestResult ingest(SourceDocument source, EventInput event) {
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
                        case when :available is null then 'QUARANTINED' else 'NORMALIZED' end,
                        case when :available is null then 'Source availability timestamp is unknown' end)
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
        inserted.orElseGet(
            () ->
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

    Resolution resolution = resolver.resolve(event.subjectName());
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
                   interpretation_status)
                values (:sourceId, :eventType, :materiality, :subject, :resolution, :instrument,
                        jsonb_build_object('outcome',:outcome,'detail',:detail),
                        cast(:facts as jsonb), :eventAt, :published, :available,
                        case when :available is null then 'QUARANTINED' else 'NOT_REQUESTED' end)
                on conflict (source_document_id, subject_name) do nothing
                returning id
                """)
            .param("sourceId", sourceId)
            .param("eventType", event.eventType().name())
            .param("materiality", event.materiality().name())
            .param("subject", event.subjectName().trim())
            .param("resolution", resolutionStatus)
            .param("instrument", instrumentId)
            .param("outcome", outcome)
            .param("detail", detail)
            .param(
                "facts",
                event.factsJson() == null || event.factsJson().isBlank() ? "{}" : event.factsJson())
            .param("eventAt", timestamp(event.eventAt()))
            .param("published", timestamp(source.publishedAt()))
            .param("available", timestamp(source.sourceAvailableAt()))
            .query(Long.class)
            .optional();
    boolean eventCreated = eventInserted.isPresent();
    long eventId =
        eventInserted.orElseGet(
            () ->
                jdbc.sql(
                        "select id from market_intelligence_event where source_document_id=:sourceId and subject_name=:subject")
                    .param("sourceId", sourceId)
                    .param("subject", event.subjectName().trim())
                    .query(Long.class)
                    .single());

    return new IngestResult(
        sourceId, eventId, resolutionStatus, instrumentId, sourceCreated, eventCreated, hash);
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
