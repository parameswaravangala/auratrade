package com.auratrade.strategy;

/** The shares a strategy scans by default. An account or configuration may narrow it later. */
public enum UniverseScope {
  /** Every active company share (EQ series) that passes the screener's guards. */
  ALL_EQ,
  /** NIFTY 500 members in the latest stored constituent snapshot. */
  NIFTY500
}
