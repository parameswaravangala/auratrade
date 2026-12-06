package com.auratrade.news;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.llmgateway.CallOptions;
import com.auratrade.llmgateway.LlmGateway;
import com.auratrade.llmgateway.LlmResult;
import com.auratrade.llmgateway.Tier;
import com.auratrade.llmgateway.TokenUsage;
import com.auratrade.news.MarketIntelligenceIngestionService.EventInput;
import com.auratrade.news.MarketIntelligenceIngestionService.EventType;
import com.auratrade.news.MarketIntelligenceIngestionService.Materiality;
import com.auratrade.news.MarketIntelligenceIngestionService.SourceDocument;
import com.auratrade.news.MarketIntelligenceShadowReview.State;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = "auratrade.news.shadow-review.enabled=true")
class MarketIntelligenceShadowReviewIT extends PostgresIntegrationTest {

  @Autowired MarketIntelligenceIngestionService ingestion;
  @Autowired MarketIntelligenceAssessmentService assessments;
  @Autowired MarketIntelligenceShadowReview reviews;
  @Autowired SpecialistOperatorReview operators;
  @Autowired JdbcClient jdbc;
  @MockitoBean LlmGateway gateway;

  @Test
  void retainsValidSummaryAsPrivateReviewAndDoesNotInvokeTheModelOnReplay() {
    var input = persist();
    when(gateway.call(any(), anyString(), anyString(), any(CallOptions.class)))
        .thenReturn(answer("{\"summary\":\"A synthetic policy release was observed [E1].\"}"));

    var result = reviews.review(input.traceId());
    assertThat(result.state()).isEqualTo(State.REVIEW_REQUIRED);
    assertThat(result.modelRunId()).isEqualTo("fixture-run");
    assertThat(result.finishedAt()).isNotNull();
    assertThat(reviews.review(input.traceId())).isEqualTo(result);
    verify(gateway, times(1)).call(any(), anyString(), anyString(), any(CallOptions.class));
    assertThat(interpretation(input.eventId())).isEqualTo("NOT_REQUESTED");
  }

  @Test
  void claimAndDecisionAreVersionedIdempotentAndRemainPrivate() {
    var input = persist();
    when(gateway.call(any(), anyString(), anyString(), any(CallOptions.class)))
        .thenReturn(answer("{\"summary\":\"A synthetic policy release was observed [E1].\"}"));
    assertThat(reviews.review(input.traceId()).state()).isEqualTo(State.REVIEW_REQUIRED);
    var draft =
        operators.queue().stream()
            .filter(item -> item.traceId().equals(input.traceId()))
            .findFirst()
            .orElseThrow();
    assertThat(draft.reviewer()).isNull();
    assertThatThrownBy(() -> operators.claim(input.traceId(), UUID.randomUUID(), "reviewer"))
        .isInstanceOf(IllegalStateException.class);

    var claimed = operators.claim(input.traceId(), draft.draftVersion(), "reviewer");
    assertThat(operators.claim(input.traceId(), draft.draftVersion(), "reviewer"))
        .isEqualTo(claimed);
    var approval = SpecialistOperatorReview.Decision.APPROVED;
    assertThatThrownBy(() ->
            operators.decide(
                input.traceId(), draft.draftVersion(), "different", approval, "Checked"))
        .isInstanceOf(IllegalStateException.class);
    var decision =
        operators.decide(input.traceId(), draft.draftVersion(), "reviewer", approval, "Checked");
    assertThat(decision.decision()).isEqualTo(approval);
    assertThat(
            operators.decide(
                input.traceId(), draft.draftVersion(), "reviewer", approval, "Checked"))
        .isEqualTo(decision);
    assertThat(interpretation(input.eventId())).isEqualTo("NOT_REQUESTED");
    assertThat(
            jdbc.sql("select count(*) from audit_event where target_id = :trace")
                .param("trace", input.traceId().toString())
                .query(Long.class)
                .single())
        .isEqualTo(2);
  }

  @Test
  void returnedDraftCanBeReprocessedOnceWithASeparateReviewVersion() {
    var input = persist();
    when(gateway.call(any(), anyString(), anyString(), any(CallOptions.class)))
        .thenReturn(answer("{\"summary\":\"A synthetic policy release was observed [E1].\"}"));
    reviews.review(input.traceId());
    var original =
        operators.queue().stream()
            .filter(draft -> draft.traceId().equals(input.traceId()))
            .findFirst()
            .orElseThrow();
    operators.claim(input.traceId(), original.draftVersion(), "reviewer");
    operators.decide(
        input.traceId(),
        original.draftVersion(),
        "reviewer",
        SpecialistOperatorReview.Decision.RETURNED,
        "Recheck source");

    assertThat(reviews.review(input.traceId()).state()).isEqualTo(State.REVIEW_REQUIRED);
    var revised =
        operators.queue().stream()
            .filter(draft -> draft.traceId().equals(input.traceId()))
            .findFirst()
            .orElseThrow();
    assertThat(revised.draftVersion()).isNotEqualTo(original.draftVersion());
    assertThat(revised.reviewer()).isNull();
    assertThat(revised.canReturn()).isFalse();
    assertThatThrownBy(() -> operators.claim(input.traceId(), original.draftVersion(), "reviewer"))
        .isInstanceOf(IllegalStateException.class);
    verify(gateway, times(2)).call(any(), anyString(), anyString(), any(CallOptions.class));
    assertThat(interpretation(input.eventId())).isEqualTo("NOT_REQUESTED");
  }

  @Test
  void quarantinesUnsupportedCitationsAndDoesNotPublishThem() {
    var input = persist();
    when(gateway.call(any(), anyString(), anyString(), any(CallOptions.class)))
        .thenReturn(answer("{\"summary\":\"Unsupported claim [E2].\"}"));

    var result = reviews.review(input.traceId());
    assertThat(result.state()).isEqualTo(State.QUARANTINED);
    assertThat(result.summary()).isNull();
    assertThat(interpretation(input.eventId())).isEqualTo("NOT_REQUESTED");
  }

  private MarketIntelligenceIngestionService.IngestResult persist() {
    String id = UUID.randomUUID().toString();
    Instant published = Instant.now().minusSeconds(120);
    var source =
        new SourceDocument(
            "Shadow fixture",
            id,
            "https://example.test/" + id,
            "Synthetic macro release",
            published,
            published.plusSeconds(60),
            published,
            "Synthetic fixture",
            null,
            "{}",
            null);
    var result =
        ingestion.ingest(
            source,
            new EventInput(
                EventType.MACRO_OR_POLICY,
                Materiality.UNKNOWN,
                "Synthetic publisher",
                "{}",
                published));
    assessments.screen(result.traceId());
    return result;
  }

  private static LlmResult answer(String text) {
    return new LlmResult(
        text,
        Tier.LOCAL,
        "fixture-local",
        new TokenUsage(10, 4, 0, 0),
        BigDecimal.ZERO,
        "fixture-run");
  }

  private String interpretation(long eventId) {
    return jdbc.sql("select interpretation_status from market_intelligence_event where id = :id")
        .param("id", eventId)
        .query(String.class)
        .single();
  }
}
