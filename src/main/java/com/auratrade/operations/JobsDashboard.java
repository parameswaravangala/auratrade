package com.auratrade.operations;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Read model of the jobs dashboard (ADR 0080): every scheduled job, recent execution jobs and the
 * backfill queue. Computed in Java; the UI only displays it. Times are UTC instants; the UI shows
 * them in IST.
 */
public record JobsDashboard(
    Instant generatedAt,
    boolean schedulesEnabled,
    List<ScheduledJobView> jobs,
    List<ExecutionJobView> executions,
    BackfillQueue backfills,
    List<String> notes) {

  /** Status of a scheduled job; see ADR 0080 for the rules. */
  public enum JobStatus {
    RUNNING,
    STALE,
    SUCCEEDED,
    PARTIAL,
    FAILED,
    SKIPPED,
    WAITING_ON_LOCK,
    DISABLED,
    NEVER_RAN
  }

  public record ScheduledJobView(
      String name,
      String purpose,
      Schedule schedule,
      JobStatus status,
      String statusDetail,
      Lock lock,
      Owed owed,
      LocalDate coveredThrough,
      TriggerView lastTrigger,
      RunView running,
      RunView lastRun,
      Progress progress,
      Long typicalSeconds,
      int typicalSample,
      List<DurationPoint> durations,
      List<RunView> history) {}

  /**
   * The schedule. {@code nextRun} is null when schedules are off ({@code active} false) or the cron
   * is missing or invalid.
   */
  public record Schedule(
      String cron, String words, String otherTriggers, boolean active, Instant nextRun) {}

  /** The job_lock row. {@code held} is true while the lease has not expired. */
  public record Lock(String holder, boolean thisProcess, Instant leaseUntil, boolean held) {}

  /**
   * The catch-up owed: the window the job's own plan would run now. {@code due} is false when
   * nothing is owed; {@code error} is set when the plan threw (for example an uncovered year).
   */
  public record Owed(boolean due, LocalDate from, LocalDate to, String note, String error) {}

  /** The last trigger this process saw (in memory, lost on restart). */
  public record TriggerView(String trigger, String result, Instant at, String message) {}

  public record RunView(
      long id,
      String trigger,
      LocalDate windowFrom,
      LocalDate windowTo,
      String status,
      int itemsOk,
      int itemsFailed,
      String detail,
      Instant startedAt,
      Instant finishedAt,
      Long seconds) {}

  /**
   * Progress where it is counted. When {@code measurable} is false every number is null and {@code
   * basis} says why. {@code estimatedFinish} is null when there is no pace to estimate from.
   */
  public record Progress(
      boolean measurable,
      Double percent,
      Long done,
      Long total,
      String unit,
      Double perHour,
      Instant estimatedFinish,
      String basis) {

    static Progress notMeasurable(String why) {
      return new Progress(false, null, null, null, null, null, null, why);
    }
  }

  public record DurationPoint(Instant startedAt, long seconds, String status) {}

  public record ExecutionJobView(
      UUID id,
      String type,
      String displayName,
      String status,
      String stageName,
      Integer stageNumber,
      int stageCount,
      Progress stageProgress,
      String message,
      String error,
      Instant createdAt,
      Instant startedAt,
      Instant finishedAt,
      Long seconds,
      boolean cancellable) {}

  /**
   * Backfill requests: open ones in work order and the most recently finished. {@code itemsPerHour}
   * counts items finished in the last 60 minutes across all requests.
   */
  public record BackfillQueue(
      Progress overall, double itemsPerHour, List<BackfillView> open, List<BackfillView> recent) {}

  public record BackfillView(
      long id,
      String source,
      String interval,
      LocalDate from,
      LocalDate to,
      String series,
      String status,
      long pending,
      long done,
      long failed,
      long candlesStored,
      double percent,
      long finishedLastHour,
      Integer queuePosition,
      Instant estimatedFinish,
      String lastError,
      Instant createdAt,
      Instant finishedAt) {}
}
