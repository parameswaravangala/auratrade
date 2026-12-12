package com.auratrade.operations;

import com.auratrade.operations.JobsDashboard.Owed;
import com.auratrade.operations.JobsDashboardCalculator.JobInput;
import com.auratrade.platform.jobs.ExecutionJobService;
import com.auratrade.platform.jobs.JobRunRepository.JobRun;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.jobs.ScheduledJob;
import com.auratrade.platform.jobs.ScheduledJob.JobWindow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.core.env.Environment;

/**
 * Gathers the jobs dashboard's inputs (ADR 0080): run history, leases and backfill counts from the
 * database, the last triggers from {@link JobRunner}, and each job's own read-only plan for the
 * catch-up owed. Nothing here changes state.
 */
public class JobsDashboardService {

  static final ZoneId IST = ZoneId.of("Asia/Kolkata");
  static final int EXECUTIONS = 15;
  static final int RECENT_BACKFILLS = 10;

  private final JobsDashboardRepository repository;
  private final List<ScheduledJob> jobs;
  private final JobRunner runner;
  private final ExecutionJobService executions;
  private final Environment environment;
  private final Clock clock;
  private final String backfillJob;

  JobsDashboardService(
      JobsDashboardRepository repository,
      List<ScheduledJob> jobs,
      JobRunner runner,
      ExecutionJobService executions,
      Environment environment,
      Clock clock,
      String backfillJob) {
    this.repository = repository;
    this.jobs = List.copyOf(jobs);
    this.runner = runner;
    this.executions = executions;
    this.environment = environment;
    this.clock = clock;
    this.backfillJob = backfillJob;
  }

  public JobsDashboard dashboard() {
    Instant now = clock.instant();
    Instant hourAgo = now.minus(Duration.ofHours(1));
    boolean enabled = environment.getProperty("auratrade.jobs.enabled", Boolean.class, false);
    Map<String, List<JobRun>> runs =
        repository.recentRuns(
            Math.max(JobsDashboardCalculator.DURATIONS, JobsDashboardCalculator.HISTORY));
    Map<String, LocalDate> covered = repository.coveredThrough();
    var locks = repository.locks();
    var triggers = runner.lastTriggers();
    List<JobInput> inputs =
        jobs.stream()
            .map(job ->
                new JobInput(
                    job.name(),
                    job.purpose(),
                    resolve(job.cron()),
                    job.otherTriggers(),
                    runs.getOrDefault(job.name(), List.of()),
                    covered.get(job.name()),
                    locks.get(job.name()),
                    triggers.get(job.name()),
                    owed(job, Optional.ofNullable(covered.get(job.name()))),
                    job.name().equals(backfillJob),
                    job.enabled()))
            .toList();
    return JobsDashboardCalculator.build(
        now,
        IST,
        enabled,
        runner.owner(),
        inputs,
        executions.recent(EXECUTIONS),
        repository.openBackfills(hourAgo),
        repository.recentBackfills(RECENT_BACKFILLS, hourAgo),
        repository.finishedSince(hourAgo));
  }

  /** The job's own plan, which is read-only (ScheduledJob#plan). */
  static Owed owed(ScheduledJob job, Optional<LocalDate> lastCompleted) {
    try {
      Optional<JobWindow> w = job.plan(lastCompleted);
      return w.map(x -> new Owed(true, x.from(), x.to(), x.note(), null))
          .orElse(new Owed(false, null, null, null, null));
    } catch (RuntimeException e) {
      String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
      return new Owed(false, null, null, null, message);
    }
  }

  private String resolve(String cron) {
    if (cron == null) {
      return null;
    }
    try {
      return environment.resolveRequiredPlaceholders(cron).strip();
    } catch (IllegalArgumentException e) {
      return null;
    }
  }
}
