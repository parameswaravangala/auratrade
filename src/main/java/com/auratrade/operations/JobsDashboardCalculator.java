package com.auratrade.operations;

import com.auratrade.operations.JobsDashboard.BackfillQueue;
import com.auratrade.operations.JobsDashboard.BackfillView;
import com.auratrade.operations.JobsDashboard.DurationPoint;
import com.auratrade.operations.JobsDashboard.ExecutionJobView;
import com.auratrade.operations.JobsDashboard.JobStatus;
import com.auratrade.operations.JobsDashboard.Lock;
import com.auratrade.operations.JobsDashboard.Owed;
import com.auratrade.operations.JobsDashboard.Progress;
import com.auratrade.operations.JobsDashboard.RunView;
import com.auratrade.operations.JobsDashboard.Schedule;
import com.auratrade.operations.JobsDashboard.ScheduledJobView;
import com.auratrade.operations.JobsDashboard.TriggerView;
import com.auratrade.platform.jobs.ExecutionJobService;
import com.auratrade.platform.jobs.JobRunRepository.JobRun;
import com.auratrade.platform.jobs.JobRunRepository.Status;
import com.auratrade.platform.jobs.JobRunner.LastTrigger;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.springframework.scheduling.support.CronExpression;

/**
 * Builds the jobs dashboard from plain inputs (ADR 0080). Pure: no I/O, the time is passed in, so
 * every status rule and estimate is unit-tested.
 */
final class JobsDashboardCalculator {

  static final int HISTORY = 10;
  static final int DURATIONS = 20;
  static final int TYPICAL_SAMPLE = 10;
  static final String PACE_BASIS = "items finished in the last 60 minutes";

  private JobsDashboardCalculator() {}

  /** One scheduled job's raw facts. {@code runs} newest first. */
  record JobInput(
      String name,
      String purpose,
      String cron,
      String otherTriggers,
      List<JobRun> runs,
      LocalDate coveredThrough,
      LockRow lock,
      LastTrigger lastTrigger,
      Owed owed,
      boolean isBackfill,
      boolean individuallyEnabled) {
    JobInput(
        String name,
        String purpose,
        String cron,
        String otherTriggers,
        List<JobRun> runs,
        LocalDate coveredThrough,
        LockRow lock,
        LastTrigger lastTrigger,
        Owed owed,
        boolean isBackfill) {
      this(
          name,
          purpose,
          cron,
          otherTriggers,
          runs,
          coveredThrough,
          lock,
          lastTrigger,
          owed,
          isBackfill,
          true);
    }
  }

  record LockRow(String holder, Instant until) {}

  /** A backfill request with its item counts. */
  record BackfillRow(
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
      long finishedLastHour,
      String lastError,
      Instant createdAt,
      Instant finishedAt) {}

  /**
   * @param openBackfills open requests in work order
   * @param finishedLastHour backfill items finished (done or failed) in the last 60 minutes
   */
  static JobsDashboard build(
      Instant now,
      ZoneId zone,
      boolean schedulesEnabled,
      String thisProcess,
      List<JobInput> jobs,
      List<ExecutionJobService.Snapshot> executions,
      List<BackfillRow> openBackfills,
      List<BackfillRow> recentBackfills,
      long finishedLastHour) {
    BackfillQueue queue = backfills(now, openBackfills, recentBackfills, finishedLastHour);
    List<ScheduledJobView> views =
        jobs.stream()
            .map(j -> job(now, zone, schedulesEnabled, thisProcess, j, queue))
            .sorted(Comparator.comparing(ScheduledJobView::name))
            .toList();
    List<String> notes = new ArrayList<>();
    notes.add(
        "Skipped, lock-blocked and plan-failure triggers are remembered in memory by this process"
            + " only, and are lost on restart.");
    if (!schedulesEnabled) {
      notes.add(
          "Schedules are off in this process (auratrade.jobs.enabled is false): nothing runs on"
              + " its own, and Run now is refused (409) until execution is enabled.");
    }
    return new JobsDashboard(
        now,
        schedulesEnabled,
        views,
        executions.stream().map(e -> execution(now, e)).toList(),
        queue,
        List.copyOf(notes));
  }

