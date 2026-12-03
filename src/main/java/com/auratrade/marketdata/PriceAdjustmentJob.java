package com.auratrade.marketdata;

import com.auratrade.platform.jobs.ScheduledJob;
import com.auratrade.platform.time.MarketZones;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Optional;

/**
 * Daily split and bonus detection (ADR 0068), after the EOD candles and before the paper-trading
 * job. Detection always scans the whole history, so only today is ever owed: a missed day is healed
 * by the next run.
 */
public class PriceAdjustmentJob implements ScheduledJob {

  static final String NAME = "price-adjustments";

  /** Schedule (IST), used by the @Scheduled trigger and the jobs dashboard (ADR 0080). */
  public static final String CRON = "${auratrade.jobs.price-adjustments.cron:0 0 20 * * *}";

  private final PriceAdjustmentService service;
  private final Clock clock;

  PriceAdjustmentJob(PriceAdjustmentService service, Clock clock) {
    this.service = service;
    this.clock = clock;
  }

  @Override
  public String name() {
    return NAME;
  }

  @Override
  public String purpose() {
    return "Detects possible splits and bonuses from price gaps, re-syncs the affected share histories and stores adjustment factors.";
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
  public Optional<JobWindow> plan(Optional<LocalDate> lastSucceeded) {
    LocalDate today = LocalDate.now(clock.withZone(MarketZones.IST));
    if (lastSucceeded.isPresent() && !lastSucceeded.get().isBefore(today)) {
      return Optional.empty();
    }
    return Optional.of(new JobWindow(today, today));
  }

  @Override
  public JobOutcome execute(JobWindow window) {
    PriceAdjustmentService.Result r = service.detectAll();
    return new JobOutcome(
        r.shares(),
        r.resyncFailed().size(),
        String.format(
            "%d shares scanned (%s): %s; %d provider checks, re-synced %s, failed %s, %d checks"
                + " left%s",
            r.shares(),
            r.source(),
            r.byStatus(),
            r.providerChecks(),
            r.resynced(),
            r.resyncFailed(),
            r.checksLeft(),
            r.stoppedBecause() == null ? "" : "; stopped: " + r.stoppedBecause()));
  }
}
