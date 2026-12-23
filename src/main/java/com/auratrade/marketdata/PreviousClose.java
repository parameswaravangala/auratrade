package com.auratrade.marketdata;

/**
 * The previous session's close as the live feed states it with each quote, adjusted for actions.
 */
public record PreviousClose(long instrumentId, double close) {

  public PreviousClose {
    if (instrumentId <= 0 || !Double.isFinite(close) || close <= 0) {
      throw new IllegalArgumentException("a previous close needs an instrument and a price");
    }
  }
}
