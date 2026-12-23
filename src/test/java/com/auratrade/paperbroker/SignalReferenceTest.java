package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.screener.Screen;
import com.auratrade.screener.ScreenerService;
import com.auratrade.selection.DiscoveryRankingRepository;
import java.lang.reflect.Constructor;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The read-only signal reference (OM-27 Friday references), with the rules it must keep. */
class SignalReferenceTest {

  private static final LocalDate FRIDAY = LocalDate.parse("2026-12-18");
  private static final LocalDate MONDAY = LocalDate.parse("2026-12-21");
  private static final String SOURCE = "UPSTOX";

  private final ScreenerService screener = mock(ScreenerService.class);
  private final DiscoveryRankingRepository rankings = mock(DiscoveryRankingRepository.class);
  private final TradingCalendar calendar = mock(TradingCalendar.class);
  private final SignalReference reference =
      new SignalReference(screener, rankings, calendar, SOURCE);

  SignalReferenceTest() {
    when(calendar.covers(anyInt())).thenReturn(true);
    when(calendar.isTradingDay(FRIDAY)).thenReturn(true);
    when(calendar.nextTradingDay(FRIDAY)).thenReturn(MONDAY);
    Screen screen = mock(Screen.class);
    when(screen.name()).thenReturn("relative-strength-leaders");
    when(screener.definitions()).thenReturn(List.of(screen));
  }

  @Test
  void aValidatedSignalNamesTheNextTradingSessionAndIsNotProcessed() {
    when(rankings.run(FRIDAY, SOURCE))
        .thenReturn(Optional.of(mock(DiscoveryRankingRepository.StoredRun.class)));
    when(screener.run(eq("relative-strength-leaders"), any(), anyInt()))
        .thenReturn(
            new ScreenerService.Result(
                "relative-strength-leaders",
                "description",
                FRIDAY,
                SOURCE,
                100,
                1,
                Map.of(),
                List.of(new Screen.Hit("ACME", "Acme", BigDecimal.ONE, Map.of(), "reason"))));
    when(rankings.countQualified(eq(FRIDAY), eq(SOURCE), any())).thenReturn(0);

    var result = reference.of("relative-strength-leaders", FRIDAY);

    assertThat(result.signalSession()).isEqualTo(FRIDAY);
    assertThat(result.executionSession()).isEqualTo(MONDAY);
    assertThat(result.screenShortlist()).containsExactly("ACME");
    assertThat(result.processed())
        .as("the signal session is never reported as processed")
        .isFalse();
    assertThat(result.note()).contains("not processed").contains("no account or watermark");
  }

  @Test
  void anUnvalidatedSignalIsRefused() {
    when(rankings.run(FRIDAY, SOURCE)).thenReturn(Optional.empty());
    assertThatThrownBy(() -> reference.of("relative-strength-leaders", FRIDAY))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("not validated");
  }

  @Test
  void aNonTradingDayIsRefused() {
    LocalDate sunday = LocalDate.parse("2026-12-20");
    when(calendar.isTradingDay(sunday)).thenReturn(false);
    assertThatThrownBy(() -> reference.of("relative-strength-leaders", sunday))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("not a trading session");
  }

  @Test
  void anUncoveredYearIsRefused() {
    when(calendar.covers(2027)).thenReturn(false);
    assertThatThrownBy(
            () -> reference.of("relative-strength-leaders", LocalDate.parse("2027-01-04")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("does not cover 2027");
  }

  @Test
  void anUnknownScreenIsRefused() {
    assertThatThrownBy(() -> reference.of("no-such-screen", FRIDAY))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("unknown screen");
  }

  /**
   * The reference cannot write: it is built from the screener, the ranking, the calendar and the
   * source name only. No paper repository, JDBC client or transaction manager is available to it.
   */
  @Test
  void theReferenceHasNoAccessToThePaperRepositoryOrAnyDatabaseWriter() {
    for (Constructor<?> c : SignalReference.class.getDeclaredConstructors()) {
      for (Class<?> p : c.getParameterTypes()) {
        assertThat(p.getName())
            .doesNotContain("PaperRepository")
            .doesNotContain("JdbcClient")
            .doesNotContain("TransactionTemplate")
            .doesNotContain("PaperTradingService");
      }
    }
  }
}
