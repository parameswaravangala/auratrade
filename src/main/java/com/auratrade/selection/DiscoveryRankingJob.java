package com.auratrade.selection;

import com.auratrade.marketdata.EodCandleJob;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.ScheduledJob;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Ranks and stores discovery once per session (ADR 0071), after the EOD candles and price
 * adjustments and before paper trading. Like the paper job, only sessions the EOD job has completed
 * are owed, so a half-loaded day is never ranked. At most {@code maxCatchUp} sessions are owed (the
 * latest ones): each pass takes minutes, and older sessions can be stored by hand.
 */
public class DiscoveryRankingJob implements ScheduledJob {

  public static final String NAME = "discovery-ranking";

  /** Schedule (IST), used by the @Scheduled trigger and the jobs dashboard (ADR 0080). */
  public static final String CRON = "${auratrade.jobs.discovery-ranking.cron:0 10 20 * * *}";

  private final DiscoveryRankingService rankings;
  private final TradingCalendar calendar;
  private final JobRunRepository runs;
  private final int maxCatchUp;

  DiscoveryRankingJob(
      DiscoveryRankingService rankings,
      TradingCalendar calendar,
      JobRunRepository runs,
      int maxCatchUp) {
    if (maxCatchUp < 1) throw new IllegalArgumentException("max catch-up must be at least 1");
    this.rankings = rankings;
    this.calendar = calendar;
    this.runs = runs;
    this.maxCatchUp = maxCatchUp;
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public String purpose() {
    return "Scores and ranks every share for each session the EOD job completed, and stores the ranking.";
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
    Optional<LocalDate> eodDone = runs.lastCompletedWindowEnd(EodCandleJob.NAME);
    if (eodDone.isEmpty()) {
      return Optional.empty(); // no completed EOD run yet: nothing is safe to rank
    }
    LocalDate latest = eodDone.get();
    LocalDate earliest = latest;
    for (int i = 1; i < maxCatchUp; i++) {
      earliest = calendar.previousTradingDay(earliest);
    }
    LocalDate from = lastCompleted.map(calendar::nextTradingDay).orElse(earliest);
    if (from.isBefore(earliest)) {
      from = earliest;
    }
    if (from.isAfter(latest)) {
      return Optional.empty();
    }
    return Optional.of(new JobWindow(from, latest));
  }

  /** Throws on the first session that cannot be ranked, so the whole window is owed again. */
  @Override
  public JobOutcome execute(JobWindow window) {
    List<LocalDate> days = calendar.tradingDaysBetween(window.from(), window.to());
    StringBuilder detail = new StringBuilder();
    for (LocalDate d : days) {
      var s = rankings.store(d);
      detail.append(
          String.format(
              "%s: %d scored, %d discovered (%s, %d s). ",
              d, s.scored(), s.discovered(), s.source(), s.took().toSeconds()));
    }
    return new JobOutcome(
        days.size(), 0, detail.isEmpty() ? "no trading day in window" : detail.toString().trim());
  }
}
