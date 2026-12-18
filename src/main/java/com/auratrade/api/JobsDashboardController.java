package com.auratrade.api;

import com.auratrade.marketdata.BackfillService;
import com.auratrade.operations.JobsDashboard;
import com.auratrade.operations.JobsDashboardService;
import com.auratrade.platform.jobs.ExecutionJobService;
import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.jobs.ScheduledJob;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The jobs dashboard (ADR 0080) and its controls. Dev profile only until authentication lands. The
 * controls call existing, guarded service methods: run what a job owes, cancel an open backfill,
 * request cancellation of an execution job.
 */
@RestController
@Profile({"dev", "restricted"})
@RequestMapping("/api/v1/jobs")
class JobsDashboardController {

  private static final Logger log = LoggerFactory.getLogger(JobsDashboardController.class);

  private final JobsDashboardService dashboard;
  private final JobRunner runner;
  private final Map<String, ScheduledJob> jobs;
  private final BackfillService backfills;
  private final ExecutionJobService executions;

  JobsDashboardController(
      JobsDashboardService dashboard,
      JobRunner runner,
      List<ScheduledJob> jobs,
      BackfillService backfills,
      ExecutionJobService executions) {
    this.dashboard = dashboard;
    this.runner = runner;
    this.jobs = jobs.stream().collect(Collectors.toMap(ScheduledJob::name, Function.identity()));
    this.backfills = backfills;
    this.executions = executions;
  }

  @GetMapping("/dashboard")
  JobsDashboard dashboard() {
    return dashboard.dashboard();
  }

  /**
   * Starts whatever the job owes on a virtual thread and returns at once; the dashboard shows the
   * outcome (a run, or a skipped or lock-blocked trigger). 409 if this process is running it.
   */
  @PostMapping("/{name}/run")
  @ResponseStatus(HttpStatus.ACCEPTED)
  Started run(@PathVariable String name) {
    // Refuse before anything starts: never 202 for a run that cannot happen (review #11034).
    if (!runner.executionEnabled()) {
      throw new JobRunner.ExecutionDisabled(name);
    }
    ScheduledJob job = jobs.get(name);
    if (job == null) {
      throw new IllegalArgumentException("unknown job '" + name + "'; known: " + jobs.keySet());
    }
    if (runner.isRunningHere(name)) {
      throw new AlreadyRunning(name + " is already running");
    }
    Thread.ofVirtual()
        .name("job-manual-" + name)
        .start(() -> {
          try {
            runner.run(job, Trigger.MANUAL);
          } catch (RuntimeException e) {
            log.warn("Manual run of {} failed: {}", name, e.getMessage());
          }
        });
    return new Started(name, "STARTED");
  }

  record Started(String job, String result) {}

  @PostMapping("/backfills/{id}/cancel")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void cancelBackfill(@PathVariable long id) {
    backfills.cancel(id);
  }

  /** Cancellation is cooperative: the job stops at its next progress report. */
  @PostMapping("/executions/{id}/cancel")
  CancelRequested cancelExecution(@PathVariable UUID id) {
    return new CancelRequested(id, executions.cancel(id));
  }

  record CancelRequested(UUID id, boolean requested) {}

  static final class AlreadyRunning extends RuntimeException {
    AlreadyRunning(String message) {
      super(message);
    }
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail badRequest(IllegalArgumentException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
  }

  @ExceptionHandler(AlreadyRunning.class)
  ProblemDetail conflict(AlreadyRunning e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
  }

  @ExceptionHandler(JobRunner.ExecutionDisabled.class)
  ProblemDetail executionDisabled(JobRunner.ExecutionDisabled e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
  }
}
