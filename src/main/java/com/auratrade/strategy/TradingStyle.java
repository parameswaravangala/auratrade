package com.auratrade.strategy;

/**
 * How long a strategy expects to hold and how it is run (ADR 0086, Issue #157). A classification
 * only: it carries no entry or exit logic. Every value may appear in a descriptor, but a strategy
 * is accepted only when its style has a registered {@link StylePolicy} (see {@link StylePolicies}).
 * Today SWING and INTRADAY have one; POSITIONAL and LONG_TERM are names for later work, not
 * supported styles.
 */
public enum TradingStyle {
  /** Same-session opportunities, closed by the end of the session. */
  INTRADAY,
  /** Multi-session opportunities on daily bars. */
  SWING,
  /** Multi-week to multi-month holds. Not supported yet: no style policy is registered. */
  POSITIONAL,
  /** Investment-horizon holds. Not supported yet: no style policy is registered. */
  LONG_TERM
}
