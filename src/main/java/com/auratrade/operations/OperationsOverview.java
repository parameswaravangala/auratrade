package com.auratrade.operations;

import com.auratrade.operations.JobsDashboard.Progress;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Read model of the Operations Center (ADR 0082): the platform at a glance. Every value is counted
 * or measured in Java; nothing is scored or guessed. Times are UTC instants; the UI shows IST.
 *
 * @param status HEALTHY (every check fine), ATTENTION (a warning) or FAILING (a failed check)
 * @param checksOk checks at OK; {@code checksTotal} leaves out checks that are OFF
 */
public record OperationsOverview(
    Instant generatedAt,
    LocalDate day,
    Status status,
    String headline,
    int checksOk,
    int checksTotal,
    List<Check> checks,
    Counts counts,
    List<PipelineStep> pipeline,
    List<ActiveJob> active,
    List<Alert> alerts,
    List<Event> timeline,
    List<Service> services,
    List<Resource> resources,
    List<String> notes) {

  public enum Status {
    HEALTHY,
    ATTENTION,
    FAILING
  }

  /** Severity of a check, alert, event or service. OFF means switched off, not failing. */
  public enum Level {
    OK,
    INFO,
    WARN,
    FAIL,
    OFF
  }

  /** One named check behind the status count. */
  public record Check(String name, Level level, String detail) {}

  /** Runs of scheduled jobs started today (IST), and what runs now (jobs and execution jobs). */
  public record Counts(
      int runningNow, int runsToday, int completedToday, int failedToday, int executionsToday) {}

  /** One step of the nightly chain, in the order each waits for the one before. */
  public record PipelineStep(
      String job,
      String purpose,
      Level level,
      String status,
      String schedule,
      Instant nextRun,
      Instant lastStartedAt,
      Long lastSeconds,
      Integer lastItemsOk,
      Integer lastItemsFailed,
      String lastDetail,
      LocalDate coveredThrough,
      boolean ranToday) {}

  /** Something running now or finished most recently. {@code kind} is SCHEDULED or EXECUTION. */
  public record ActiveJob(
      String kind,
      String name,
      String detail,
      Level level,
      String status,
      Progress progress,
      Instant startedAt,
      Long seconds) {}

  public record Alert(Level level, String title, String detail, String source, Instant at) {}

  public record Event(Instant at, Level level, String source, String text) {}

  public record Service(String name, Level level, String state, String detail) {}

  /**
   * A measured resource. {@code series} holds samples oldest first, taken in this process every
   * {@code sampleSeconds}; it is empty when nothing has been sampled yet.
   */
  public record Resource(
      String name,
      String unit,
      Double value,
      Double max,
      List<Double> series,
      int sampleSeconds,
      String source) {}
}
