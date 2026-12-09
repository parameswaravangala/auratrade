package com.auratrade.marketdata;

/** In-memory candle update. Consumers must not perform blocking I/O on the publishing thread. */
public record LiveCandleUpdate(
    long instrumentId,
    Interval interval,
    Candle candle,
    boolean completed,
    boolean volumeComplete,
    Origin origin) {
  public enum Origin {
    LIVE,
    REPLAY
  }

  public LiveCandleUpdate(
      long instrumentId,
      Interval interval,
      Candle candle,
      boolean completed,
      boolean volumeComplete) {
    this(instrumentId, interval, candle, completed, volumeComplete, Origin.LIVE);
  }

  public LiveCandleUpdate {
    java.util.Objects.requireNonNull(origin, "origin");
  }
}
