package com.auratrade.context;

import java.time.Instant;
import java.util.List;

/**
 * Contract for a context source that can answer historical as-of queries.
 *
 * <p>Implementations must filter by sourceAvailableAt <= decisionAt before selecting a revision.
 * Ingestion time is operational metadata and must never be used as a substitute for publication or
 * source-availability time. An observation with UNKNOWN timestamp quality is not eligible for
 * historical replay.
 */
public interface PointInTimeContextProvider {

  ContextType type();

  /**
   * Returns observations effective for {@code subjectKey} and publicly available no later than
   * {@code decisionAt}. Implementations must preserve missing/stale/unavailable states explicitly.
   */
  ContextResult asOf(String subjectKey, Instant decisionAt);

  enum ContextType {
    SECTOR,
    INSTITUTIONAL,
    FUNDAMENTAL,
    NEWS_EVENT,
    EXPOSURE
  }

  enum TimestampQuality {
    VERIFIED,
    PROVIDER_ASSERTED,
    DATE_ONLY,
    UNKNOWN
  }

  enum Availability {
    AVAILABLE,
    PARTIAL,
    STALE,
    UNAVAILABLE,
    QUARANTINED
  }

  record Evidence(
      String source,
      String sourceRecordId,
      int revision,
      Instant eventAt,
      Instant publishedAt,
      Instant sourceAvailableAt,
      Instant effectiveFrom,
      Instant effectiveTo,
      Instant ingestedAt,
      TimestampQuality timestampQuality,
      String schemaVersion,
      String payloadJson,
      String provenanceJson,
      boolean retraction,
      String qualityStatus) {}

  record ContextResult(
      ContextType type,
      String subjectKey,
      Instant decisionAt,
      Availability availability,
      List<Evidence> evidence,
      String unavailableReason) {
    public ContextResult {
      evidence = List.copyOf(evidence);
    }
  }
}
