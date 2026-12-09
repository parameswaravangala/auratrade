package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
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
        held);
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
            NOW);
    assertThat(decisions)
        .extracting(RecommendationDecisionPreview.Decision::reason)
        .containsExactly(
            "NOT_PUBLISHED",
            "EXPIRED",
            "UNREVIEWED_WARNINGS",
            "HELD_OR_PENDING",
            "OUTSIDE_TOP_FIVE");
  }

  @Test
  void eligibleCandidateIsOnlyARehearsalAndDuplicatesAreBlocked() {
    var decisions =
        RecommendationDecisionPreview.classify(
            List.of(
                candidate(1, "PUBLISHED", 1, NOW.plusSeconds(60), false, false),
                candidate(2, "PUBLISHED", 2, NOW.plusSeconds(60), false, false)),
            NOW);
    assertThat(decisions)
        .extracting(RecommendationDecisionPreview.Decision::reason)
        .containsExactly("PAPER_PREVIEW_ONLY", "DUPLICATE_INSTRUMENT");
  }

  @Test
  void legacyCannotBeConfiguredForIntraday() {
    assertThatThrownBy(
            () ->
                AccountExecutionPolicy.validate(
                    AccountExecutionPolicy.Style.INTRADAY,
                    AccountExecutionPolicy.EntrySource.LEGACY_SCREEN))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
