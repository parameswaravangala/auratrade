package com.auratrade.regime;

import com.auratrade.marketdata.Interval;

/** Immutable declaration of the market data a methodology reads. */
public record RegimeInputs(String indexSymbol, Interval interval, int minBars, int maxBars) {
  public RegimeInputs {
    if (indexSymbol == null || indexSymbol.isBlank())
      throw new IllegalArgumentException("index symbol is required");
    if (interval == null) throw new IllegalArgumentException("interval is required");
    if (minBars < 1 || maxBars < minBars) throw new IllegalArgumentException("invalid bar window");
  }
}
