package com.auratrade.marketdata;

/** In-memory candle update. Consumers must not perform blocking I/O on the publishing thread. */
public record LiveCandleUpdate(
    long instrumentId,
    Interval interval,
    Candle candle,
    boolean completed,
    boolean volumeComplete) {}
