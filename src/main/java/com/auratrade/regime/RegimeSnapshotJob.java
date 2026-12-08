package com.auratrade.regime;

import com.auratrade.marketdata.EodCandleJob;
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
import org.springframework.scheduling.annotation.Scheduled;

/** Historical regime recovery. Its original job name preserves the persisted catch-up cursor. */
public class RegimeSnapshotJob implements ScheduledJob {
  public static final String NAME = RegimeSnapshotService.JOB_NAME;
  public static final String CRON = "${auratrade.jobs.regime-snapshot.cron:0 2/5 20-23 * * *}";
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

  /** Recover historical sessions on a schedule separate from the current-session job. */
  @Scheduled(cron = CRON, zone = "Asia/Kolkata")
  public void scheduled() {
    runner.run(this, Trigger.SCHEDULE);
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public String purpose() {
    return "Recovers historical NIFTY regime readings in bounded batches; independent of current readiness.";
  }

  @Override
  public String cron() {
    return CRON;
  }

  @Override
  public Optional<JobWindow> plan(Optional<LocalDate> lastCompleted) {
    Optional<LocalDate> eod = runs.lastCompletedWindowEnd(EodCandleJob.NAME);
    if (eod.isEmpty()) return Optional.empty();
    // Avoid requesting an uncovered next year when no historical work is owed.
    if (lastCompleted.filter(d -> !d.isBefore(eod.get())).isPresent()) return Optional.empty();
    LocalDate firstOwed =
        lastCompleted.map(calendar::nextTradingDay).orElse(LocalDate.of(2019, 1, 1));
    if (firstOwed.isAfter(eod.get())) return Optional.empty();
    List<LocalDate> owed = calendar.tradingDaysBetween(firstOwed, eod.get());
    if (owed.isEmpty()) return Optional.empty();
    int cap = RegimeSnapshotService.MAX_CATCH_UP;
    boolean capped = owed.size() > cap;
    List<LocalDate> batch = capped ? owed.subList(0, cap) : owed;
    String note =
        capped ? (owed.size() - cap) + " regime sessions remain after this 5-session cap" : null;
    return Optional.of(new JobWindow(batch.getFirst(), batch.getLast(), note));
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

}
