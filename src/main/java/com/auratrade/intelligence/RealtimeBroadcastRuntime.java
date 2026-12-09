package com.auratrade.intelligence;

import com.auratrade.marketdata.LiveQuoteCache;
import com.auratrade.paperbroker.AccountAccess;
import com.auratrade.paperbroker.PaperLiveValuationService;
import com.auratrade.platform.security.AppUserRepository;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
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
  private final JdbcClient jdbc;
  private long recommendationVersion = -1L;
  private List<RecommendationActivityController.Activity> recommendationActivity = List.of();
  private long lastRecommendationCheck = Long.MIN_VALUE;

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
      AppUserRepository users,
      JdbcClient jdbc,
      AccountAccess access,
      PaperLiveValuationService valuation) {
    this.connections = connections;
    this.jdbc = jdbc;
    broadcaster =
        new RealtimePriceBroadcaster(connections, cache, clock, users, delivery, access, valuation);
  }

  @PostConstruct
  void start() {
    executor.scheduleWithFixedDelay(this::cycle, 500, 500, TimeUnit.MILLISECONDS);
  }

  private void cycle() {
    try {
      long now = System.nanoTime();
      if (connections.size() > 0
          && (lastRecommendationCheck == Long.MIN_VALUE
              || now - lastRecommendationCheck >= TimeUnit.SECONDS.toNanos(2))) {
        lastRecommendationCheck = now;
        try {
          // Count committed append-only revisions, not sequence IDs (which can commit out of
          // order).
          // This is an invalidation signal, not an outbox delivery acknowledgement.
          long version =
              jdbc.sql("select count(*) from recommendation_outbox").query(Long.class).single();
          if (version != recommendationVersion) {
            recommendationActivity = new RecommendationActivityController(jdbc).activity();
            recommendationVersion = version;
          }
        } catch (RuntimeException failure) {
          log.warn("Recommendation refresh check failed", failure);
        }
      }
      broadcaster.broadcast(recommendationVersion, recommendationActivity);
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
