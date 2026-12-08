package com.auratrade.intelligence;

import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.time.MarketZones;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Opt-in research scheduler; never submits orders or replays historical sessions. */
@Component
@Profile("!simulation")
@ConditionalOnProperty(
    name = {"auratrade.jobs.enabled", "auratrade.intelligence.intraday.enabled"},
    havingValue = "true")
class IntradayResearchScheduler {
  private static final Logger log = LoggerFactory.getLogger(IntradayResearchScheduler.class);
  private final IntradayRunRecorder recorder;
  private final IntradayRecommendationPublisher publisher;
  private final TradingCalendar calendar;
  private final Clock clock;
  private final IntradayExpiryService expiry;
  private final IntradayInvalidationService invalidation;
  private final IntradayQuoteLifecycle quoteLifecycle;

  IntradayResearchScheduler(
      IntradayRunRecorder recorder,
      IntradayRecommendationPublisher publisher,
      TradingCalendar calendar,
      Clock clock,
      IntradayExpiryService expiry,
      IntradayInvalidationService invalidation,
      IntradayQuoteLifecycle quoteLifecycle) {
    this.recorder = recorder;
    this.publisher = publisher;
    this.calendar = calendar;
    this.clock = clock;
    this.expiry = expiry;
    this.invalidation = invalidation;
    this.quoteLifecycle = quoteLifecycle;
  }

  @Scheduled(fixedDelay = 1000)
  void reconcileQuotes() {
    try {
      int count = quoteLifecycle.reconcile();
      if (count > 0) log.info("Revised {} intraday recommendations from live observations", count);
    } catch (RuntimeException failure) {
      log.error("Intraday quote reconciliation failed", failure);
    }
  }

  // Expiry also runs outside the trading session and after a restart.
  @Scheduled(fixedDelay = 15000)
  void reconcileExpiry() {
    try {
      int invalidated = invalidation.reconcile();
      if (invalidated > 0) log.info("Invalidated {} intraday recommendations", invalidated);
      int count = expiry.reconcile();
      if (count > 0) log.info("Expired {} intraday research recommendations", count);
    } catch (RuntimeException failure) {
      log.error("Intraday expiry reconciliation failed", failure);
    }
  }

  // Allow the asynchronous persistence worker time to commit the previous minute.
  @Scheduled(cron = "20 * 9-15 * * MON-FRI", zone = "Asia/Kolkata")
  void evaluate() {
    Instant now = clock.instant();
    Instant start = now.truncatedTo(ChronoUnit.MINUTES).minusSeconds(60);
    var date = start.atZone(MarketZones.IST).toLocalDate();
    if (!calendar.covers(date.getYear())
        || !calendar.isTradingDay(date)
        || calendar.isSpecialSession(date)
        || !calendar.isWithinSession(start)) {
      return;
    }
    try {
      var runs = recorder.record(start, "UPSTOX_LIVE");
      for (var run : runs) {
        if ("COMPLETED".equals(run.status())) {
          var published = publisher.publish(run.runId());
          log.info(
              "Intraday research {} run {} published {} recommendations",
              run.strategy(),
              run.runId(),
              published.size());
        } else {
          log.info(
              "Intraday research {} run {} has incomplete coverage", run.strategy(), run.runId());
        }
      }
    } catch (RuntimeException failure) {
      log.error("Intraday research evaluation failed for {}", start, failure);
    }
  }
}
