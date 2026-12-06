package com.auratrade.news;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.news.OfficialSourceCoverageAudit.Outcome;
import com.auratrade.news.OfficialSourceCoverageAudit.Reference;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class OfficialSourceCoverageAuditTest {

  private static final Instant AVAILABLE = Instant.parse("2026-12-04T05:00:00Z");
  private static final Duration TARGET = Duration.ofMinutes(1);

  @Test
  void countsLateAndMissingSeparatelyFromNotDueAndUnknown() {
    var reference = new Reference("Fixture", "id", AVAILABLE);
    var onTime =
        OfficialSourceCoverageAudit.classify(
            reference, AVAILABLE.plusSeconds(60), TARGET, AVAILABLE.plusSeconds(90));
    var late =
        OfficialSourceCoverageAudit.classify(
            reference, AVAILABLE.plusSeconds(90), TARGET, AVAILABLE.plusSeconds(90));
    var missing =
        OfficialSourceCoverageAudit.classify(reference, null, TARGET, AVAILABLE.plusSeconds(60));
    var notDue =
        OfficialSourceCoverageAudit.classify(reference, null, TARGET, AVAILABLE.plusSeconds(59));
    var unknown =
        OfficialSourceCoverageAudit.classify(
            new Reference("Fixture", "id", null), AVAILABLE, TARGET, AVAILABLE.plusSeconds(90));
    var inverted =
        OfficialSourceCoverageAudit.classify(
            reference, AVAILABLE.minusSeconds(1), TARGET, AVAILABLE.plusSeconds(90));
    assertThat(onTime.outcome()).isEqualTo(Outcome.ON_TIME);
    assertThat(late.outcome()).isEqualTo(Outcome.LATE);
    assertThat(late.delayMs()).isEqualTo(90_000L);
    assertThat(missing.outcome()).isEqualTo(Outcome.MISSING);
    assertThat(notDue.outcome()).isEqualTo(Outcome.NOT_DUE);
    assertThat(unknown.outcome()).isEqualTo(Outcome.TIMING_UNKNOWN);
    assertThat(inverted.delayMs()).isNull();

    var coverage =
        OfficialSourceCoverageAudit.summarizeSource(
            "Fixture", List.of(onTime, late, missing, notDue, unknown));
    assertThat(coverage.references()).isEqualTo(5);
    assertThat(coverage.detected()).isEqualTo(3);
    assertThat(coverage.measuredDelays()).isEqualTo(2);
    assertThat(coverage.p50DelayMs()).isEqualTo(60_000L);
    assertThat(coverage.p95DelayMs()).isEqualTo(90_000L);
    assertThat(coverage.outcomes())
        .containsEntry(Outcome.MISSING, 1L)
        .containsEntry(Outcome.TIMING_UNKNOWN, 1L);
    var unavailable =
        OfficialSourceCoverageAudit.summarizeSource("Fixture", List.of(missing, notDue));
    assertThat(unavailable.p95DelayMs()).isNull();
  }
}
