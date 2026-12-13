package com.auratrade.marketdata;

import com.auratrade.platform.jobs.ScheduledJob;
import java.time.LocalDate;
import java.util.Optional;

/**
 * Drives open backfill requests in batches (ADR 0018). Unlike the daily jobs it does not owe dates:
 * it owes whatever items are still pending, so each trigger takes the next batch until the request
 * is finished. Runs under the same lease and history as every other job.
 */
public class BackfillJob implements ScheduledJob {

  static final String NAME = "backfill";

  /** Schedule (IST), used by the @Scheduled trigger and the jobs dashboard (ADR 0080). */
  public static final String CRON = "${auratrade.jobs.backfill.cron:0 */15 * * * *}";

  private final BackfillService backfills;
  private final int batchSize;

  BackfillJob(BackfillService backfills, int batchSize) {
    this.backfills = backfills;
    this.batchSize = batchSize;
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public String purpose() {
    return "Works through open history backfill requests, one batch of shares at a time (daily requests first).";
  }

  @Override
  public String cron() {
    return CRON;
  }

  @Override
  public String otherTriggers() {
    return "and after startup";
  }

  @Override
  public Optional<JobWindow> plan(Optional<LocalDate> lastCompleted) {
    return backfills
        .openRequest()
        .filter(backfills::executionAllowed)
        .map(r -> new JobWindow(r.from(), r.to(), null));
  }

  @Override
  public JobOutcome execute(JobWindow window) {
    var batch = backfills.runBatch(batchSize).orElseThrow();
    return new JobOutcome(
        batch.done(),
        batch.failed(),
        String.format(
            "backfill #%d: %d done, %d failed, %d retrying; %d still pending",
            batch.requestId(), batch.done(), batch.failed(), batch.retrying(), batch.pending()));
  }
}
