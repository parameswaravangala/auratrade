package com.auratrade.strategy;

import com.auratrade.marketdata.TradingCalendar;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * Descriptors for the intraday detectors that slice I1 moves behind {@code IntradayStrategy} (ADR
 * 0059, ADR 0086, Issue #157 decision B). Defined now so the contract is fixed; nothing registers
 * them as strategies until I1.
 *
 * <p>Two strategies, not three: {@code FAILED_BREAKOUT} fires only after an opening-range breakout
 * was active (close back below the range high and the observed VWAP), so it is the invalidation of
 * the opening-range breakout, not a long setup of its own. I1's replay parity still checks all
 * three event types of {@code marketdata.IntradaySignalEngine}.
 */
public final class IntradayDescriptors {

  /**
   * A strategy that is described but not yet implemented as one.
   *
   * @param note what the descriptor covers and what is still open
   */
  public record Planned(String id, String version, StrategyDescriptor descriptor, String note) {
    public Planned {
      Objects.requireNonNull(id, "id");
      Objects.requireNonNull(version, "version");
      Objects.requireNonNull(descriptor, "descriptor");
      Objects.requireNonNull(note, "note");
    }

    public String ref() {
      return id + "@" + version;
    }
  }

  /**
   * The longest possible intraday hold: the regular session in {@link TradingCalendar}. The forced
   * square-off time is earlier and not verified yet (ADR 0084); it is set before any intraday paper
   * account exists.
   */
  static final int SESSION_MINUTES =
      (int)
          Duration.between(TradingCalendar.SESSION_OPEN, TradingCalendar.SESSION_CLOSE).toMinutes();

  private static final RegimePolicy NO_REGIME =
      new RegimePolicy.Internal("none: the ADR 0059 detectors do not use a market regime");

  public static final Planned OPENING_RANGE_BREAKOUT =
      new Planned(
          "opening-range-breakout",
          "1.0.0",
          new StrategyDescriptor(
              TradingStyle.INTRADAY,
              Timeframe.MINUTE_1,
              Cadence.ON_CANDLE_CLOSE,
              UniverseScope.NIFTY500,
              Direction.LONG,
              HoldingHorizon.minutes(1, SESSION_MINUTES),
              NO_REGIME),
          "ADR 0059 OPENING_RANGE_BREAKOUT; FAILED_BREAKOUT is its invalidation");

  public static final Planned VWAP_RECLAIM =
      new Planned(
          "vwap-reclaim",
          "1.0.0",
          new StrategyDescriptor(
              TradingStyle.INTRADAY,
              Timeframe.MINUTE_1,
              Cadence.ON_CANDLE_CLOSE,
              UniverseScope.NIFTY500,
              Direction.LONG,
              HoldingHorizon.minutes(1, SESSION_MINUTES),
              NO_REGIME),
          "ADR 0059 VWAP_RECLAIM; the observed VWAP is approximate (ADR 0059, 0066)");

  private IntradayDescriptors() {}

  public static List<Planned> all() {
    return List.of(OPENING_RANGE_BREAKOUT, VWAP_RECLAIM);
  }
}
