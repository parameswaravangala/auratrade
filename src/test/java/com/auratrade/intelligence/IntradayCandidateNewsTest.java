package com.auratrade.intelligence;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.context.PointInTimeContextProvider.Evidence;
import com.auratrade.context.PointInTimeContextProvider.TimestampQuality;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class IntradayCandidateNewsTest {
  private static final Instant DECISION = Instant.parse("2026-12-01T04:00:00Z");
  private static final Instant BEFORE = DECISION.minusSeconds(60);
  private static final Instant AFTER = DECISION.plusSeconds(1);

  @Test
  void excludesFutureAvailabilityIngestionPublicationAndEvents() {
    var known = evidence("known", BEFORE, DECISION, BEFORE, BEFORE, TimestampQuality.VERIFIED);
    var result =
        IntradayRunRecorder.boundedNews(
            DECISION,
            List.of(
                known,
                evidence("future-source", AFTER, BEFORE, BEFORE, BEFORE, TimestampQuality.VERIFIED),
                evidence(
                    "late-ingestion", BEFORE, AFTER, BEFORE, BEFORE, TimestampQuality.VERIFIED),
                evidence(
                    "future-publication", BEFORE, BEFORE, AFTER, BEFORE, TimestampQuality.VERIFIED),
                evidence(
                    "future-event", BEFORE, BEFORE, BEFORE, AFTER, TimestampQuality.VERIFIED)));
    assertThat(result.decisionAt()).isEqualTo(DECISION);
    assertThat(result.availability()).isEqualTo("AVAILABLE");
    assertThat(result.evidence()).containsExactly(known);
  }

  @Test
  void missingOrUnverifiedNewsDoesNotBecomeAvailableEvidence() {
    var unknown = evidence("unknown", BEFORE, BEFORE, BEFORE, BEFORE, TimestampQuality.UNKNOWN);
    var result = IntradayRunRecorder.boundedNews(DECISION, List.of(unknown));
    assertThat(result.availability()).isEqualTo("UNAVAILABLE");
    assertThat(result.evidence()).isEmpty();
  }

  @Test
  void emptyEvidenceIsExplicitlyUnavailable() {
    var result = IntradayRunRecorder.boundedNews(DECISION, List.of());
    assertThat(result.availability()).isEqualTo("UNAVAILABLE");
    assertThat(result.evidence()).isEmpty();
  }

  @Test
  void selectsRecentDeclaredMaterialityForResearchReviewOnly() {
    var high = event("high", "HIGH", BEFORE);
    var medium = event("medium", "MEDIUM", BEFORE);
    var low = event("low", "LOW", BEFORE);
    var old = event("old", "HIGH", DECISION.minusSeconds(86401));
    var future = event("future", "HIGH", AFTER);
    var news =
        IntradayRunRecorder.boundedNews(DECISION, List.of(high, medium, low, old, future));
    var events = IntradayRunRecorder.materialEvents(news, new ObjectMapper());
    assertThat(events)
        .extracting(IntradayRunRecorder.MaterialEvent::recordId)
        .containsExactly("high", "medium");
  }

  private static Evidence event(String id, String materiality, Instant at) {
    String payload =
        "{\"eventType\":\"FINANCIAL_RESULTS\",\"materiality\":\"" + materiality + "\"}";
    return new Evidence(
        "TEST",
        id,
        1,
        at,
        at,
        at,
        at,
        null,
        at,
        TimestampQuality.VERIFIED,
        "event-ledger-v1",
        payload,
        "{}",
        false,
        "VALID");
  }

  private static Evidence evidence(
      String id,
      Instant available,
      Instant ingested,
      Instant published,
      Instant event,
      TimestampQuality quality) {
    return new Evidence(
        "TEST", id, 1, event, published, available, BEFORE, null, ingested, quality, "1", "{}",
        "{}", false, "VALID");
  }
}
