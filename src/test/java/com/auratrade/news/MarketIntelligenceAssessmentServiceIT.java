package com.auratrade.news;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.news.MarketIntelligenceAssessmentService.Specialist;
import com.auratrade.news.MarketIntelligenceAssessmentService.Stage;
import com.auratrade.news.MarketIntelligenceIngestionService.EventInput;
import com.auratrade.news.MarketIntelligenceIngestionService.EventType;
import com.auratrade.news.MarketIntelligenceIngestionService.Materiality;
import com.auratrade.news.MarketIntelligenceIngestionService.SourceDocument;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class MarketIntelligenceAssessmentServiceIT extends PostgresIntegrationTest {

  @Autowired MarketIntelligenceIngestionService ingestion;
  @Autowired MarketIntelligenceAssessmentService assessments;
  @Autowired JdbcClient jdbc;

  @Test
  void knownMacroEvidenceProducesOneStablePreliminaryAssessment() {
    var input = persist(EventType.MACRO_OR_POLICY, Instant.now().minusSeconds(120));
    var screened = assessments.screen(input.traceId());
    assertThat(screened.traceId()).isEqualTo(input.traceId());
    assertThat(screened.stage()).isEqualTo(Stage.PRELIMINARY);
    assertThat(screened.specialist()).isEqualTo(Specialist.MACRO);
    assertThat(assessments.screen(input.traceId())).isEqualTo(screened);
    assertThat(assessments.find(input.traceId())).contains(screened);
    assertThat(interpretationStatus(input.eventId())).isEqualTo("NOT_REQUESTED");
  }

  @Test
  void unknownAvailabilityAndUnverifiedIssuersRemainQuarantined() {
    var unknownTime = persist(EventType.REGULATORY_ACTION, null);
    var timeDecision = assessments.screen(unknownTime.traceId());
    assertThat(timeDecision.stage()).isEqualTo(Stage.QUARANTINED);
    assertThat(timeDecision.specialist()).isEqualTo(Specialist.REGULATORY);
    assertThat(timeDecision.reason()).isEqualTo("SOURCE_AVAILABILITY_UNVERIFIED");

    var unknownIssuer = persist(EventType.FINANCIAL_RESULTS, Instant.now().minusSeconds(120));
    var issuerDecision = assessments.screen(unknownIssuer.traceId());
    assertThat(issuerDecision.stage()).isEqualTo(Stage.QUARANTINED);
    assertThat(issuerDecision.specialist()).isEqualTo(Specialist.CORPORATE);
    assertThat(issuerDecision.reason()).isEqualTo("ISSUER_UNVERIFIED");
    assertThat(interpretationStatus(unknownIssuer.eventId())).isEqualTo("NOT_REQUESTED");

    assertThatThrownBy(() -> assessments.screen(UUID.randomUUID()))
        .isInstanceOf(NoSuchElementException.class);
  }

  private MarketIntelligenceIngestionService.IngestResult persist(
      EventType type, Instant available) {
    String id = UUID.randomUUID().toString();
    var source =
        new SourceDocument(
            "Assessment fixture",
            id,
            "https://example.test/" + id,
            "Synthetic release",
            available,
            Instant.now().minusSeconds(60),
            available,
            "Synthetic fixture",
            null,
            "{}",
            null);
    return ingestion.ingest(
        source,
        new EventInput(type, Materiality.UNKNOWN, "zzzz assessment fixture", "{}", available));
  }

  private String interpretationStatus(long eventId) {
    return jdbc.sql("select interpretation_status from market_intelligence_event where id = :id")
        .param("id", eventId)
        .query(String.class)
        .single();
  }
}
