package com.auratrade.regime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.marketdata.CalendarNotCoveredException;
import com.auratrade.marketdata.TradingCalendar;
import java.time.LocalDate;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RegimeLookbackTest {
  private final TradingCalendar calendar =
      new TradingCalendar(Set.of(), Set.of(), Set.of(2018, 2019));

  @Test
  void early2019CanUseHistoryStartingIn2018WithoutRequesting2017() {
    var window =
        RegimeLookback.coveredWindow(calendar, LocalDate.of(2019, 1, 1), 1000);
    assertThat(window.start()).isEqualTo(LocalDate.of(2018, 1, 1));
    assertThat(window.missingYear()).isEqualTo(2017);
    assertThat(window.requiredMissingYear(LocalDate.of(2018, 1, 1))).isNull();
    assertThat(window.startFor(LocalDate.of(2018, 2, 1))).isEqualTo(LocalDate.of(2018, 2, 1));
  }

  @Test
  void olderStoredHistoryCannotBeSilentlyDiscarded() {
    var window =
        RegimeLookback.coveredWindow(calendar, LocalDate.of(2019, 1, 1), 1000);
    assertThat(window.requiredMissingYear(LocalDate.of(2017, 12, 29))).isEqualTo(2017);
  }

  @Test
  void shorterMethodologyIsIndependentOfLongerMethodology() {
    var window =
        RegimeLookback.coveredWindow(calendar, LocalDate.of(2019, 1, 1), 200);
    assertThat(window.missingYear()).isNull();
    assertThat(window.requiredMissingYear(LocalDate.of(2017, 12, 29))).isNull();
  }

  @Test
  void uncoveredTargetSessionStillFailsClosed() {
    assertThatThrownBy(
            () -> RegimeLookback.coveredWindow(calendar, LocalDate.of(2017, 12, 29), 200))
        .isInstanceOf(CalendarNotCoveredException.class);
  }

  @Test
  void noHistoryAndFutureFirstBarRemainUnevaluableByTheMethodology() {
    var window =
        RegimeLookback.coveredWindow(calendar, LocalDate.of(2019, 1, 1), 1000);
    assertThat(window.requiredMissingYear(null)).isNull();
    assertThat(window.startFor(null)).isEqualTo(window.start());
    assertThat(window.startFor(LocalDate.of(2019, 2, 1))).isEqualTo(LocalDate.of(2019, 2, 1));
  }
}
