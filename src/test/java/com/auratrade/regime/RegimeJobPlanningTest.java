package com.auratrade.regime;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.marketdata.EodCandleJob;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import com.auratrade.platform.jobs.ScheduledJob.JobWindow;
import java.time.LocalDate;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RegimeJobPlanningTest {
  private static final LocalDate LATEST = LocalDate.of(2026, 12, 8);

  private JobRunRepository runs(Optional<LocalDate> eod) {
    return new JobRunRepository(null) {
      @Override
      public Optional<LocalDate> lastCompletedWindowEnd(String job) {
        assertThat(job).isEqualTo(EodCandleJob.NAME);
        return eod;
      }
    };
  }

  @Test
  void latestJobNeverWalksHistoricalCalendar() {
    var job = new RegimeCurrentJob(null, runs(Optional.of(LATEST)), null);
    assertThat(job.plan(Optional.empty())).contains(new JobWindow(LATEST, LATEST));
    assertThat(job.plan(Optional.of(LocalDate.of(2019, 1, 1))))
        .contains(new JobWindow(LATEST, LATEST));
  }

  @Test
  void manualAndStartupRunsCanRefreshSameSession() {
    var job = new RegimeCurrentJob(null, runs(Optional.of(LATEST)), null);
    assertThat(job.plan(Optional.of(LATEST), Trigger.MANUAL))
        .contains(new JobWindow(LATEST, LATEST));
    assertThat(job.plan(Optional.of(LATEST), Trigger.STARTUP))
        .contains(new JobWindow(LATEST, LATEST));
  }

  @Test
  void latestJobDoesNotRunBeforeCompletedEod() {
    var job = new RegimeCurrentJob(null, runs(Optional.empty()), null);
    assertThat(job.plan(Optional.empty())).isEmpty();
  }

  @Test
  void historicalCursorRemainsIndependentAndBounded() {
    var calendar = new TradingCalendar(Set.of(), Set.of(), Set.of(2019));
    var job =
        new RegimeSnapshotJob(null, calendar, runs(Optional.of(LocalDate.of(2019, 1, 31))), null);
    var batch = job.plan(Optional.empty()).orElseThrow();
    assertThat(batch.from()).isEqualTo(LocalDate.of(2019, 1, 1));
    assertThat(batch.to()).isEqualTo(LocalDate.of(2019, 1, 7));
    assertThat(job.name()).isNotEqualTo(RegimeCurrentJob.NAME);
  }

  @Test
  void noHistoricalDebtAtYearEndDoesNotRequireNextYearCalendar() {
    LocalDate end = LocalDate.of(2026, 12, 31);
    var calendar = new TradingCalendar(Set.of(), Set.of(), Set.of(2026));
    var job = new RegimeSnapshotJob(null, calendar, runs(Optional.of(end)), null);
    assertThat(job.plan(Optional.of(end))).isEmpty();
  }
}
