package com.auratrade.strategy;

/** When a strategy is evaluated. */
public enum Cadence {
  /** On every completed candle of its timeframe, during the session. */
  ON_CANDLE_CLOSE,
  /** Once per session, after the end-of-day data for that session is complete. */
  EOD
}
