package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RecommendationDecisionPreviewTest {
  private static final Instant NOW = Instant.parse("2026-12-08T05:00:00Z");

  private static RecommendationDecisionPreview.Candidate candidate(
      long id, String state, int rank, Instant expiry, boolean warning, boolean held) {
    return new RecommendationDecisionPreview.Candidate(
        id,
        1,
        42,
        "SAMPLE",
        "fixture",
        "1.0.0",
        state,
        rank,
        "COMPLETED",
        BigDecimal.valueOf(100),
        "PASSED",
        NOW.minusSeconds(20),
        NOW.minusSeconds(10),
        expiry,
        warning,
        held,
        List.of("71eec850-09c1-4532-ad64-4974904c16b1"));
  }

  @Test
  void blocksTerminalExpiredWarningAndHeldCandidates() {
    var decisions =
        RecommendationDecisionPreview.classify(
            List.of(
                candidate(1, "INVALIDATED", 1, NOW.plusSeconds(60), false, false),
                candidate(2, "PUBLISHED", 1, NOW, false, false),
                candidate(3, "PUBLISHED", 1, NOW.plusSeconds(60), true, false),
                candidate(4, "PUBLISHED", 1, NOW.plusSeconds(60), false, true),
                candidate(5, "PUBLISHED", 6, NOW.plusSeconds(60), false, false)),
            NOW,
            Map.of());
    assertThat(decisions)
        .extracting(RecommendationDecisionPreview.Decision::reason)
        .containsExactly(
            "INVALIDATED", "EXPIRED", "UNREVIEWED_WARNINGS", "HELD_OR_PENDING", "OUTSIDE_TOP_FIVE");
  }

  @Test
  void eligibleCandidateIsOnlyARehearsalAndDuplicatesAreBlocked() {
    var decisions =
        RecommendationDecisionPreview.classify(
            List.of(
                candidate(1, "PUBLISHED", 1, NOW.plusSeconds(60), false, false),
                candidate(2, "PUBLISHED", 2, NOW.plusSeconds(60), false, false)),
            NOW,
            Map.of(42L, new RecommendationRiskEvidence.Check(null, null, null, null, null, null)));
    assertThat(decisions)
        .extracting(RecommendationDecisionPreview.Decision::reason)
        .containsExactly("PAPER_PREVIEW_ONLY", "DUPLICATE_INSTRUMENT");
  }

  @Test
  void requiresTwoConsecutiveCompleteMinutesAfterAnIntradayFeedGap() {
    var fresh = new RecommendationRiskEvidence.Minute(NOW.minusSeconds(60), true);
    var incomplete = new RecommendationRiskEvidence.Minute(NOW.minusSeconds(120), false);
    var prior = new RecommendationRiskEvidence.Minute(NOW.minusSeconds(120), true);
    var separated = new RecommendationRiskEvidence.Minute(NOW.minusSeconds(180), true);
    var stale = new RecommendationRiskEvidence.Minute(NOW.minusSeconds(181), true);

    assertThat(RecommendationRiskEvidence.minuteBlocker(List.of(), NOW))
        .isEqualTo("STALE_INTRADAY_DATA");
    assertThat(RecommendationRiskEvidence.minuteBlocker(List.of(stale), NOW))
        .isEqualTo("STALE_INTRADAY_DATA");
    assertThat(RecommendationRiskEvidence.minuteBlocker(List.of(incomplete), NOW))
        .isEqualTo("INCOMPLETE_INTRADAY_DATA");
    assertThat(RecommendationRiskEvidence.minuteBlocker(List.of(fresh, incomplete), NOW))
        .isEqualTo("AWAITING_STABLE_INTRADAY_DATA");
    assertThat(RecommendationRiskEvidence.minuteBlocker(List.of(fresh, separated), NOW))
        .isEqualTo("AWAITING_STABLE_INTRADAY_DATA");
    assertThat(RecommendationRiskEvidence.minuteBlocker(List.of(fresh, prior), NOW)).isNull();
  }

  @Test
  void blocksMissingAndIlliquidMarketEvidenceBeforeFurtherReview() {
    var setup = candidate(1, "PUBLISHED", 1, NOW.plusSeconds(60), false, false);
    assertThat(
            RecommendationDecisionPreview.classify(List.of(setup), NOW, Map.of())
                .getFirst()
                .reason())
        .isEqualTo("MARKET_EVIDENCE_UNAVAILABLE");
    var thin =
        new RecommendationRiskEvidence.Check(
            "BELOW_MINIMUM_TRADED_VALUE",
            null,
            null,
            new BigDecimal("500"),
            new BigDecimal("10000000"),
            null);
    var blocked =
        RecommendationDecisionPreview.classify(List.of(setup), NOW, Map.of(42L, thin)).getFirst();
    assertThat(blocked.outcome()).isEqualTo("BLOCKED");
    assertThat(blocked.reason()).isEqualTo("BELOW_MINIMUM_TRADED_VALUE");
    assertThat(blocked.marketEvidence()).isEqualTo(thin);
  }

  @Test
  void legacyCannotBeConfiguredForIntraday() {
    assertThatThrownBy(() ->
            AccountExecutionPolicy.validate(
                AccountExecutionPolicy.Style.INTRADAY,
                AccountExecutionPolicy.EntrySource.LEGACY_SCREEN))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
