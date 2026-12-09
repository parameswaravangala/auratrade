package com.auratrade.marketdata;

import com.auratrade.platform.time.MarketZones;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

/** Completed-minute evidence for a regular, verified trading session. */
record IntradayRecoveryWindow(LocalDate session, Instant from, Instant until) {
  static Optional<IntradayRecoveryWindow> at(TradingCalendar calendar, Instant now) {
    LocalDate date = now.atZone(MarketZones.IST).toLocalDate();
    // Do not assume regular hours for a special session or an uncovered year.
    if (!calendar.covers(date.getYear())
        || !calendar.isTradingDay(date)
        || calendar.isSpecialSession(date)) {
      return Optional.empty();
    }
    Instant open = date.atTime(TradingCalendar.SESSION_OPEN).atZone(MarketZones.IST).toInstant();
    Instant close = date.atTime(TradingCalendar.SESSION_CLOSE).atZone(MarketZones.IST).toInstant();
    Instant minute = now.truncatedTo(ChronoUnit.MINUTES);
    Instant until = minute.isBefore(close) ? minute : close;
    return until.isAfter(open)
        ? Optional.of(new IntradayRecoveryWindow(date, open, until))
        : Optional.empty();
  }

  boolean contains(Instant timestamp) {
    return !timestamp.isBefore(from)
        && timestamp.isBefore(until)
        && timestamp.equals(timestamp.truncatedTo(ChronoUnit.MINUTES));
  }

  /** Empty/sparse responses are unresolved, not evidence of no trades. Never synthesize bars. */
  boolean complete(List<Candle> ordered) {
    Instant expected = from;
    for (Candle candle : ordered) {
      if (!expected.equals(candle.ts())) return false;
      expected = expected.plus(1, ChronoUnit.MINUTES);
    }
    return expected.equals(until);
  }
}
