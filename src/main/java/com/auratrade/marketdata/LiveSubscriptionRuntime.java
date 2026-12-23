package com.auratrade.marketdata;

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

/**
 * Keeps the live feed on the shares the screens show, also when scheduled jobs are off. Display
 * only: it subscribes to prices and starts no job.
 */
@Component
@ConditionalOnProperty(name = "auratrade.marketdata.upstox.stream.enabled", havingValue = "true")
final class LiveSubscriptionRuntime {
  private static final Logger log = LoggerFactory.getLogger(LiveSubscriptionRuntime.class);

  private final Nifty500SubscriptionManager manager;
  private final ScheduledExecutorService executor =
      Executors.newSingleThreadScheduledExecutor(
          Thread.ofPlatform().daemon().name("live-subscriptions").factory());

  LiveSubscriptionRuntime(Nifty500SubscriptionManager manager) {
    this.manager = manager;
  }

  @EventListener(ApplicationReadyEvent.class)
  void start() {
    executor.scheduleWithFixedDelay(this::cycle, 1, 30, TimeUnit.SECONDS);
  }

  private void cycle() {
    try {
      manager.reconcile();
    } catch (RuntimeException failure) {
      log.warn("Live price subscriptions could not be reconciled", failure);
    }
  }

  @PreDestroy
  void stop() {
    executor.shutdownNow();
  }
}
