package com.auratrade.marketdata;

import java.time.Instant;

/** Historical completed observation, released only when its market window closes. */
public record HistoricalCandleObserved(
    LiveCandleUpdate update, String source, Instant marketTime) {
  public HistoricalCandleObserved {
    if (update.origin() != LiveCandleUpdate.Origin.REPLAY
        || !update.completed()
        || update.interval() != Interval.MINUTE_1
        || !marketTime.equals(update.candle().ts().plusSeconds(60))
        || source == null
        || source.isBlank()) {
      throw new IllegalArgumentException("Invalid historical observation");
    }
  }
}
