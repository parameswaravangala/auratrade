package com.auratrade.regime;

import com.auratrade.marketdata.CalendarNotCoveredException;
import com.auratrade.marketdata.TradingCalendar;
import java.time.LocalDate;

/** Bounds historical reads to verified contiguous calendar coverage, without guessing holidays. */
final class RegimeLookback {
  private RegimeLookback() {}

  record Window(LocalDate start, Integer missingYear) {
    LocalDate startFor(LocalDate firstStoredDate) {
      return firstStoredDate != null && firstStoredDate.isAfter(start) ? firstStoredDate : start;
    }

    /** A short window is legitimate only when stored history starts inside the covered range. */
    Integer requiredMissingYear(LocalDate firstStoredDate) {
      return firstStoredDate != null && firstStoredDate.isBefore(start) ? missingYear : null;
    }
  }

  static Window coveredWindow(TradingCalendar calendar, LocalDate session, int maxBars) {
    // A missing calendar for the target session itself is still a hard error.
    if (!calendar.isTradingDay(session))
      throw new IllegalArgumentException("not a trading session: " + session);
    LocalDate start = session;
    for (int i = 1; i < maxBars; i++) {
      try {
        start = calendar.previousTradingDay(start);
      } catch (CalendarNotCoveredException e) {
        return new Window(start, e.year());
      }
    }
    return new Window(start, null);
  }
}
