package com.auratrade.intelligence;

import static com.auratrade.intelligence.RecommendationPolicy.Decision.*;
import static com.auratrade.intelligence.RecommendationPolicy.State.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.intelligence.RecommendationPolicy.Observation;
import com.auratrade.intelligence.RecommendationPolicy.State;
import com.auratrade.strategy.TradingStyle;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RecommendationPolicyTest {
  private static final Instant START = Instant.parse("2026-12-04T04:00:00Z");

  @Test
  void swingAndIntradayHaveDistinctInitialStates() {
    assertThat(RecommendationPolicy.initialState(TradingStyle.SWING, PUBLISHED)).isTrue();
    assertThat(RecommendationPolicy.initialState(TradingStyle.SWING, CANDIDATE)).isFalse();
    assertThat(RecommendationPolicy.initialState(TradingStyle.INTRADAY, CANDIDATE)).isTrue();
    assertThat(RecommendationPolicy.initialState(TradingStyle.INTRADAY, PUBLISHED)).isFalse();
  }

  @Test
  void unchangedAndSmallMovementsDoNotRevise() {
    var before = observation(PUBLISHED, 0, "100", 2, Set.of());
    assertThat(decide(TradingStyle.SWING, before, before)).isEqualTo(UNCHANGED);
    assertThat(
            decide(
                TradingStyle.SWING, before, observation(PUBLISHED, 60, "102.49", 3, Set.of())))
        .isEqualTo(UNCHANGED);
    assertThat(
            decide(
                TradingStyle.SWING, before, observation(PUBLISHED, 60, "102.50", 3, Set.of())))
        .isEqualTo(REVISE);
  }

  @Test
  void topFiveCrossingAndNewWarningAreMaterial() {
    var before = observation(PUBLISHED, 0, "100", 5, Set.of());
    assertThat(
            decide(TradingStyle.SWING, before, observation(PUBLISHED, 60, "100", 6, Set.of())))
        .isEqualTo(REVISE);
    assertThat(
            decide(
                TradingStyle.SWING,
                before,
                observation(PUBLISHED, 60, "100", 5, Set.of("PARTIAL_RUN"))))
        .isEqualTo(REVISE);
  }

  @Test
  void ordinaryIntradayChangesWaitButSafetyStateChangesDoNot() {
    var before = observation(CONFIRMED, 0, "100", 5, Set.of());
    assertThat(
            decide(
                TradingStyle.INTRADAY, before, observation(CONFIRMED, 299, "103", 5, Set.of())))
        .isEqualTo(THROTTLED);
    assertThat(
            decide(
                TradingStyle.INTRADAY, before, observation(CONFIRMED, 300, "103", 5, Set.of())))
        .isEqualTo(REVISE);
    assertThat(
            decide(TradingStyle.INTRADAY, before, observation(STALE, 1, "100", 5, Set.of())))
        .isEqualTo(REVISE);
  }

  @Test
  void terminalStatesNeverReopenAndOldObservationsCannotRevise() {
    for (State terminal : List.of(TRIGGERED, EXPIRED, INVALIDATED, WITHDRAWN, STALE)) {
      assertThat(
              decide(
                  TradingStyle.SWING,
                  observation(terminal, 0, "100", 1, Set.of()),
                  observation(PUBLISHED, 300, "103", 1, Set.of())))
          .isEqualTo(REJECTED);
    }
    assertThat(
            decide(
                TradingStyle.INTRADAY,
                observation(CONFIRMED, 300, "100", 1, Set.of()),
                observation(INVALIDATED, 299, "100", 1, Set.of())))
        .isEqualTo(REJECTED);
  }

  @Test
  void intradayMustConfirmBeforeTriggerAndCannotSwitchStyle() {
    var before = observation(CANDIDATE, 0, "100", 1, Set.of());
    assertThat(
            decide(TradingStyle.INTRADAY, before, observation(TRIGGERED, 1, "100", 1, Set.of())))
        .isEqualTo(REJECTED);
    assertThat(
            decide(TradingStyle.INTRADAY, before, observation(CONFIRMED, 1, "100", 1, Set.of())))
        .isEqualTo(REVISE);
    assertThat(
            decide(TradingStyle.INTRADAY, before, observation(PUBLISHED, 1, "100", 1, Set.of())))
        .isEqualTo(REJECTED);
  }

  private static RecommendationPolicy.Decision decide(
      TradingStyle style, Observation previous, Observation next) {
    return RecommendationPolicy.decide(
        style, previous, next, new BigDecimal("0.25"), 5, Duration.ofMinutes(5));
  }

  private static Observation observation(
      State state, long seconds, String trigger, int rank, Set<String> warnings) {
    return new Observation(
        state,
        START.plusSeconds(seconds),
        new BigDecimal(trigger),
        new BigDecimal("90"),
        List.of(new BigDecimal("110")),
        rank,
        warnings);
  }
}
