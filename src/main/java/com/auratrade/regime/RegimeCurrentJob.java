package com.auratrade.regime;

import com.auratrade.marketdata.EodCandleJob;
import com.auratrade.marketdata.RegimeSnapshotRequested;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.jobs.ScheduledJob;
import java.time.LocalDate;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;

/** Evaluates the latest completed EOD session without depending on the historical recovery cursor. */
public class RegimeCurrentJob implements ScheduledJob {
  public static final String NAME = "regime-current";
  public static final String CRON = "${auratrade.jobs.regime-current.cron:0 5/5 20-23 * * *}";
  private static final Logger alerts =
      LoggerFactory.getLogger("com.auratrade.platform.jobs.JobAlerts");
  private final RegimeSnapshotService service;
  private final JobRunRepository runs;
  private final JobRunner runner;

  public RegimeCurrentJob(
      RegimeSnapshotService service, JobRunRepository runs, JobRunner runner) {
    this.service = service;
    this.runs = runs;
    this.runner = runner;
  }

  @Scheduled(cron = CRON, zone = "Asia/Kolkata")
  public void scheduled() {
    runner.run(this, Trigger.SCHEDULE);
  }

  @EventListener
  public void requested(RegimeSnapshotRequested request) {
    runner.run(this, request.trigger());
    if (request.trigger() == Trigger.STARTUP) alertIfLatestNotReady();
  }

  @Scheduled(cron = "0 30 20 * * *", zone = "Asia/Kolkata")
  public void readinessAlert() {
    alertIfLatestNotReady();
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public String purpose() {
    return "Evaluates the latest EOD market regime without waiting for historical recovery.";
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
    return plan(lastCompleted, Trigger.SCHEDULE);
  }

  @Override
  public Optional<JobWindow> plan(Optional<LocalDate> lastCompleted, Trigger trigger) {
    Optional<LocalDate> eod = runs.lastCompletedWindowEnd(EodCandleJob.NAME);
    if (eod.isEmpty()) return Optional.empty();
    LocalDate latest = eod.get();
    // Never use the historical job's cursor. Startup/manual runs also re-read corrected inputs.
    if (trigger != Trigger.SCHEDULE
        || lastCompleted.filter(latest::equals).isEmpty()
        || service.readinessWarning() != null) {
      return Optional.of(new JobWindow(latest, latest));
    }
    return Optional.empty();
  }

  @Override
  public JobOutcome execute(JobWindow window) {
    if (!window.from().equals(window.to()))
      throw new IllegalArgumentException("current regime must evaluate exactly one session");
    int unknown = service.executeCurrentSession(window.to());
    int evaluated = service.listMethodologies().size() - unknown;
    if (unknown > 0) alerts.warn("{} {} has {} UNKNOWN reading(s)", NAME, window.to(), unknown);
    return new JobOutcome(
        evaluated, unknown, "Latest session " + window.to() + "; " + unknown + " UNKNOWN readings");
  }

  public void alertIfLatestNotReady() {
    Optional<LocalDate> latest = runs.lastCompletedWindowEnd(EodCandleJob.NAME);
    if (latest.isEmpty()) {
      alerts.warn(
          "{}: no completed EOD candle session is available; regime snapshot is NOT_COMPUTED",
          NAME);
      return;
    }
    for (var method : service.listMethodologies()) {
      var current =
          service.current(method.id(), method.version(), latest.get(), service.canonicalSource());
      if (!"EVALUATED".equals(current.status())) {
        alerts.warn(
            "{}: latest EOD session {} for {}@{} is {}: {}",
            NAME,
            latest.get(),
            method.id(),
            method.version(),
            current.status(),
            current.reason() == null && current.snapshot() != null
                ? current.snapshot().unknownReason()
                : current.reason());
      }
    }
  }
}
