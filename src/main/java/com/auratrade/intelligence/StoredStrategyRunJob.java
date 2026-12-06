package com.auratrade.intelligence;

import com.auratrade.marketdata.EodCandleJob;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.ScheduledJob;
import java.time.LocalDate;
import java.util.Optional;

/** Runs immutable EOD strategy evaluations once their market data prerequisites are complete. */
public final class StoredStrategyRunJob implements ScheduledJob {
  public static final String NAME = "eod-strategy-runs";
  public static final String CRON = "${auratrade.jobs.strategy-runs.cron:0 */5 20-23 * * *}";

  private final StrategyRunService service;
  private final JobRunRepository runs;
  private final TradingCalendar calendar;

  public StoredStrategyRunJob(
      StrategyRunService service, JobRunRepository runs, TradingCalendar calendar) {
    this.service = service;
    this.runs = runs;
    this.calendar = calendar;
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public String purpose() {
    return "Stores reproducible end-of-day results for each registered daily strategy and every instrument in its frozen universe.";
  }

  @Override
  public String cron() {
    return CRON;
  }

  @Override
  public String otherTriggers() {
    return "after startup market-data catch-up";
  }

  @Override
  public Optional<JobWindow> plan(Optional<LocalDate> lastCompleted) {
    return plan(lastCompleted, JobRunRepository.Trigger.SCHEDULE);
  }

  @Override
  public Optional<JobWindow> plan(
      Optional<LocalDate> lastCompleted, JobRunRepository.Trigger trigger) {
    Optional<LocalDate> eod = runs.lastCompletedWindowEnd(EodCandleJob.NAME);
    if (eod.isEmpty()) return Optional.empty();
    if (trigger != JobRunRepository.Trigger.MANUAL
        && lastCompleted.filter(d -> !d.isBefore(eod.get())).isPresent()) {
      if (!lastCompleted.get().equals(eod.get()) || !service.hasMissingStrategyRuns(eod.get())) {
        return Optional.empty();
      }
    }
    var latestEod = runs.latest(EodCandleJob.NAME);
    if (latestEod.isEmpty()
        || !latestEod.get().windowTo().equals(eod.get())
        || (latestEod.get().status() != JobRunRepository.Status.SUCCEEDED
            && latestEod.get().status() != JobRunRepository.Status.PARTIAL))
      return Optional.empty();
    var adjustment = runs.latest("price-adjustments");
    if (adjustment.isEmpty()
        || adjustment.get().status() != JobRunRepository.Status.SUCCEEDED
        || adjustment.get().windowTo().isBefore(eod.get())) {
      return Optional.empty();
    }
    var master = runs.latest("instrument-master");
    if (master.isEmpty()
        || master.get().status() != JobRunRepository.Status.SUCCEEDED
        || master.get().windowTo().isBefore(eod.get())) return Optional.empty();
    if (!calendar.isTradingDay(eod.get())) return Optional.empty();
    return Optional.of(new JobWindow(eod.get(), eod.get()));
  }

  @Override
  public JobOutcome execute(JobWindow window) {
    StrategyRunService.Summary summary = service.run(window.to());
    int failed = summary.partial() + summary.failedClosed() + summary.failures();
    return new JobOutcome(summary.completed(), failed, summary.detail());
  }
}
