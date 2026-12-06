package com.auratrade.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.marketdata.CalendarNotCoveredException;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.TradingCalendar;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DailyInputWindowTest {
  private static final LocalDate MONDAY = LocalDate.of(2026, 1, 5);

  @Test
  void expectedSessionsRespectHolidaysAndExplicitSpecialSessions() {
    TradingCalendar calendar =
        new TradingCalendar(
            Set.of(LocalDate.of(2026, 1, 2)), Set.of(LocalDate.of(2026, 1, 3)), Set.of(2026));

    assertThat(DailyInputWindow.expectedSessions(calendar, MONDAY, 3))
        .containsExactly(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 3), MONDAY);
  }

  @Test
  void missingExpectedDatesAreReportedExactlyAndNeverFilled() {
    List<LocalDate> expected = List.of(MONDAY.minusDays(2), MONDAY.minusDays(1), MONDAY);
    List<Candle> present = List.of(candle(expected.getFirst()), candle(expected.getLast()));

    assertThat(DailyInputWindow.missing(expected, present)).containsExactly(expected.get(1));
  }

  @Test
  void uncoveredCalendarYearFailsClosed() {
    TradingCalendar calendar = new TradingCalendar(Set.of(), Set.of(), Set.of(2026));

    assertThatThrownBy(
            () -> DailyInputWindow.expectedSessions(calendar, LocalDate.of(2027, 1, 4), 1))
        .isInstanceOf(CalendarNotCoveredException.class);
  }

  private static Candle candle(LocalDate date) {
    return Candle.daily(date, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, 1);
  }
}
