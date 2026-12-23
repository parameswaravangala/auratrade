package com.auratrade.paperbroker;

import jakarta.annotation.PreDestroy;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Runs {@link StopAlerts} every 30 seconds where live prices are on. */
@Component
@ConditionalOnProperty(name = "auratrade.marketdata.upstox.stream.enabled", havingValue = "true")
final class StopAlertRuntime {
  private static final Logger log = LoggerFactory.getLogger(StopAlertRuntime.class);

  private final StopAlerts alerts;
  private final ScheduledExecutorService executor =
      Executors.newSingleThreadScheduledExecutor(
          Thread.ofPlatform().daemon().name("stop-alerts").factory());

  StopAlertRuntime(StopAlerts alerts) {
    this.alerts = alerts;
  }

  @EventListener(ApplicationReadyEvent.class)
  void start() {
    executor.scheduleWithFixedDelay(this::cycle, 10, 30, TimeUnit.SECONDS);
  }

  private void cycle() {
    try {
      int sent = alerts.check();
      if (sent > 0) {
        log.warn("{} held shares at or below their stop", sent);
      }
    } catch (RuntimeException failure) {
      log.warn("Held shares could not be checked against their stops", failure);
    }
  }

  @PreDestroy
  void stop() {
    executor.shutdownNow();
  }
}
