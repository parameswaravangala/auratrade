package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.auratrade.marketdata.EodCandleJob;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.paperbroker.PaperTradingService.SessionResult;
import com.auratrade.platform.autonomy.AutonomySwitches;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.ScheduledJob.JobWindow;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Job-level tests for the paper-test scope (OM-27): plan() and execute() with the scope on and off.
 * Every collaborator is a mock, so no database, provider or scheduler is touched.
 */
class PaperTradingJobScopeTest {

  private static final LocalDate LATEST_EOD = LocalDate.of(2026, 1, 20);

  private final PaperTradingService paper = mock(PaperTradingService.class);
  private final TradingCalendar calendar = mock(TradingCalendar.class);
  private final JobRunRepository runs = mock(JobRunRepository.class);
  private final AutonomySwitches autonomy = mock(AutonomySwitches.class);

  private PaperTradingJob job(PaperTestScope scope) {
    when(runs.lastCompletedWindowEnd(EodCandleJob.NAME)).thenReturn(Optional.of(LATEST_EOD));
    // Null-safe: re-stubbing a mock on a second job() call invokes the answer with null arguments.
    when(calendar.nextTradingDay(org.mockito.ArgumentMatchers.any()))
        .thenAnswer(i -> {
          LocalDate d = i.getArgument(0);
          return d == null ? null : d.plusDays(1);
        });
    when(calendar.tradingDaysBetween(
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
        .thenAnswer(i -> {
          LocalDate from = i.getArgument(0);
          LocalDate to = i.getArgument(1);
          return from == null || to == null ? List.of() : daysBetween(from, to);
        });
    return new PaperTradingJob(paper, calendar, runs, autonomy, scope);
  }

  private static List<LocalDate> daysBetween(LocalDate from, LocalDate to) {
    var out = new java.util.ArrayList<LocalDate>();
    for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
      out.add(d);
    }
    return out;
  }

  /** OM-27: admission is at instant precision, so the first and last day are not whole days. */
  @Test
  void theJobRefusesOutsideTheExactHoursOfTheFirstAndLastDay() {
    var scope =
        PaperTestScope.of(
            true,
            5L,
            "2026-01-10",
            "2026-01-12",
            "2026-01-10T09:15:00+05:30",
            "2026-01-12T15:30:00+05:30");
    var job = job(scope);
    when(paper.accountExists(5L)).thenReturn(true);
    when(paper.paperTestEligible(5L)).thenReturn(true);
    when(calendar.covers(org.mockito.ArgumentMatchers.anyInt())).thenReturn(true);

    // The last IST day, after the hours close: refused, though the date is still inside the window.
    assertThat(job.refusal(java.time.Instant.parse("2026-01-12T10:00:00.001Z")))
        .hasValueSatisfying(reason -> assertThat(reason).contains("ended at"));
    // The first IST day, before the hours open.
    assertThat(job.refusal(java.time.Instant.parse("2026-01-10T03:44:59Z")))
        .hasValueSatisfying(reason -> assertThat(reason).contains("starts at"));
    // Both ends are inclusive.
    assertThat(job.refusal(java.time.Instant.parse("2026-01-10T03:45:00Z"))).isEmpty();
    assertThat(job.refusal(java.time.Instant.parse("2026-01-12T10:00:00Z"))).isEmpty();
  }

  private static PaperRepository.Account account(long id) {
    var account = mock(PaperRepository.Account.class);
    when(account.id()).thenReturn(id);
    return account;
  }

  private static SessionResult result(long accountId, LocalDate d) {
    return new SessionResult(accountId, d, 0, 0, 0, 0, 0, 0, BigDecimal.ZERO, null);
  }

  @Test
  void scopeOff_keepsTheOwedHistoryCatchUp() {
    // Regression guard: with the scope off the job still catches up owed history from any account.
    when(paper.earliestOwed()).thenReturn(Optional.of(LocalDate.of(2026, 1, 2)));

    var window = job(PaperTestScope.OFF).plan(Optional.of(LocalDate.of(2026, 1, 5))).orElseThrow();

    assertThat(window.from()).isEqualTo(LocalDate.of(2026, 1, 2));
    assertThat(window.to()).isEqualTo(LATEST_EOD);
  }

  @Test
  void scopeOn_clampsTheWindowAndIgnoresOwedHistoryOutsideIt() {
    // Owed history from long before the scope must not be caught up.
    when(paper.earliestOwed()).thenReturn(Optional.of(LocalDate.of(2025, 12, 1)));
    var scope = PaperTestScope.of(true, 5L, "2026-01-10", "2026-01-12");

    var window = job(scope).plan(Optional.of(LocalDate.of(2026, 1, 5))).orElseThrow();

    assertThat(window.from()).isEqualTo(LocalDate.of(2026, 1, 10));
    assertThat(window.to()).isEqualTo(LocalDate.of(2026, 1, 12));
  }

  @Test
  void scopeOn_planIsEmptyWhenTheScopeLiesAfterTheCompletedEod() {
    var scope = PaperTestScope.of(true, 5L, "2026-02-01", "2026-02-10");

    assertThat(job(scope).plan(Optional.of(LocalDate.of(2026, 1, 5)))).isEmpty();
  }

  @Test
  void scopeOn_refusesAnOutOfScopeWindowBeforeAnyCalendarOrRepositoryWork() {
    var scope = PaperTestScope.of(true, 5L, "2026-01-10", "2026-01-12");
    var job = job(scope);

    // A replayed window that starts before the scope must be refused, not silently narrowed.
    assertThatThrownBy(
            () -> job.execute(new JobWindow(LocalDate.of(2026, 1, 8), LocalDate.of(2026, 1, 11))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("outside the scope");
    verify(calendar, never())
        .tradingDaysBetween(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    verify(paper, never()).due(org.mockito.ArgumentMatchers.any());
  }

  @Test
  void scopeOn_runsUnderItsOwnNameSoTheNormalWatermarkIsUntouched() {
    assertThat(job(PaperTestScope.of(true, 5L, "2026-01-10", "2026-01-12")).name())
        .isEqualTo(PaperTradingJob.SCOPED_NAME);
    assertThat(job(PaperTestScope.OFF).name()).isEqualTo(PaperTradingJob.NAME);
  }

  @Test
  void scopeOn_executeProcessesOnlyTheNamedAccountAndNeverAutoApproves() {
    var scope = PaperTestScope.of(true, 5L, "2026-01-10", "2026-01-11");
    var job = job(scope);
    var named = account(5L);
    var other = account(6L);
    when(paper.due(org.mockito.ArgumentMatchers.any())).thenReturn(List.of(named, other));
    when(paper.process(anyLong(), org.mockito.ArgumentMatchers.any()))
        .thenAnswer(i -> result(i.getArgument(0), i.getArgument(1)));
    // The owner's autonomy says autonomous for every account; the scope must still block it.
    when(autonomy.isAutonomous(anyLong())).thenReturn(true);

    job.execute(new JobWindow(LocalDate.of(2026, 1, 10), LocalDate.of(2026, 1, 11)));

    verify(paper, never()).process(6L, LocalDate.of(2026, 1, 10));
    verify(paper, never()).process(6L, LocalDate.of(2026, 1, 11));
    verify(paper).process(5L, LocalDate.of(2026, 1, 10));
    verify(paper).process(5L, LocalDate.of(2026, 1, 11));
    verify(paper, never()).autoApprove(anyLong());
  }

  @Test
  void scopeOn_aWatermarkPastAWaitingDayDoesNotSkipIt() {
    // A normal run may have advanced the scoped watermark past a session that waited for the Radar
    // ranking. The scoped plan ignores the watermark, so that session is still planned (OM-27).
    var scope = PaperTestScope.of(true, 5L, "2026-01-10", "2026-01-12");

    var window = job(scope).plan(Optional.of(LocalDate.of(2026, 1, 12))).orElseThrow();

    assertThat(window.from()).isEqualTo(LocalDate.of(2026, 1, 10));
    assertThat(window.to()).isEqualTo(LocalDate.of(2026, 1, 12));
  }

  @Test
  void scopeOn_aSessionThatWaitedIsRetriedOnTheNextRun() {
    // The per-account lastProcessed is the ledger: a waiting session stays due, so the next run
    // processes it once the Radar ranking is stored, in date order, with no watermark involved.
    var scope = PaperTestScope.of(true, 5L, "2026-01-10", "2026-01-11");
    var job = job(scope);
    var named = account(5L);
    when(paper.due(org.mockito.ArgumentMatchers.any())).thenReturn(List.of(named));
    when(paper.waitingForRadar(5L, LocalDate.of(2026, 1, 10))).thenReturn(true, false);
    when(paper.process(anyLong(), org.mockito.ArgumentMatchers.any()))
        .thenAnswer(i -> result(i.getArgument(0), i.getArgument(1)));
    var window = new JobWindow(LocalDate.of(2026, 1, 10), LocalDate.of(2026, 1, 11));

    var first = job.execute(window);
    assertThat(first.failed()).isEqualTo(1);
    verify(paper, never()).process(5L, LocalDate.of(2026, 1, 10));

    var second = job.execute(window);
    assertThat(second.failed()).isZero();
    verify(paper).process(5L, LocalDate.of(2026, 1, 10));
    verify(paper).process(5L, LocalDate.of(2026, 1, 11));
  }

  @Test
  void phaseB_refusesAfterTheWindowAndWhenTheCalendarDoesNotCover() {
    // Checked before the lease (JobRunner), so a refused run never takes it.
    var scope = PaperTestScope.of(true, 5L, "2026-01-10", "2026-01-12");
    var job = job(scope);
    when(paper.accountExists(5L)).thenReturn(true);
    when(paper.paperTestEligible(5L)).thenReturn(true);
    when(calendar.covers(2026)).thenReturn(true);

    assertThat(job.refusal(java.time.Instant.parse("2026-01-12T09:00:00Z"))).isEmpty();
    assertThat(job.refusal(java.time.Instant.parse("2026-01-12T19:00:00Z")))
        .hasValueSatisfying(reason -> assertThat(reason).contains("ended"));

    when(calendar.covers(2026)).thenReturn(false);
    assertThat(job.refusal(java.time.Instant.parse("2026-01-11T09:00:00Z")))
        .hasValueSatisfying(reason -> assertThat(reason).contains("does not cover"));
  }

  @Test
  void phaseB_refusesBeforeTheWindowAndForAnAccountThatDoesNotExist() {
    var job = job(PaperTestScope.of(true, 5L, "2026-01-10", "2026-01-12"));
    when(calendar.covers(2026)).thenReturn(true);
    when(paper.accountExists(5L)).thenReturn(true);
    when(paper.paperTestEligible(5L)).thenReturn(true);
    assertThat(job.refusal(java.time.Instant.parse("2026-01-09T09:00:00Z")))
        .hasValueSatisfying(reason -> assertThat(reason).contains("starts"));
    when(paper.accountExists(5L)).thenReturn(false);
    assertThat(job.refusal(java.time.Instant.parse("2026-01-11T09:00:00Z")))
        .hasValueSatisfying(reason -> assertThat(reason).contains("does not exist"));
  }

  @Test
  void phaseB_neverRefusesWhenTheScopeIsOff() {
    assertThat(job(PaperTestScope.OFF).refusal(java.time.Instant.parse("2030-01-01T00:00:00Z")))
        .isEmpty();
  }
}
