package com.auratrade.marketdata;

import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Emits an operator warning when session freshness becomes degraded or unavailable. */
@Component
@ConditionalOnProperty(name = "auratrade.jobs.enabled", havingValue = "true")
final class DataFreshnessAlerts {
  private static final Logger log = LoggerFactory.getLogger(DataFreshnessAlerts.class);
  private final DataFreshnessService freshness;
  private AlertState previous;

  DataFreshnessAlerts(DataFreshnessService freshness) {
    this.freshness = freshness;
  }

  @Scheduled(fixedDelayString = "${auratrade.jobs.freshness-alert-interval:PT15M}")
  synchronized void check() {
    try {
      var report = freshness.freshness();
      int laggingShares = report.shares().total() - report.shares().current();
      long laggingBenchmarks =
          report.benchmarks().stream()
              .filter(lag -> lag.sessionsBehind() == null || lag.sessionsBehind() > 0)
              .count();
      boolean degraded = laggingShares > 0 || laggingBenchmarks > 0;
      var current = new AlertState(report.expectedSession(), degraded ? "STALE" : "CURRENT");
      if (degraded && !current.equals(previous)) {
        log.atWarn()
            .addKeyValue("expectedSession", report.expectedSession())
            .addKeyValue("source", report.source())
            .addKeyValue("laggingShares", laggingShares)
            .addKeyValue("missingShares", report.shares().noData())
            .addKeyValue("laggingBenchmarks", laggingBenchmarks)
            .log("Market data freshness degraded");
      } else if (!degraded && previous != null && !"CURRENT".equals(previous.status())) {
        log.info("Market data freshness recovered for {}", report.expectedSession());
      }
      previous = current;
    } catch (CalendarNotCoveredException
        | DataFreshnessService.NoInstrumentsException unavailable) {
      var current = new AlertState(null, unavailable.getClass().getSimpleName());
      if (!current.equals(previous)) {
        log.warn("Market data freshness unavailable: {}", unavailable.getMessage());
      }
      previous = current;
    }
  }

  private record AlertState(LocalDate session, String status) {}
}
