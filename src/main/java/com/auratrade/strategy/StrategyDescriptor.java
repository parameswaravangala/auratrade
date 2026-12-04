package com.auratrade.strategy;

import java.util.Objects;

/**
 * What kind of strategy this is (ADR 0086, Issue #157 slice 1): its style, the bars it reads, when
 * it runs, the shares it scans by default, its direction, its intended holding period and how it
 * uses the market regime. Pure data. The data a strategy reads is declared by {@link
 * Strategy#requires()}, not repeated here, so there is one source.
 *
 * <p>A descriptor belongs to a strategy version: changing any field of an existing {@code
 * id@version} is not allowed (a golden test enforces it); a change needs a new version.
 */
public record StrategyDescriptor(
    TradingStyle style,
    Timeframe timeframe,
    Cadence cadence,
    UniverseScope defaultUniverse,
    Direction direction,
    HoldingHorizon horizon,
    RegimePolicy regimePolicy) {

  public StrategyDescriptor {
    Objects.requireNonNull(style, "style");
    Objects.requireNonNull(timeframe, "timeframe");
    Objects.requireNonNull(cadence, "cadence");
    Objects.requireNonNull(defaultUniverse, "defaultUniverse");
    Objects.requireNonNull(direction, "direction");
    Objects.requireNonNull(horizon, "horizon");
    Objects.requireNonNull(regimePolicy, "regimePolicy");
  }

  /** A long swing strategy on daily bars, run after end of day. */
  public static StrategyDescriptor swingDaily(
      UniverseScope universe, HoldingHorizon horizon, RegimePolicy regimePolicy) {
    return new StrategyDescriptor(
        TradingStyle.SWING,
        Timeframe.DAY,
        Cadence.EOD,
        universe,
        Direction.LONG,
        horizon,
        regimePolicy);
  }
}