  static ScheduledJobView job(
      Instant now,
      ZoneId zone,
      boolean enabled,
      String thisProcess,
      JobInput in,
      BackfillQueue queue) {
    List<JobRun> runs = in.runs();
    JobRun latest = runs.isEmpty() ? null : runs.getFirst();
    Lock lock =
        in.lock() == null
            ? null
            : new Lock(
                in.lock().holder(),
                in.lock().holder().equals(thisProcess),
                in.lock().until(),
                in.lock().until().isAfter(now));
    boolean leaseLive = lock != null && lock.held();
    RunView running = latest != null && latest.status() == Status.RUNNING ? run(now, latest) : null;
    RunView lastRun =
        runs.stream()
            .filter(r -> r.status() != Status.RUNNING)
            .findFirst()
            .map(r -> run(now, r))
            .orElse(null);

    JobStatus status;
    String detail;
    LastTrigger t = in.lastTrigger();
    if (running != null) {
      status = leaseLive ? JobStatus.RUNNING : JobStatus.STALE;
      detail =
          leaseLive
              ? "Running (" + latest.trigger() + " trigger)."
              : "History says running, but no live lease: the process that ran it stopped. The"
                  + " next trigger closes it as abandoned.";
    } else if (!in.individuallyEnabled()) {
      status = JobStatus.DISABLED;
      detail = "This job is individually disabled by configuration.";
    } else if (!enabled) {
      status = JobStatus.DISABLED;
      detail = "Schedules are off in this process; Run now is refused.";
    } else if (t != null && (latest == null || t.at().isAfter(latest.startedAt()))) {
      switch (t.result()) {
        case PAUSED -> {
          status = JobStatus.SKIPPED;
          detail = "Last automatic trigger skipped during maintenance.";
        }
        case NOTHING_DUE -> {
          // Checking and finding no work is normal: the last run still says how the job is doing.
          status = latest == null ? JobStatus.NEVER_RAN : JobStatus.valueOf(latest.status().name());
          detail = "Last check found nothing to do.";
        }
        case LOCKED -> {
          status = JobStatus.WAITING_ON_LOCK;
          detail = "Last trigger did not run: " + t.message() + ".";
        }
        case FAILED -> {
          status = JobStatus.FAILED;
          detail = t.message() == null ? "Last trigger failed." : t.message();
        }
        case DISABLED -> {
          status = JobStatus.DISABLED;
          detail = "Last trigger was refused: " + t.message() + ".";
        }
        default -> {
          status = latest == null ? JobStatus.NEVER_RAN : JobStatus.valueOf(latest.status().name());
          detail = null;
        }
      }
    } else if (latest != null) {
      status = JobStatus.valueOf(latest.status().name());
      detail = null;
    } else {
      status = JobStatus.NEVER_RAN;
      detail = "No run recorded.";
    }

    List<Long> typical =
        runs.stream()
            .filter(r -> r.finishedAt() != null)
            .filter(r -> r.status() == Status.SUCCEEDED || r.status() == Status.PARTIAL)
            .limit(TYPICAL_SAMPLE)
            .map(r -> seconds(r.startedAt(), r.finishedAt()))
            .sorted()
            .toList();
    List<DurationPoint> durations =
        runs.stream()
            .filter(r -> r.finishedAt() != null)
            .limit(DURATIONS)
            .map(r ->
                new DurationPoint(
                    r.startedAt(), seconds(r.startedAt(), r.finishedAt()), r.status().name()))
            .toList()
            .reversed();

    Progress progress =
        in.isBackfill()
            ? queue.overall()
            : Progress.notMeasurable("This job does not count its progress.");

    return new ScheduledJobView(
        in.name(),
        in.purpose(),
        schedule(now, zone, enabled && in.individuallyEnabled(), in.cron(), in.otherTriggers()),
        status,
        detail,
        lock,
        in.owed(),
        in.coveredThrough(),
        t == null
            ? null
            : new TriggerView(t.trigger().name(), t.result().name(), t.at(), t.message()),
        running,
        lastRun,
        progress,
        median(typical),
        typical.size(),
        durations,
        runs.stream().limit(HISTORY).map(r -> run(now, r)).toList());
  }

  static Schedule schedule(
      Instant now, ZoneId zone, boolean enabled, String cron, String otherTriggers) {
    if (cron == null) {
      return new Schedule(null, "no schedule", otherTriggers, false, null);
    }
    Instant next = null;
    if (enabled) {
      try {
        ZonedDateTime n = CronExpression.parse(cron).next(now.atZone(zone));
        next = n == null ? null : n.toInstant();
      } catch (IllegalArgumentException e) {
        return new Schedule(cron, "invalid cron " + cron, otherTriggers, false, null);
      }
    }
    return new Schedule(cron, CronWords.describe(cron), otherTriggers, enabled, next);
  }

