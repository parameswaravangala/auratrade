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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
      "auratrade.news.shadow-review.enabled=true",
      "auratrade.news.automatic-validation.qualified-sources=Shadow fixture"
    })
class MarketIntelligenceShadowReviewIT extends PostgresIntegrationTest {

  @Autowired MarketIntelligenceIngestionService ingestion;
  @Autowired MarketIntelligenceAssessmentService assessments;
  @Autowired MarketIntelligenceShadowReview reviews;
  @Autowired SpecialistOperatorReview operators;
  @Autowired SpecialistValidationControl validation;
  @Autowired IndependentSpecialistVerification verifier;
  @Autowired ValidatedIntelligenceRelease releases;
  @Autowired MarketIntelligenceTraceService traces;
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

  @Test
  void automaticClaimsPauseAndResumeWithoutChangingTheManualReviewPath() {
    var input = persist();
    when(gateway.call(any(), anyString(), anyString(), any(CallOptions.class)))
        .thenReturn(answer("{\"summary\":\"A synthetic policy release was observed [E1].\"}"));
    validation.setEnabled(false, "fixture-owner");
    reviews.reviewAutomatically(input.traceId());
    assertThat(reviews.find(input.traceId())).isEmpty();

    validation.setEnabled(true, "fixture-owner");
    try {
      reviews.reviewAutomatically(input.traceId());
      assertThat(reviews.find(input.traceId()).orElseThrow().state())
          .isEqualTo(State.REVIEW_REQUIRED);
      reviews.reviewAutomatically(input.traceId());
      verify(gateway, times(1)).call(any(), anyString(), anyString(), any(CallOptions.class));
      assertThat(interpretation(input.eventId())).isEqualTo("NOT_REQUESTED");
    } finally {
      validation.setEnabled(false, "fixture-owner");
    }
    assertThat(reviews.find(input.traceId()).orElseThrow().state())
        .isEqualTo(State.REVIEW_REQUIRED);
  }

