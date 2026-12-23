package com.auratrade.platform.jobs;

import java.time.LocalDate;
import java.util.Optional;

/**
 * A job the {@link JobRunner} runs on a schedule, at startup or by hand (ADR 0017). The job decides
 * what is still owed from the last window that succeeded, so a missed or failed run heals on the
 * next trigger. Implementations must be idempotent: re-running a window does no harm.
 */
public interface ScheduledJob {

  /** Stable name stored in job_run and job_lock. */
  String name();

  /**
   * The key the run lease is taken under. Defaults to {@link #name()}. A job that runs under
   * another name for its own history (for example a scoped run, OM-27) returns the shared key, so
   * it still excludes the ordinary run of the same work.
   */
  default String lockKey() {
    return name();
  }

  /**
   * A reason this job must not run at {@code now}, checked before the run lease is taken (OM-27
   * Phase B). Empty means it may run. The default never refuses.
   */
  default java.util.Optional<String> refusal(java.time.Instant now) {
    return java.util.Optional.empty();
  }

  /**
   * The window still owed, or empty when nothing is due (for example not a trading day yet). Must
   * not change anything: the jobs dashboard calls it to show the catch-up owed (ADR 0080).
   *
   * @param lastSucceeded end of the last window that SUCCEEDED or was PARTIAL, if any
   */
  Optional<JobWindow> plan(Optional<LocalDate> lastSucceeded);

  /** Plan with the trigger context; existing jobs keep their ordinary catch-up behavior. */
  default Optional<JobWindow> plan(
      Optional<LocalDate> lastSucceeded, JobRunRepository.Trigger trigger) {
    return plan(lastSucceeded);
  }

  /** What the job is for, in plain language, for the jobs dashboard (ADR 0080); null if none. */
  default String purpose() {
    return null;
  }

  /**
   * The job's cron as a property placeholder with its default (IST), for example {@code
   * ${auratrade.jobs.eod-candles.cron:0 30 19 * * *}}: the same constant its {@code @Scheduled}
   * annotation uses. Null for a job with no schedule.
   */
  default String cron() {
    return null;
  }

  /** Whether this job is individually enabled, independently of global schedules. */
  default boolean enabled() {
    return true;
  }

  /** Other triggers in words, for example "and after startup"; null if none. */
  default String otherTriggers() {
    return null;
  }

  /** Does the work for the window. Throw to fail the run; return failures for a PARTIAL run. */
  JobOutcome execute(JobWindow window);

  /** Business dates covered by one run, inclusive. */
  record JobWindow(LocalDate from, LocalDate to, String note) {
    public JobWindow {
      if (to.isBefore(from)) {
        throw new IllegalArgumentException("window ends before it starts");
      }
    }

    public JobWindow(LocalDate from, LocalDate to) {
      this(from, to, null);
    }
  }

  /** What a run achieved. Any failed item makes the run PARTIAL. */
  record JobOutcome(int ok, int failed, String detail) {}
}
