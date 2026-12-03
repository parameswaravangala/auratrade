package com.auratrade.paperbroker;

import com.auratrade.marketdata.EodCandleJob;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.autonomy.AutonomySwitches;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.ScheduledJob;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Runs paper trading each evening after the EOD candles (ADR 0024). A session is processed only
 * after the EOD job has completed it (SUCCEEDED or PARTIAL), so the screen never runs on a
 * half-loaded day. Owes every trading day after the last completed one up to that point, processed
 * in date order for every due account; a missed evening is caught up and its proposals simply
 * expire, since nobody approved them.
 */
public class PaperTradingJob implements ScheduledJob {

  static final String NAME = "paper-trading";

  /** Schedule (IST), used by the @Scheduled trigger and the jobs dashboard (ADR 0080). */
  public static final String CRON = "${auratrade.jobs.paper-trading.cron:0 15,45 20-23 * * *}";

  private final PaperTradingService paper;
  private final TradingCalendar calendar;
  private final JobRunRepository runs;
  private final AutonomySwitches autonomy;

  PaperTradingJob(
      PaperTradingService paper,
      TradingCalendar calendar,
      JobRunRepository runs,
      AutonomySwitches autonomy) {
    this.paper = paper;
    this.calendar = calendar;
    this.runs = runs;
    this.autonomy = autonomy;
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public String purpose() {
    return "Fills approved paper orders at the open, then proposes exits and new entries, for each session the EOD job completed.";
  }

  @Override
  public String cron() {
    return CRON;
  }

  @Override
  public String otherTriggers() {
    return "and after the startup catch-up";
  }

  @Override
  public Optional<JobWindow> plan(Optional<LocalDate> lastCompleted) {
    Optional<LocalDate> eodDone = runs.lastCompletedWindowEnd(EodCandleJob.NAME);
    if (eodDone.isEmpty()) {
      return Optional.empty(); // no completed EOD run yet: nothing is safe to process
    }
    LocalDate latest = eodDone.get();
    LocalDate from = lastCompleted.map(calendar::nextTradingDay).orElse(latest);
    if (from.isAfter(latest)) {
      return Optional.empty();
    }
    return Optional.of(new JobWindow(from, latest));
  }

  @Override
  public JobOutcome execute(JobWindow window) {
    int ok = 0;
    StringBuilder detail = new StringBuilder();
    List<LocalDate> days = calendar.tradingDaysBetween(window.from(), window.to());
    for (LocalDate d : days) {
      for (var account : paper.due(d)) {
        var r = paper.process(account.id(), d);
        // ADR 0076: an autonomous account approves its own proposals, inside the usual window.
        int autoApproved =
            autonomy.isAutonomous(account.id()) ? paper.autoApprove(account.id()) : -1;
        ok++;
        detail.append(
            String.format(
                "%s #%d: %d filled, %d unfilled, %d expired, %d exits and %d entries proposed,"
                    + " %d possible corporate actions to review%s%s. ",
                d,
                r.accountId(),
                r.filled(),
                r.unfilled(),
                r.expired(),
                r.exitsProposed(),
                r.entriesProposed(),
                r.reviewsOpened(),
                autoApproved < 0 ? "" : ", " + autoApproved + " approved automatically",
                r.note() == null ? "" : " (" + r.note() + ")"));
      }
    }
    return new JobOutcome(
        ok, 0, detail.isEmpty() ? "no active paper accounts" : detail.toString().trim());
  }
}
