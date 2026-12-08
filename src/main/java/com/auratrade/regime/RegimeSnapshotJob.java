package com.auratrade.regime;

import com.auratrade.marketdata.EodCandleJob;
import com.auratrade.marketdata.RegimeSnapshotRequested;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.jobs.ScheduledJob;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;

/** EOD-only regime snapshot job, ordered after candles/adjustments and before discovery ranking. */
public class RegimeSnapshotJob implements ScheduledJob {
  public static final String NAME = RegimeSnapshotService.JOB_NAME;
  public static final String CRON = "${auratrade.jobs.regime-snapshot.cron:0 5/5 20-23 * * *}";
  private static final Logger alerts =
      LoggerFactory.getLogger("com.auratrade.platform.jobs.JobAlerts");
  private final RegimeSnapshotService service;
  private final TradingCalendar calendar;
  private final JobRunRepository runs;
  private final JobRunner runner;

  public RegimeSnapshotJob(
      RegimeSnapshotService service,
      TradingCalendar calendar,
      JobRunRepository runs,
      JobRunner runner) {
    this.service = service;
    this.calendar = calendar;
    this.runs = runs;
    this.runner = runner;
  }

  /**
   * Runs on schedule; market-data startup catch-up reaches this job through a synchronous event.
   */
  @Scheduled(cron = CRON, zone = "Asia/Kolkata")
  public void scheduled() {
    runner.run(this, Trigger.SCHEDULE);
  }

  @EventListener
  public void requested(RegimeSnapshotRequested request) {
    runner.run(this, request.trigger());
    if (request.trigger() == Trigger.STARTUP) alertIfLatestNotReady();
  }

  /** Raise an operations alert when the latest EOD session is not ready by 20:30 IST. */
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
    return "Computes immutable, provider-specific NIFTY regime readings for completed EOD sessions.";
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
    Optional<LocalDate> eod = runs.lastCompletedWindowEnd(EodCandleJob.NAME);
    if (eod.isEmpty()) return Optional.empty();
    LocalDate firstOwed =
        lastCompleted.map(calendar::nextTradingDay).orElse(LocalDate.of(2019, 1, 1));
    if (firstOwed.isAfter(eod.get())) {
      // A stored UNKNOWN with missing inputs is not proof that the session is ready.
      // Revisit only the latest EOD session; the service deduplicates unchanged input hashes.
      if (lastCompleted.filter(eod.get()::equals).isPresent()
          && service.listMethodologies().stream()
              .anyMatch(method ->
                  needsInputRecovery(
                      service.current(
                          method.id(), method.version(), eod.get(), service.canonicalSource())))) {
        return Optional.of(new JobWindow(eod.get(), eod.get()));
      }
      return Optional.empty();
    }
    List<LocalDate> owed = calendar.tradingDaysBetween(firstOwed, eod.get());
    if (owed.isEmpty()) return Optional.empty();
    int cap = RegimeSnapshotService.MAX_CATCH_UP;
    boolean capped = owed.size() > cap;
    List<LocalDate> batch = capped ? owed.subList(0, cap) : owed;
    String note =
        capped ? (owed.size() - cap) + " regime sessions remain after this 5-session cap" : null;
    return Optional.of(new JobWindow(batch.getFirst(), batch.getLast(), note));
  }

  static boolean needsInputRecovery(RegimeSnapshotService.Current current) {
    return "UNKNOWN".equals(current.status())
        && current.snapshot() != null
        && !current.snapshot().complete();
  }

  @Override
  public JobOutcome execute(JobWindow window) {
    List<LocalDate> sessions = calendar.tradingDaysBetween(window.from(), window.to());
    int unknown = 0;
    for (LocalDate session : sessions) {
      int sessionUnknown = service.executeScheduledSession(session);
      unknown += sessionUnknown;
      if (sessionUnknown > 0)
        alerts.warn("{} {} produced {} UNKNOWN reading(s)", NAME, session, sessionUnknown);
    }
    return new JobOutcome(
        sessions.size() * service.listMethodologies().size(),
        0,
        sessions.size() + " sessions stored; " + unknown + " UNKNOWN readings");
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
