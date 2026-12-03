package com.auratrade.shadow;

import com.auratrade.marketdata.EodCandleJob;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.ScheduledJob;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Nightly forward replay of every active shadow account (ADR 0074), for the last session whose EOD
 * run completed. A replay always covers the account's whole period, so one run per night heals any
 * number of missed nights. An account that fails makes the run PARTIAL; the others still book.
 */
public class ShadowPaperJob implements ScheduledJob {

  static final String NAME = "shadow-paper";

  /** Schedule (IST), used by the @Scheduled trigger and the jobs dashboard (ADR 0080). */
  public static final String CRON = "${auratrade.jobs.shadow-paper.cron:0 30 20-23 * * *}";

  private final ShadowAccountService shadows;
  private final JobRunRepository runs;

  ShadowPaperJob(ShadowAccountService shadows, JobRunRepository runs) {
    this.shadows = shadows;
    this.runs = runs;
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public String purpose() {
    return "Replays each shadow paper account's frozen strategy up to the last completed EOD session (research only, no orders).";
  }

  @Override
  public String cron() {
    return CRON;
  }

  @Override
  public Optional<JobWindow> plan(Optional<LocalDate> lastCompleted) {
    Optional<LocalDate> eodDone = runs.lastCompletedWindowEnd(EodCandleJob.NAME);
    if (eodDone.isEmpty()) {
      return Optional.empty();
    }
    LocalDate latest = eodDone.get();
    if (lastCompleted.isPresent() && !lastCompleted.get().isBefore(latest)) {
      return Optional.empty();
    }
    return Optional.of(new JobWindow(latest, latest));
  }

  @Override
  public JobOutcome execute(JobWindow window) {
    List<ShadowAccountService.Result> results = shadows.runAll(window.to());
    int failed = (int) results.stream().filter(r -> r.error() != null).count();
    String detail =
        results.isEmpty()
            ? "no shadow account has started by " + window.to()
            : results.stream()
                .map(r ->
                    r.error() != null
                        ? String.format("#%d %s failed: %s", r.accountId(), r.name(), r.error())
                        : String.format(
                            "#%d %s: %d trades and %d sessions booked, %d drift",
                            r.accountId(), r.name(), r.tradesBooked(), r.daysBooked(), r.drift()))
                .collect(Collectors.joining("; "));
    return new JobOutcome(results.size() - failed, failed, detail);
  }
}
