package com.auratrade.intelligence;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.TradingCalendar;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Exact expected NSE sessions for a daily methodology window; no gap filling or tolerance. */
final class DailyInputWindow {
  private DailyInputWindow() {}

  static List<LocalDate> expectedSessions(TradingCalendar calendar, LocalDate asOf, int count) {
    if (count < 1) throw new IllegalArgumentException("session count must be positive");
    List<LocalDate> dates = new ArrayList<>(count);
    for (LocalDate cursor = asOf; dates.size() < count; cursor = cursor.minusDays(1)) {
      if (calendar.isTradingDay(cursor)) dates.add(cursor);
    }
    Collections.reverse(dates);
    return List.copyOf(dates);
  }

  /**
   * Whether a share lacks the missing days only because it was not on NSE yet: every one of them is
   * before its listing. An unknown listing date, or a price older than the listing, means no.
   */
  static boolean listedTooLate(LocalDate listedOn, List<LocalDate> missing, List<Candle> candles) {
    return listedOn != null
        && !missing.isEmpty()
        && missing.stream().allMatch(day -> day.isBefore(listedOn))
        && candles.stream().noneMatch(c -> c.tradingDate().isBefore(listedOn));
  }

  static List<LocalDate> missing(List<LocalDate> expected, List<Candle> candles) {
    var present =
        candles.stream().map(Candle::tradingDate).collect(java.util.stream.Collectors.toSet());
    return expected.stream().filter(date -> !present.contains(date)).toList();
  }
}
