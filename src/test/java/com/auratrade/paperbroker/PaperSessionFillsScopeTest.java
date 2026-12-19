package com.auratrade.paperbroker;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.SessionBarProvider;
import com.auratrade.marketdata.TradingCalendar;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * OM-27: the fill worker's window is checked at instant precision before any provider call. The
 * window ends at 15:30 IST on the last day, so a run at 21:30 IST that same day must not reach the
 * provider or any order.
 */
class PaperSessionFillsScopeTest {

  private static final LocalDate LAST_DAY = LocalDate.of(2026, 1, 12);

  /** A provider that is both a market-data provider and a session-bar provider. */
  interface SnapshotProvider extends MarketDataProvider, SessionBarProvider {}

  private static final PaperTestScope SCOPE =
      PaperTestScope.of(
          true,
          5L,
          "2026-01-10",
          "2026-01-12",
          "2026-01-10T09:15:00+05:30",
          "2026-01-12T15:30:00+05:30");

  private final SnapshotProvider provider = mock(SnapshotProvider.class);
  private final TradingCalendar calendar = mock(TradingCalendar.class);
  private final PaperRepository orders = mock(PaperRepository.class);
  private final PaperTradingService paper = mock(PaperTradingService.class);

  private PaperSessionFills worker(Instant now) {
    when(calendar.covers(anyInt())).thenReturn(true);
    when(calendar.isWithinSession(now)).thenReturn(true);
    when(paper.paperTestEligible(5L)).thenReturn(true);
    return new PaperSessionFills(
        orders, paper, provider, calendar, Clock.fixed(now, ZoneOffset.UTC), SCOPE);
  }

  @Test
  void aRunAfterTheHoursOfTheLastDayMakesNoProviderCallAndTouchesNoOrder() {
    // 21:30 IST on the window's last day: the date is inside the window, the instant is not.
    Instant now = Instant.parse("2026-01-12T16:00:00Z");

    worker(now).fillApproved();

    verifyNoInteractions(provider);
    verifyNoInteractions(orders);
  }

  @Test
  void theLastInstantOfTheWindowStillRunsTheWorker() {
    // 15:30:00 IST, the inclusive end of the window.
    Instant now = Instant.parse("2026-01-12T10:00:00Z");

    worker(now).fillApproved();

    verify(orders).sessionOrders(eq(LAST_DAY), any());
  }

  private static final LocalDate SESSION = LocalDate.of(2026, 1, 11);
  // 09:30 IST on the session date: inside the window, not its last day.
  private static final Instant MORNING = Instant.parse("2026-01-11T04:00:00Z");

  private static PaperRepository.SessionOrder buy(long id, String providerKey) {
    return new PaperRepository.SessionOrder(
        id, id, providerKey, true, null, MORNING, 0, false, null, 5L, "owner");
  }

  private static Candle bar(LocalDate day) {
    return Candle.daily(
        day,
        new BigDecimal("100"),
        new BigDecimal("101"),
        new BigDecimal("99"),
        new BigDecimal("100"),
        1_000);
  }

  @Test
  void aRevokeDuringTheFirstFetchDiscardsItsReplyAndStartsNoFill() {
    // The marker is revoked while the first provider call is in flight. The reply must be
    // discarded:
    // no second call, no opening stored, no fill.
    AtomicBoolean revoked = new AtomicBoolean(false);
    PaperSessionFills worker = worker(MORNING);
    when(paper.paperTestEligible(5L)).thenAnswer(call -> !revoked.get());
    when(orders.sessionOrders(eq(SESSION), any())).thenReturn(List.of(buy(1, "A"), buy(2, "B")));
    when(provider.maxKeysPerCall()).thenReturn(1);
    when(provider.latestSessionBars(any()))
        .thenAnswer(call -> {
          revoked.set(true);
          return Map.of("A", bar(SESSION));
        });

    worker.fillApproved();

    verify(provider, times(1)).latestSessionBars(any());
    verify(paper, never()).fillDuringSession(anyLong(), any(), any(), any(), any());
  }

  @Test
  void aRevokeBetweenBatchesStopsTheNextCallAndTheNextFill() {
    // Eligibility answers true for the run's start, the first batch's check before and after its
    // call, and the first fill's check would be the fourth call onward. Batch two's check is
    // refused.
    AtomicInteger checks = new AtomicInteger();
    PaperSessionFills worker = worker(MORNING);
    when(paper.paperTestEligible(5L)).thenAnswer(call -> checks.incrementAndGet() <= 3);
    when(orders.sessionOrders(eq(SESSION), any())).thenReturn(List.of(buy(1, "A"), buy(2, "B")));
    when(provider.maxKeysPerCall()).thenReturn(1);
    when(provider.latestSessionBars(any())).thenReturn(Map.of("A", bar(SESSION)));

    worker.fillApproved();

    verify(provider, times(1)).latestSessionBars(any());
    verify(paper, never()).fillDuringSession(anyLong(), any(), any(), any(), any());
  }
}