  @Test
  void pausingLeavesAnExistingLeaseRunningAndPreventsDuplicateAndNewCalls() throws Exception {
    var first = persist();
    var next = persist();
    var entered = new CountDownLatch(1);
    var finish = new CountDownLatch(1);
    when(gateway.call(any(), anyString(), anyString(), any(CallOptions.class)))
        .thenAnswer(call -> {
          entered.countDown();
          if (!finish.await(10, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Fixture did not release the model");
          }
          return answer("{\"summary\":\"A synthetic policy release was observed [E1].\"}");
        });

    validation.setEnabled(true, "fixture-owner");
    var inFlight = CompletableFuture.runAsync(() -> reviews.reviewAutomatically(first.traceId()));
    try {
      assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
      assertThat(reviews.find(first.traceId()).orElseThrow().state()).isEqualTo(State.RUNNING);
      reviews.reviewAutomatically(first.traceId());
      validation.setEnabled(false, "fixture-owner");
      reviews.reviewAutomatically(next.traceId());
      assertThat(reviews.find(next.traceId())).isEmpty();
    } finally {
      finish.countDown();
      validation.setEnabled(false, "fixture-owner");
      inFlight.get(10, TimeUnit.SECONDS);
    }
    assertThat(reviews.find(first.traceId()).orElseThrow().state())
        .isEqualTo(State.REVIEW_REQUIRED);
    verify(gateway, times(1)).call(any(), anyString(), anyString(), any(CallOptions.class));
  }

  @Test
  void malformedModelOutputIsQuarantinedWithoutLeavingTheLeaseRunning() {
    var input = persist();
    when(gateway.call(any(), anyString(), anyString(), any(CallOptions.class)))
        .thenReturn(answer("not-json"));
    var result = reviews.review(input.traceId());
    assertThat(result.state()).isEqualTo(State.QUARANTINED);
    assertThat(result.reason()).isEqualTo("INVALID_MODEL_OUTPUT");
    assertThat(interpretation(input.eventId())).isEqualTo("NOT_REQUESTED");
  }

  @Test
  void releasesOnlyAnApprovedExactDraftWithAnIndependentQualifiedReference() {
    var input = persist();
    String expected = "A synthetic policy release was observed [E1].";
    when(gateway.call(any(), anyString(), anyString(), any(CallOptions.class)))
        .thenReturn(answer("{\"summary\":\"" + expected + "\"}"));
    validation.setEnabled(true, "fixture-owner");
    try {
      reviews.reviewAutomatically(input.traceId());
    } finally {
      validation.setEnabled(false, "fixture-owner");
    }
    var draft =
        operators.queue().stream()
            .filter(item -> item.traceId().equals(input.traceId()))
            .findFirst()
            .orElseThrow();
    var version = draft.draftVersion();
    operators.claim(input.traceId(), version, "fixture-reviewer");
    operators.decide(
        input.traceId(),
        version,
        "fixture-reviewer",
        SpecialistOperatorReview.Decision.APPROVED,
        "Evidence checked");

    verifier.verifyCompletedDrafts(java.util.List.of("Shadow fixture"));
    assertThat(verification(input.traceId())).isEqualTo("REVIEW_REQUIRED");
    assertThatThrownBy(() -> releases.release(input.traceId(), version, "fixture-owner"))
        .isInstanceOf(IllegalStateException.class);
    assertThat(interpretation(input.eventId())).isEqualTo("NOT_REQUESTED");

    addReference(input.eventId(), expected);
    verifier.verifyCompletedDrafts(java.util.List.of("Shadow fixture"));
    assertThat(verification(input.traceId())).isEqualTo("VERIFIED");
    assertThatThrownBy(() -> releases.release(input.traceId(), UUID.randomUUID(), "fixture-owner"))
        .isInstanceOf(IllegalStateException.class);
    var release = releases.release(input.traceId(), version, "fixture-owner");
    assertThat(release.summary()).isEqualTo(expected);
    assertThat(release.qualificationVersion()).isEqualTo("fixture-v1");
    assertThat(release.releasedAt()).isNotNull();
    assertThat(interpretation(input.eventId())).isEqualTo("PUBLISHED");
    assertThat(releases.release(input.traceId(), version, "fixture-owner")).isEqualTo(release);
    assertThat(traces.find(input.traceId()).orElseThrow().validatedRelease().releasedAt())
        .isEqualTo(release.releasedAt().toInstant());
  }

  @Test
  void quarantinesAStructurallyValidDraftWhenItDiffersFromQualifiedEvidence() {
    var input = persist();
    addReference(input.eventId(), "A synthetic policy release was observed [E1].");
    when(gateway.call(any(), anyString(), anyString(), any(CallOptions.class)))
        .thenReturn(answer("{\"summary\":\"Invented material claim [E1].\"}"));
    validation.setEnabled(true, "fixture-owner");
    try {
      reviews.reviewAutomatically(input.traceId());
    } finally {
      validation.setEnabled(false, "fixture-owner");
    }
    verifier.verifyCompletedDrafts(java.util.List.of("Shadow fixture"));
    assertThat(verification(input.traceId())).isEqualTo("QUARANTINED");
    var draft =
        operators.queue().stream()
            .filter(item -> item.traceId().equals(input.traceId()))
            .findFirst()
            .orElseThrow();
    operators.claim(input.traceId(), draft.draftVersion(), "fixture-reviewer");
    operators.decide(
        input.traceId(),
        draft.draftVersion(),
        "fixture-reviewer",
        SpecialistOperatorReview.Decision.APPROVED,
        "Tested the release fence");
    assertThatThrownBy(
            () -> releases.release(input.traceId(), draft.draftVersion(), "fixture-owner"))
        .isInstanceOf(IllegalStateException.class);
    assertThat(interpretation(input.eventId())).isEqualTo("NOT_REQUESTED");
  }

  private String verification(UUID traceId) {
    return traces.find(traceId).orElseThrow().stages().stream()
        .filter(stage -> stage.name().equals("INDEPENDENT_VERIFICATION"))
        .findFirst()
        .orElseThrow()
        .state();
  }

  private void addReference(long event, String expected) {
    jdbc.sql(
            """
            insert into specialist_verification_reference
              (event_id, source_hash, independent_url, expected_summary, qualification_version, qualified_at)
            select e.id, s.content_hash, 'https://review.example.test/independent',
                   :summary, 'fixture-v1', now() - interval '1 minute'
              from market_intelligence_event e
              join market_intelligence_source_document s on s.id = e.source_document_id
             where e.id = :event
            """)
        .param("event", event)
        .param("summary", expected)
        .update();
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
