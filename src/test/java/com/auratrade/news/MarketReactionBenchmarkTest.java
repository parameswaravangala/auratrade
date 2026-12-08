package com.auratrade.news;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.news.MarketReactionBenchmark.Outcome;
import com.auratrade.news.MarketReactionBenchmark.Sample;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MarketReactionBenchmarkTest {

  private static final UUID TRACE = UUID.fromString("2f448860-cddb-4dcc-ae71-8a543c71a68f");
  private static final Instant EVENT = Instant.parse("2026-12-04T05:00:00Z");

  @Test
  void measuresFirstBenchmarkAdjustedMoveAndLeadFromActualPublication() {
    var result =
        MarketReactionBenchmark.evaluate(
            TRACE,
            EVENT,
            EVENT.plusSeconds(10),
            Duration.ofMinutes(2),
            BigDecimal.valueOf(150),
            List.of(
                sample(0, 100, 100),
                sample(30, 102, 101),
                sample(60, 104, 101),
                sample(90, 108, 101)));
    assertThat(result.traceId()).isEqualTo(TRACE);
    assertThat(result.outcome()).isEqualTo(Outcome.MATERIAL_MOVE);
    assertThat(result.marketReactionAt()).isEqualTo(EVENT.plusSeconds(60));
    assertThat(result.abnormalMoveBps()).isEqualByComparingTo("300");
    assertThat(result.leadMs()).isEqualTo(50_000L);
  }

  @Test
  void leavesLeadUnknownAndDoesNotLookPastTheHorizon() {
    var last =
        MarketReactionBenchmark.evaluate(
            TRACE,
            EVENT,
            null,
            Duration.ofSeconds(45),
            BigDecimal.valueOf(150),
            List.of(sample(0, 100, 100), sample(60, 104, 101)));
    var crossed =
        MarketReactionBenchmark.evaluate(
            TRACE,
            EVENT,
            null,
            Duration.ofSeconds(60),
            BigDecimal.valueOf(150),
            List.of(sample(0, 100, 100), sample(60, 96, 99)));
    assertThat(last.outcome()).isEqualTo(Outcome.NO_POST_EVENT_OBSERVATION);
    assertThat(last.marketReactionAt()).isNull();
    assertThat(crossed.abnormalMoveBps()).isEqualByComparingTo("-300");
    assertThat(crossed.leadMs()).isNull();
  }

  @Test
  void rejectsUnorderedSamplesAndIgnoresStaleBaselines() {
    assertThatThrownBy(() ->
            MarketReactionBenchmark.evaluate(
                TRACE,
                EVENT,
                null,
                Duration.ofSeconds(60),
                BigDecimal.ONE,
                List.of(sample(30, 104, 101), sample(0, 100, 100))))
        .isInstanceOf(IllegalArgumentException.class);
    var stale =
        MarketReactionBenchmark.evaluate(
            TRACE,
            EVENT,
            null,
            Duration.ofSeconds(60),
            BigDecimal.ONE,
            List.of(sample(-61, 100, 100), sample(30, 104, 101)));
    assertThat(stale.outcome()).isEqualTo(Outcome.NO_BASELINE);
  }

  @Test
  void asOfAssessmentExcludesFutureReactionAndDistinguishesAnOpenHorizon() {
    var observations = List.of(sample(0, 100, 100), sample(60, 96, 99));
    var early =
        MarketReactionBenchmark.evaluateAsOf(
            TRACE,
            EVENT,
            EVENT.plusSeconds(30),
            Duration.ofMinutes(1),
            BigDecimal.valueOf(150),
            observations);
    var later =
        MarketReactionBenchmark.evaluateAsOf(
            TRACE,
            EVENT,
            EVENT.plusSeconds(60),
            Duration.ofMinutes(1),
            BigDecimal.valueOf(150),
            observations);
    assertThat(early.horizonElapsed()).isFalse();
    assertThat(early.reaction().outcome()).isEqualTo(Outcome.NO_POST_EVENT_OBSERVATION);
    assertThat(later.horizonElapsed()).isTrue();
    assertThat(later.reaction().outcome()).isEqualTo(Outcome.MATERIAL_MOVE);
    assertThat(later.reaction().abnormalMoveBps()).isEqualByComparingTo("-300");
  }

  private static Sample sample(long seconds, long security, long benchmark) {
    return new Sample(
        EVENT.plusSeconds(seconds), BigDecimal.valueOf(security), BigDecimal.valueOf(benchmark));
  }
}
