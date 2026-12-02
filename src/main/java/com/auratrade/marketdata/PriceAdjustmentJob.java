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
        0,
        String.format(
            "%d shares scanned (%s): %s; %d reviewed rows kept",
            r.shares(), r.source(), r.byStatus(), r.keptReviewed()));
  }
}
