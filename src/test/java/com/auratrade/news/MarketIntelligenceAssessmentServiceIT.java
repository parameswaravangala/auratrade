package com.auratrade.news;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.news.IntelligencePublication.Mode;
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
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
      "auratrade.news.publication.approved-sources=Assessment fixture",
      "auratrade.news.automatic-validation.qualified-sources=Reserve Bank of India"
    })
class MarketIntelligenceAssessmentServiceIT extends PostgresIntegrationTest {

  @Autowired MarketIntelligenceIngestionService ingestion;
  @Autowired MarketIntelligenceAssessmentService assessments;
  @Autowired JdbcClient jdbc;
  @Autowired IntelligencePublication publication;
  @Autowired SourceAvailabilityVerification sourceVerification;
  @Autowired OfficialRssCollector collector;

  @Test
  @Transactional
  void verifiesAvailabilityOnAnAuditedRevisionWhileTheOriginalRemainsQuarantined() {
    var input = persist(EventType.MACRO_OR_POLICY, null);
    assertThat(sourceVerification.pending())
        .extracting(SourceAvailabilityVerification.Candidate::traceId)
        .contains(input.traceId());
    assertThat(assessments.screen(input.traceId()).stage()).isEqualTo(Stage.QUARANTINED);
    Instant release = Instant.now().minusSeconds(120);
    var result =
        sourceVerification.verify(
            input.traceId(),
            release,
            "https://example.test/release",
            "Fixture documents release time and timezone",
            "fixture-reviewer");
    assertThat(result.revisedTraceId()).isNotEqualTo(input.traceId());
    assertThat(result.assessment().stage()).isEqualTo(Stage.PRELIMINARY);
    assertThat(sourceVerification.pending())
        .extracting(SourceAvailabilityVerification.Candidate::traceId)
        .doesNotContain(input.traceId());
    assertThat(assessments.find(input.traceId()).orElseThrow().stage())
        .isEqualTo(Stage.QUARANTINED);
    assertThat(
            sourceVerification
                .verify(
                    input.traceId(),
                    release,
                    "https://example.test/release",
                    "Fixture documents release time and timezone",
                    "fixture-reviewer")
                .revisedTraceId())
        .isEqualTo(result.revisedTraceId());
    assertThatThrownBy(() ->
            sourceVerification.verify(
                input.traceId(),
                release,
                "https://other.test/release",
                "Wrong host",
                "fixture-reviewer"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(
            jdbc.sql(
                    "select count(*) from audit_event where action = 'SOURCE_AVAILABILITY_ATTESTED' and target_id = :target")
                .param("target", result.revisedTraceId().toString())
                .query(Long.class)
                .single())
        .isEqualTo(1);
  }

  @Test
  @Transactional
  void provisionalModeShowsOnlyApprovedScreenedSourceFactsAndCanBeReversed() {
    var known = persist(EventType.MACRO_OR_POLICY, Instant.now().minusSeconds(120));
    var unknown = persist(EventType.MACRO_OR_POLICY, null);
    var other =
        persist(EventType.MACRO_OR_POLICY, Instant.now().minusSeconds(120), "Other fixture");
    var privateDraft = persist(EventType.MACRO_OR_POLICY, Instant.now().minusSeconds(120));
    for (var input : java.util.List.of(known, unknown, other, privateDraft)) {
      assessments.screen(input.traceId());
    }
    jdbc.sql(
            """
            insert into market_intelligence_shadow_review
              (event_id, lease_token, attempts, state, started_at, lease_until)
            values (:event, gen_random_uuid(), 1, 'QUARANTINED', now(), now())
            """)
        .param("event", privateDraft.eventId())
        .update();

    assertThat(publication.mode()).isEqualTo(Mode.STRICT);
    assertThat(publication.canScreenForPreview("Assessment fixture")).isFalse();
    assertThat(publication.previews()).isEmpty();
    assertThat(publication.setMode(Mode.PROVISIONAL, "publication-fixture"))
        .isEqualTo(Mode.PROVISIONAL);
    publication.setMode(Mode.PROVISIONAL, "publication-fixture");
    assertThat(publication.canScreenForPreview("Assessment fixture")).isTrue();
    assertThat(publication.canScreenForPreview("Other fixture")).isFalse();
    assertThat(publication.previews())
        .extracting(IntelligencePublication.Preview::traceId)
        .contains(known.traceId())
        .doesNotContain(unknown.traceId(), other.traceId(), privateDraft.traceId());

    publication.setMode(Mode.STRICT, "publication-fixture");
    assertThat(publication.previews()).isEmpty();
    assertThat(
            jdbc.sql(
                    """
                    select count(*) from audit_event
                    where actor = 'publication-fixture' and action = 'INTELLIGENCE_PUBLICATION_MODE_CHANGED'
                    """)
                .query(Long.class)
                .single())
        .isEqualTo(2);
  }

  @Test
  @Transactional
  void qualifiedSourcesRemainScreenedInStrictModeWithoutGrantingPublication() {
    publication.setMode(Mode.STRICT, "qualification-fixture");
    var results =
        collector.ingestSnapshot(
            OfficialRssAdapter.Publisher.RBI,
            """
            <rss><channel><item><title>Synthetic policy release</title>
              <link>https://www.rbi.org.in/fixture/scrum-57</link>
              <pubDate>Fri, 04 Dec 2026 17:00:00</pubDate>
            </item></channel></rss>
            """,
            Instant.now());
    assertThat(results).hasSize(1);
    var event = results.getFirst();
    assertThat(assessments.find(event.traceId()).orElseThrow().stage())
        .isEqualTo(Stage.QUARANTINED);
    assertThat(interpretationStatus(event.eventId())).isEqualTo("QUARANTINED");
    assertThat(publication.mode()).isEqualTo(Mode.STRICT);
    assertThat(publication.previews()).isEmpty();
  }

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
    return persist(type, available, "Assessment fixture");
  }

  private MarketIntelligenceIngestionService.IngestResult persist(
      EventType type, Instant available, String sourceName) {
    String id = UUID.randomUUID().toString();
    var source =
        new SourceDocument(
            sourceName,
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
