package com.auratrade.intelligence;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * Provider-neutral observation envelope. This validates structure, not the truth of provider
 * assertions. Only an independently validated adapter may supply observations for assessment.
 */
record RecommendationObservation(
    long instrumentId,
    String provider,
    String providerInstrumentKey,
    String sourceEventKey,
    SwingMarketObservationPolicy.Kind kind,
    Instant observedAt,
    Instant receivedAt,
    BigDecimal price,
    boolean exchangeTimestampVerified,
    boolean coverageComplete) {

  RecommendationObservation {
    if (instrumentId <= 0) {
      throw new IllegalArgumentException("invalid instrument identity");
    }
    requireText(provider);
    requireText(providerInstrumentKey);
    requireText(sourceEventKey);
    Objects.requireNonNull(kind);
    Objects.requireNonNull(observedAt);
    Objects.requireNonNull(receivedAt);
    Objects.requireNonNull(price);
    if (observedAt.isAfter(receivedAt) || price.signum() <= 0) {
      throw new IllegalArgumentException("invalid observation time or price");
    }
  }

  boolean eligibleForAssessment(long expectedInstrument, String expectedProvider, Instant now) {
    return instrumentId == expectedInstrument
        && provider.equals(expectedProvider)
        && !receivedAt.isAfter(now)
        && exchangeTimestampVerified
        && coverageComplete;
  }

  SwingMarketObservationPolicy.Observation observation() {
    return new SwingMarketObservationPolicy.Observation(
        kind, observedAt, price, exchangeTimestampVerified);
  }

  private static void requireText(String value) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException("missing source identity");
    }
  }
}
