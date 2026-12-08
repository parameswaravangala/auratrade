package com.auratrade.intelligence;

import com.auratrade.marketdata.Candle;
import java.math.BigDecimal;
import java.util.Optional;

/** Explicit OHLC research model; never asserts tick order or an executable fill. */
final class ReplayBarOutcomePolicy {
  record Decision(String outcome, BigDecimal price) {}

  static Optional<Decision> entry(Candle bar, BigDecimal entry, BigDecimal cap) {
    if (bar.volume() <= 0 || bar.close().compareTo(entry) < 0 || bar.close().compareTo(cap) > 0) {
      return Optional.empty();
    }
    return Optional.of(new Decision("ENTRY_CLOSE", bar.close()));
  }

  static Optional<Decision> exit(
      Candle bar, BigDecimal stop, BigDecimal target, boolean sessionEnd) {
    if (bar.volume() <= 0) return Optional.empty();
    if (bar.open().compareTo(stop) <= 0) {
      return Optional.of(new Decision("STOP_GAP", bar.open()));
    }
    if (bar.open().compareTo(target) >= 0) {
      return Optional.of(new Decision("TARGET", target));
    }
    boolean hitStop = bar.low().compareTo(stop) <= 0;
    boolean hitTarget = bar.high().compareTo(target) >= 0;
    if (hitStop && hitTarget) return Optional.of(new Decision("AMBIGUOUS", null));
    if (hitStop) return Optional.of(new Decision("STOP", stop));
    if (hitTarget) return Optional.of(new Decision("TARGET", target));
    return sessionEnd
        ? Optional.of(new Decision("SESSION_CLOSE", bar.close()))
        : Optional.empty();
  }

  private ReplayBarOutcomePolicy() {}
}
