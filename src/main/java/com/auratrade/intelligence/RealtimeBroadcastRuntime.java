package com.auratrade.intelligence;

import com.auratrade.marketdata.LiveQuoteCache;
import com.auratrade.platform.security.AppUserRepository;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Dedicated display-only broadcast loop, separate from strategy and trading job execution. */
@Component
@ConditionalOnProperty(
    name = {"auratrade.realtime.enabled", "auratrade.realtime.broadcast-enabled"},
    havingValue = "true")
final class RealtimeBroadcastRuntime {
  private static final Logger log = LoggerFactory.getLogger(RealtimeBroadcastRuntime.class);

  private final RealtimeDeliveryPool delivery = new RealtimeDeliveryPool();
  private final RealtimePriceBroadcaster broadcaster;
  private final RealtimeConnectionRegistry connections;

  RealtimeDeliveryPool.Metrics metrics() {
    return delivery.metrics();
  }

  int connectionCount() {
    return connections.size();
  }
  private final ScheduledExecutorService executor =
      Executors.newSingleThreadScheduledExecutor(
          Thread.ofPlatform().daemon().name("realtime-prices").factory());

  RealtimeBroadcastRuntime(
      RealtimeConnectionRegistry connections,
      LiveQuoteCache cache,
      Clock clock,
      AppUserRepository users) {
    this.connections = connections;
    broadcaster = new RealtimePriceBroadcaster(connections, cache, clock, users, delivery);
  }

  @PostConstruct
  void start() {
    executor.scheduleWithFixedDelay(this::cycle, 500, 500, TimeUnit.MILLISECONDS);
  }

  private void cycle() {
    try {
      broadcaster.broadcast();
    } catch (RuntimeException failure) {
      log.warn("Realtime price broadcast cycle failed", failure);
    }
  }

  @PreDestroy
  void stop() {
    executor.shutdownNow();
    delivery.close();
  }
}