  static BackfillQueue backfills(
      Instant now, List<BackfillRow> open, List<BackfillRow> recent, long finishedLastHour) {
    double perHour = finishedLastHour;
    List<BackfillView> openViews = new ArrayList<>();
    long cumulative = 0;
    long done = 0, total = 0;
    for (int i = 0; i < open.size(); i++) {
      BackfillRow r = open.get(i);
      cumulative += r.pending();
      done += r.done() + r.failed();
      total += r.done() + r.failed() + r.pending();
      openViews.add(view(r, i + 1, eta(now, cumulative, perHour)));
    }
    Progress overall;
    if (open.isEmpty()) {
      overall = Progress.notMeasurable("No open backfill request.");
    } else {
      overall =
          new Progress(
              true,
              percent(done, total),
              done,
              total,
              "items",
              perHour,
              eta(now, total - done, perHour),
              perHour > 0
                  ? "Estimate from " + PACE_BASIS + ", in work order."
                  : "No item finished in the last 60 minutes, so no estimate.");
    }
    return new BackfillQueue(
        overall, perHour, openViews, recent.stream().map(r -> view(r, null, null)).toList());
  }

  private static BackfillView view(BackfillRow r, Integer position, Instant eta) {
    return new BackfillView(
        r.id(),
        r.source(),
        r.interval(),
        r.from(),
        r.to(),
        r.series(),
        r.status(),
        r.pending(),
        r.done(),
        r.failed(),
        r.candlesStored(),
        percent(r.done() + r.failed(), r.done() + r.failed() + r.pending()),
        r.finishedLastHour(),
        position,
        eta,
        r.lastError(),
        r.createdAt(),
        r.finishedAt());
  }

  static ExecutionJobView execution(Instant now, ExecutionJobService.Snapshot s) {
    List<ExecutionJobService.Stage> stages =
        s.stages().stream()
            .sorted(Comparator.comparingInt(ExecutionJobService.Stage::sequence))
            .toList();
    int index = -1;
    for (int i = 0; i < stages.size() && index < 0; i++) {
      if ("running".equals(stages.get(i).status())) {
        index = i;
      }
    }
    for (int i = 0; i < stages.size() && index < 0; i++) {
      if (stages.get(i).id().equals(s.currentStageId())) {
        index = i;
      }
    }
    ExecutionJobService.Stage stage = index < 0 ? null : stages.get(index);
    boolean active =
        s.status() == ExecutionJobService.Status.RUNNING
            || s.status() == ExecutionJobService.Status.QUEUED;
    Progress progress;
    if (!active) {
      progress = Progress.notMeasurable("Finished.");
    } else if (stage == null || stage.total() <= 0) {
      progress = Progress.notMeasurable("The current stage does not report counts.");
    } else {
      Instant eta = null;
      if (stage.completed() > 0 && stage.startedAt() != null) {
        long elapsed = Duration.between(stage.startedAt(), now).toMillis();
        long remaining = elapsed * (stage.total() - stage.completed()) / stage.completed();
        eta = now.plusMillis(Math.max(0, remaining));
      }
      progress =
          new Progress(
              true,
              percent(stage.completed(), stage.total()),
              (long) stage.completed(),
              (long) stage.total(),
              "of the current stage",
              null,
              eta,
              "Current stage only, at its pace so far. Stages are not weighted, so there is no"
                  + " estimate for the whole job.");
    }
    Instant end = s.finishedAt() != null ? s.finishedAt() : active ? now : null;
    return new ExecutionJobView(
        s.id(),
        s.type(),
        s.displayName(),
        s.status().name(),
        stage == null ? null : stage.name(),
        stage == null ? null : index + 1,
        stages.size(),
        progress,
        s.message(),
        s.error(),
        s.createdAt(),
        s.startedAt(),
        s.finishedAt(),
        s.startedAt() == null || end == null ? null : seconds(s.startedAt(), end),
        active);
  }

  static RunView run(Instant now, JobRun r) {
    Instant end = r.finishedAt() != null ? r.finishedAt() : now;
    return new RunView(
        r.id(),
        r.trigger().name(),
        r.windowFrom(),
        r.windowTo(),
        r.status().name(),
        r.itemsOk(),
        r.itemsFailed(),
        r.detail(),
        r.startedAt(),
        r.finishedAt(),
        seconds(r.startedAt(), end));
  }

  private static Instant eta(Instant now, long remaining, double perHour) {
    if (perHour <= 0) {
      return null;
    }
    return now.plusSeconds(Math.round(remaining / perHour * 3600));
  }

  static double percent(long done, long total) {
    return total <= 0 ? 0 : Math.round(done * 1000.0 / total) / 10.0;
  }

  private static long seconds(Instant from, Instant to) {
    return Math.max(0, Duration.between(from, to).toSeconds());
  }

  /** Median of sorted values, rounded down; null for none. */
  static Long median(List<Long> sorted) {
    if (sorted.isEmpty()) {
      return null;
    }
    int n = sorted.size();
    return n % 2 == 1 ? sorted.get(n / 2) : (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2;
  }
}
