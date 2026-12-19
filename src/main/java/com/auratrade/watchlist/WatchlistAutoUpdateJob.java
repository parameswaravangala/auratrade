package com.auratrade.watchlist;

import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.paperbroker.PaperScopeGuard;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.ScheduledJob;
import com.auratrade.selection.DiscoveryRankingJob;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Updates autonomous accounts' watchlists from the radar (ADR 0076), for every session the
 * discovery-ranking job has stored since the last run. Does nothing for accounts that are not
 * autonomous, so with the switches off it only records that nothing was due.
 */
public class WatchlistAutoUpdateJob implements ScheduledJob {

  static final String NAME = "watchlist-auto";

  /** Schedule (IST), used by the @Scheduled trigger and the jobs dashboard (ADR 0080). */
  public static final String CRON = "${auratrade.jobs.watchlist-auto.cron:0 20,50 20-23 * * *}";

  private final WatchlistAutoUpdate updates;
  private final TradingCalendar calendar;
  private final JobRunRepository runs;
  private final PaperScopeGuard scopeGuard;

  WatchlistAutoUpdateJob(
      WatchlistAutoUpdate updates,
      TradingCalendar calendar,
      JobRunRepository runs,
      PaperScopeGuard scopeGuard) {
    this.updates = updates;
    this.calendar = calendar;
    this.runs = runs;
    this.scopeGuard = scopeGuard;
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public String purpose() {
    return "For autonomous paper accounts, adds new radar entries to the watchlist and drops its own entries after 10 sessions off the radar.";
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
    if (scopeGuard.scoped()) {
      return Optional
          .empty(); // OM-27: no automatic watchlist changes while the paper-test scope is on
    }
    Optional<LocalDate> ranked = runs.lastCompletedWindowEnd(DiscoveryRankingJob.NAME);
    if (ranked.isEmpty()) {
      return Optional.empty();
    }
    LocalDate latest = ranked.get();
    LocalDate from = lastCompleted.map(calendar::nextTradingDay).orElse(latest);
    return from.isAfter(latest) ? Optional.empty() : Optional.of(new JobWindow(from, latest));
  }

  @Override
  public JobOutcome execute(JobWindow window) {
    StringBuilder detail = new StringBuilder();
    int accounts = 0;
    for (LocalDate d : calendar.tradingDaysBetween(window.from(), window.to())) {
      List<WatchlistAutoUpdate.Result> results = updates.updateAll(d);
      for (WatchlistAutoUpdate.Result r : results) {
        accounts++;
        detail.append(
            String.format(
                "%s #%d: %d added, %d dropped%s. ",
                d,
                r.accountId(),
                r.added(),
                r.dropped(),
                r.note() == null ? "" : " (" + r.note() + ")"));
      }
    }
    return new JobOutcome(
        accounts, 0, detail.isEmpty() ? "no autonomous accounts" : detail.toString().trim());
  }
}
