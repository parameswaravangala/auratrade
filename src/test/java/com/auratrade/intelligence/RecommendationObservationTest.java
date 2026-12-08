package com.auratrade.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class RecommendationObservationTest {
  private static final Instant MARKET = Instant.parse("2026-01-06T04:00:00Z");
  private static final Instant RECEIVED = MARKET.plusSeconds(1);

  @Test
  void matchesInstrumentAndProviderAndRejectsFutureReceipt() {
    var observation = observation(true, true);
    assertThat(observation.eligibleForAssessment(7, "upstox", RECEIVED)).isTrue();
    assertThat(observation.eligibleForAssessment(8, "upstox", RECEIVED)).isFalse();
    assertThat(observation.eligibleForAssessment(7, "other", RECEIVED)).isFalse();
    assertThat(observation.eligibleForAssessment(7, "upstox", MARKET)).isFalse();
  }

  @Test
  void unverifiedOrIncompleteObservationsAreNotEligible() {
    assertThat(observation(false, true).eligibleForAssessment(7, "upstox", RECEIVED))
        .isFalse();
    assertThat(observation(true, false).eligibleForAssessment(7, "upstox", RECEIVED))
        .isFalse();
  }

  @Test
  void preservesMarketTimeAndPriceWhenConvertedToPolicyInput() {
    var source = observation(true, true);
    var input = source.observation();
    assertThat(input.kind()).isEqualTo(SwingMarketObservationPolicy.Kind.TRADE);
    assertThat(input.time()).isEqualTo(MARKET);
    assertThat(input.price()).isEqualByComparingTo("101.25");
    assertThat(input.verified()).isTrue();
  }

  @Test
  void rejectsReceiptBeforeMarketTime() {
    assertThatThrownBy(() ->
            new RecommendationObservation(
                7,
                "upstox",
                "key",
                "event",
                SwingMarketObservationPolicy.Kind.TRADE,
                RECEIVED,
                MARKET,
                BigDecimal.ONE,
                true,
                true))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static RecommendationObservation observation(boolean verified, boolean coverage) {
    return new RecommendationObservation(
        7,
        "upstox",
        "key",
        "event",
        SwingMarketObservationPolicy.Kind.TRADE,
        MARKET,
        RECEIVED,
        new BigDecimal("101.25"),
        verified,
        coverage);
  }
}
