package com.auratrade.api;

import com.auratrade.marketdata.BackfillService;
import com.auratrade.operations.JobHistory;
import com.auratrade.operations.JobsDashboard;
import com.auratrade.operations.JobsDashboardService;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.jobs.ExecutionJobService;
import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.jobs.ScheduledJob;
import com.auratrade.platform.time.MarketZones;
import java.security.Principal;
import java.time.LocalDate;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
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

  private final AuditLog audit;
  private final JobsDashboardService dashboard;
  private final JobRunner runner;
  private final Map<String, ScheduledJob> jobs;
  private final BackfillService backfills;
  private final ExecutionJobService executions;
  private final JobReruns reruns;

  JobsDashboardController(
      JobsDashboardService dashboard,
      JobRunner runner,
      List<ScheduledJob> jobs,
      BackfillService backfills,
      ExecutionJobService executions,
      AuditLog audit,
      JobReruns reruns) {
    this.audit = audit;
    this.reruns = reruns;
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
   * {@code actions}: who ran, paused or resumed the job in the period, from the audit log. {@code
   * rerun}: whether it can be run again for past dates, and what that does.
   */
  record History(JobHistory history, List<AuditLog.Entry> actions, JobReruns.Option rerun) {}

  record Rerun(LocalDate from, LocalDate to) {}

  record RerunStarted(String message) {}

  /** Runs the job again for past IST dates. 400 if it has none, 409 if it cannot start now. */
  @PostMapping("/{name}/rerun")
  @ResponseStatus(HttpStatus.ACCEPTED)
  RerunStarted rerun(@PathVariable String name, @RequestBody Rerun r, Principal principal) {
    if (r.from() == null || r.to() == null) {
      throw new IllegalArgumentException("Choose both dates.");
    }
    String actor = principal == null ? "system" : principal.getName();
    return new RerunStarted(reruns.start(name, r.from(), r.to(), actor));
  }

  @ExceptionHandler(IllegalStateException.class)
  ProblemDetail notNow(IllegalStateException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
  }

  /** The job's runs and audited actions between two IST dates, both included. */
  @GetMapping("/{name}/history")
  History history(
      @PathVariable String name,
      @RequestParam LocalDate from,
      @RequestParam LocalDate to,
      @RequestParam(required = false) String outcome,
      @RequestParam(defaultValue = "100") int limit) {
    JobHistory history = dashboard.history(name, from, to, outcome, limit);
    return new History(
        history,
        audit.forTarget(
            "JOB",
            name,
            from.atStartOfDay(MarketZones.IST).toInstant(),
            to.plusDays(1).atStartOfDay(MarketZones.IST).toInstant(),
            200),
        JobReruns.option(name));
  }

  /**
   * Starts whatever the job owes on a virtual thread and returns at once; the dashboard shows the
   * outcome (a run, or a skipped or lock-blocked trigger). 409 if this process is running it.
   */
  @PostMapping("/{name}/run")
  @ResponseStatus(HttpStatus.ACCEPTED)
  Started run(@PathVariable String name, Principal principal) {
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
    String actor = principal == null ? "system" : principal.getName();
    String requestId = UUID.randomUUID().toString();
    audit.record(actor, "JOB_RUN_REQUESTED", "JOB", name, null, Map.of("requestId", requestId));
    Thread.ofVirtual()
        .name("job-manual-" + name)
        .start(() -> {
          try {
            JobRunner.Result outcome = runner.run(job, Trigger.MANUAL);
            audit.record(
                actor,
                "JOB_TRIGGER_RESULT",
                "JOB",
                name,
                null,
                Map.of("requestId", requestId, "result", String.valueOf(outcome)));
          } catch (RuntimeException e) {
            audit.record(
                actor,
                "JOB_TRIGGER_ERROR",
                "JOB",
                name,
                null,
                Map.of("requestId", requestId, "error", e.getClass().getSimpleName()));
            log.warn("Manual run of {} failed: {}", name, e.getMessage());
          }
        });
    return new Started(name, "STARTED");
  }

  record Started(String job, String result) {}

  @PostMapping("/backfills/{id}/cancel")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void cancelBackfill(@PathVariable long id, Principal principal) {
    cancellation(
        principal,
        "BACKFILL",
        id,
        () -> {
          backfills.cancel(id);
          return true;
        });
  }

  /** Cancellation is cooperative: the job stops at its next progress report. */
  @PostMapping("/executions/{id}/cancel")
  CancelRequested cancelExecution(@PathVariable UUID id, Principal principal) {
    return new CancelRequested(
        id, cancellation(principal, "EXECUTION", id, () -> executions.cancel(id)));
  }

  private boolean cancellation(
      Principal principal, String type, Object id, java.util.function.BooleanSupplier action) {
    String actor = principal == null ? "system" : principal.getName();
    String requestId = UUID.randomUUID().toString();
    audit.record(actor, "JOB_CANCEL_REQUESTED", type, id, null, Map.of("requestId", requestId));
    boolean accepted;
    try {
      accepted = action.getAsBoolean();
    } catch (RuntimeException e) {
      audit.record(
          actor,
          "JOB_CANCEL_ERROR",
          type,
          id,
          null,
          Map.of("requestId", requestId, "error", e.getClass().getSimpleName()));
      throw e;
    }
    audit.record(
        actor,
        "JOB_CANCEL_RESULT",
        type,
        id,
        null,
        Map.of("requestId", requestId, "accepted", accepted));
    return accepted;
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
