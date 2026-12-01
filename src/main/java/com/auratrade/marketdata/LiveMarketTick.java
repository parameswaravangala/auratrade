package com.auratrade.marketdata;

import java.time.Instant;

/** Normalized trade observation for the intraday hot path. */
public record LiveMarketTick(
    long instrumentId,
    String providerKey,
    Instant eventTime,
    Instant providerTime,
    Instant receivedAt,
    double lastPrice,
    Long cumulativeVolume) {

  public LiveMarketTick {
    if (instrumentId <= 0) throw new IllegalArgumentException("instrumentId must be positive");
    if (providerKey == null || providerKey.isBlank())
      throw new IllegalArgumentException("providerKey is required");
    if (eventTime == null || receivedAt == null)
      throw new IllegalArgumentException("timestamps are required");
    if (!Double.isFinite(lastPrice) || lastPrice <= 0)
      throw new IllegalArgumentException("lastPrice must be positive");
    if (cumulativeVolume != null && cumulativeVolume < 0)
      throw new IllegalArgumentException("cumulativeVolume cannot be negative");
  }
}
