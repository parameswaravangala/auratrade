package com.auratrade.strategy;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The rules a style imposes on its strategies' descriptors (ADR 0086, Issue #157). Style-specific
 * behaviour lives here, in one place per style, instead of in {@code if (style == ...)} branches.
 * Later slices add what each style needs (lifecycle, freshness, expiry); slice 1 checks the
 * descriptor shape only.
 *
 * @param timeframes the bars a strategy of this style may evaluate
 * @param cadences when it may be evaluated
 * @param horizonUnits the units its holding period may be stated in
 * @param expiry how an untriggered recommendation of this style expires
 */
public record StylePolicy(
    TradingStyle style,
    Set<Timeframe> timeframes,
    Set<Cadence> cadences,
    Set<HoldingHorizon.Unit> horizonUnits,
    Expiry expiry) {

  /** How a recommendation that never triggered ends. */
  public enum Expiry {
    /** At the end of the session it was made in, at the latest. */
    SAME_SESSION,
    /** After its plan's entry window (sessions), or when a later run withdraws it. */
    ENTRY_WINDOW
  }

  public StylePolicy {
    Objects.requireNonNull(style, "style");
    Objects.requireNonNull(expiry, "expiry");
    timeframes = Set.copyOf(timeframes);
    cadences = Set.copyOf(cadences);
    horizonUnits = Set.copyOf(horizonUnits);
    if (timeframes.isEmpty() || cadences.isEmpty() || horizonUnits.isEmpty()) {
      throw new IllegalArgumentException(style + ": a style policy must allow something");
    }
  }

  /** Swing: daily bars, run after end of day, held for sessions. */
  public static StylePolicy swing() {
    return new StylePolicy(
        TradingStyle.SWING,
        Set.of(Timeframe.DAY),
        Set.of(Cadence.EOD),
        Set.of(HoldingHorizon.Unit.SESSIONS),
        Expiry.ENTRY_WINDOW);
  }

  /** Intraday: one-minute bars, run on each completed candle, held for minutes. */
  public static StylePolicy intraday() {
    return new StylePolicy(
        TradingStyle.INTRADAY,
        Set.of(Timeframe.MINUTE_1),
        Set.of(Cadence.ON_CANDLE_CLOSE),
        Set.of(HoldingHorizon.Unit.MINUTES),
        Expiry.SAME_SESSION);
  }

  /** What is wrong with {@code d} under this policy; empty when it conforms. */
  public List<String> violations(StrategyDescriptor d) {
    List<String> out = new ArrayList<>();
    if (d.style() != style) {
      out.add("style " + d.style() + " is not " + style);
    }
    if (!timeframes.contains(d.timeframe())) {
      out.add(
          style + " does not allow timeframe " + d.timeframe() + " (allowed " + timeframes + ")");
    }
    if (!cadences.contains(d.cadence())) {
      out.add(style + " does not allow cadence " + d.cadence() + " (allowed " + cadences + ")");
    }
    if (!horizonUnits.contains(d.horizon().unit())) {
      out.add(
          style
              + " does not allow a horizon in "
              + d.horizon().unit()
              + " (allowed "
              + horizonUnits
              + ")");
    }
    return out;
  }
}
