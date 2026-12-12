package com.auratrade.news;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.platform.audit.AuditLog;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest
class MarketIntelligenceTraceServiceIT extends PostgresIntegrationTest {
  @Autowired private JdbcClient jdbc;
  @Autowired private MarketIntelligenceTraceService traces;
  @Autowired private AuditLog audit;

  @Test
  void distinguishesThePublisherRecordAndTheOperatorDecisionFromValidatedRelease() {
    UUID trace = UUID.randomUUID();
    long source =
        jdbc.sql(
                """
                insert into market_intelligence_source_document
                  (source_name, external_id, canonical_url, title, published_at, source_seen_at,
                   licence_name, content_hash, raw_payload, ingestion_status)
                values ('RBI', :external, 'https://example.invalid/release', 'Synthetic source item',
                        '2026-12-08T10:00:00Z','2026-12-08T10:02:00Z','Fixture license',repeat('a',64),'{}','NORMALIZED')
                returning id
                """)
            .param("external", trace.toString())
            .query(Long.class)
            .single();
    long event =
        jdbc.sql(
                """
                insert into market_intelligence_event
                  (source_document_id, trace_id, event_type, materiality, subject_name, resolution_status,
                   ingestion_started_at, ingestion_recorded_at)
                values (:source,:trace,'REGULATORY','HIGH','Synthetic institution','UNRESOLVED',
                        '2026-12-08T10:02:01Z','2026-12-08T10:02:03Z')
                returning id
                """)
            .param("source", source)
            .param("trace", trace)
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into market_intelligence_assessment(event_id, screened_at, specialist, stage, reason)
            values (:event,'2026-12-08T10:02:05Z','REGULATORY','PRELIMINARY','Synthetic initial screen')
            """)
        .param("event", event)
        .update();
    UUID draft = UUID.randomUUID();
    jdbc.sql(
            """
            insert into market_intelligence_shadow_review
              (event_id,lease_token,attempts,state,started_at,lease_until,finished_at,model,model_run_id)
            values (:event,:draft,2,'REVIEW_REQUIRED','2026-12-08T10:02:06Z',
                    '2026-12-08T10:03:06Z','2026-12-08T10:02:20Z','fixture','fixture-run')
            """)
        .param("event", event)
        .param("draft", draft)
        .update();
    jdbc.sql(
            """
            insert into specialist_operator_review(event_id,draft_version,reviewer,decision,reason,decided_at)
            values (:event,:draft,'fixture-operator','APPROVED','Synthetic approval','2026-12-08T10:03:00Z')
            """)
        .param("event", event)
        .param("draft", draft)
        .update();

    var decisionAt = java.time.Instant.parse("2026-12-08T10:04:00Z");
    audit.record(
        "fixture-owner",
        "RECOMMENDATION_DECISION_PREVIEW",
        "PAPER_ACCOUNT",
        "fixture",
        null,
        AuditLog.details(
            "decisionAt", decisionAt.toString(),
            "preview",
                java.util.Map.of(
                    "decisions",
                    java.util.List.of(
                        java.util.Map.of(
                            "candidate",
                            java.util.Map.of(
                                "recommendationId",
                                101L,
                                "revision",
                                2,
                                "validatedEventTraceIds",
                                java.util.List.of(trace.toString())),
                            "outcome",
                            "BLOCKED",
                            "reason",
                            "UNREVIEWED_WARNINGS"),
                        java.util.Map.of(
                            "candidate",
                            java.util.Map.of(
                                "recommendationId",
                                303L,
                                "revision",
                                1,
                                "validatedEventTraceIds",
                                java.util.List.of(UUID.randomUUID().toString())),
                            "outcome",
                            "ELIGIBLE_FOR_FURTHER_REVIEW",
                            "reason",
                            "PAPER_PREVIEW_ONLY")))));

    var result = traces.find(trace).orElseThrow();
    assertThat(result.riskDecisions())
        .singleElement()
        .satisfies(decision -> {
          assertThat(decision.recommendationId()).isEqualTo(101);
          assertThat(decision.revision()).isEqualTo(2);
          assertThat(decision.decidedAt()).isEqualTo(decisionAt);
          assertThat(decision.outcome()).isEqualTo("BLOCKED");
          assertThat(decision.reason()).isEqualTo("UNREVIEWED_WARNINGS");
        });
    assertThat(result.provenance().source()).isEqualTo("RBI");
    assertThat(result.provenance().publisherTime()).isNotNull();
    assertThat(result.provenance().sourceAvailableAt()).isNull();
    assertThat(result.specialist().attempts()).isEqualTo(2);
    assertThat(result.specialist().draftVersion()).isEqualTo(draft);
    assertThat(result.operator().decision()).isEqualTo("APPROVED");
    assertThat(result.stages())
        .filteredOn(stage -> stage.name().equals("NORMALIZATION"))
        .singleElement()
        .satisfies(stage -> assertThat(stage.durationMs()).isEqualTo(2000L));
    assertThat(result.stages())
        .filteredOn(stage -> stage.name().equals("INDEPENDENT_VERIFICATION"))
        .singleElement()
        .satisfies(stage -> assertThat(stage.state()).isEqualTo("NOT_RECORDED"));
    assertThat(result.stages())
        .filteredOn(stage -> stage.name().equals("AURATRADE_PUBLICATION"))
        .singleElement()
        .satisfies(stage -> {
          assertThat(stage.state()).isEqualTo("NOT_REQUESTED");
          assertThat(stage.recordedAt()).isNull();
        });
    assertThat(result.advisories()).isEmpty();
    var overview =
        traces.overview(LocalDate.of(2026, 12, 8), "rbi", "OPERATOR_REVIEW", "APPROVED", false);
    assertThat(overview.traces())
        .extracting(MarketIntelligenceTraceService.TraceSummary::traceId)
        .contains(trace);
    assertThat(overview.stages())
        .filteredOn(stage -> stage.stage().equals("OPERATOR_REVIEW"))
        .singleElement()
        .satisfies(stage -> assertThat(stage.count()).isPositive());
    assertThat(
            traces
                .overview(LocalDate.of(2026, 12, 8), "rbi", "OPERATOR_REVIEW", "REJECTED", false)
                .traces())
        .noneMatch(summary -> summary.traceId().equals(trace));
    assertThat(traces.find(UUID.randomUUID())).isEmpty();
  }
}
