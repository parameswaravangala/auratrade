package com.auratrade.marketdata;

import java.time.Instant;

/**
 * Research-only intraday candidate. Scores are deterministic rule scores, not probabilities or
 * expected returns. A downstream approval/risk workflow must qualify any candidate before paper
 * trading; this event cannot trigger a broker order.
 */
public record IntradaySignal(
    long instrumentId,
    Type type,
    Instant candleTime,
    double close,
    double observedVwap,
    double referencePrice,
    double relativeVolume,
    int score,
    String rationale) {

  public IntradaySignal {
    if (instrumentId <= 0) throw new IllegalArgumentException("instrumentId must be positive");
    if (type == null || candleTime == null) {
      throw new IllegalArgumentException("signal identity required");
    }
    if (!Double.isFinite(close) || close <= 0) {
      throw new IllegalArgumentException("close must be positive");
    }
    if (!Double.isFinite(observedVwap) || observedVwap < 0) {
      throw new IllegalArgumentException("invalid observed VWAP");
    }
    if (!Double.isFinite(referencePrice) || referencePrice < 0) {
      throw new IllegalArgumentException("invalid reference price");
    }
    if (!Double.isFinite(relativeVolume) || relativeVolume < 0) {
      throw new IllegalArgumentException("invalid relative volume");
    }
    if (score < 0 || score > 100) {
      throw new IllegalArgumentException("score must be between 0 and 100");
    }
    if (rationale == null || rationale.isBlank()) {
      throw new IllegalArgumentException("rationale is required");
    }
  }

  public enum Type {
    OPENING_RANGE_BREAKOUT,
    VWAP_RECLAIM,
    FAILED_BREAKOUT
  }
}
