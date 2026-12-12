package com.auratrade.marketdata;

import com.auratrade.platform.jobs.ScheduledJob;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** Plans one bounded historical repair during an off-hours window; never calls the provider. */
public class HistoricalGapJob implements ScheduledJob {

  public static final String CRON = "${auratrade.jobs.historical-gap.cron:0 5,35 0-5 * * *}";

  private final BackfillService backfills;
  private final Clock clock;
  private final LocalDate from;
  private final LocalDate to;
  private final List<String> series;
  private final int limit;
  private final boolean enabled;
  private final int maxItems;

  HistoricalGapJob(
      BackfillService backfills,
      Clock clock,
      LocalDate from,
      LocalDate to,
      List<String> series,
      int limit,
      boolean enabled) {
    this(backfills, clock, from, to, series, limit, enabled, 1);
  }

  HistoricalGapJob(
      BackfillService backfills,
      Clock clock,
      LocalDate from,
      LocalDate to,
      List<String> series,
      int limit,
      boolean enabled,
      int maxItems) {
    this.backfills = backfills;
    this.clock = clock;
    this.from = from;
    this.to = to;
    this.series = List.copyOf(series);
    this.limit = limit;
    this.enabled = enabled;
    this.maxItems = maxItems;
  }

  @Override
  public String name() {
    return "historical-gap";
  }

  @Override
  public String purpose() {
    return "Queues bounded groups of missing daily ranges; historical eligibility is unverified.";
  }

  @Override
  public boolean enabled() {
    return enabled;
  }

  @Override
  public String cron() {
    return CRON;
  }

  @Override
  public Optional<JobWindow> plan(Optional<LocalDate> lastCompleted) {
    if (!enabled || backfills.hasOpenRequest()) return Optional.empty();
    LocalDate today = LocalDate.now(clock.withZone(com.auratrade.platform.time.MarketZones.IST));
    if (!to.isBefore(today)) {
      throw new IllegalArgumentException("historical gap end must be before today");
    }
    return Optional.of(new JobWindow(from, to, null));
  }

  @Override
  public JobOutcome execute(JobWindow window) {
    var queued = backfills.enqueueNextDailyGap(window.from(), window.to(), series, limit, maxItems);
    return queued
        .map(s ->
            new JobOutcome(
                1, 0, "queued historical backfill #" + s.id() + "; items=" + s.pending()))
        .orElseGet(() -> new JobOutcome(0, 0, "no unattempted ranges in bounded scan"));
  }
}
