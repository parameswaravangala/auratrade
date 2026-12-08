package com.auratrade.intelligence;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Opt-in in-app research alerts; no email, external notification or execution transport. */
@Component
@Profile("!simulation")
@ConditionalOnProperty(
    name = {"auratrade.jobs.enabled", "auratrade.intelligence.recommendation-alerts.enabled"},
    havingValue = "true")
final class RecommendationInboxRuntime {
  private static final Logger log = LoggerFactory.getLogger(RecommendationInboxRuntime.class);
  private final RecommendationEventDispatcher dispatcher;

  RecommendationInboxRuntime(JdbcClient jdbc) {
    dispatcher =
        new RecommendationEventDispatcher(
            new RecommendationOutboxQueue(jdbc), new RecommendationInboxSink(jdbc));
  }

  @Scheduled(fixedDelay = 2000)
  void deliver() {
    try {
      var result = dispatcher.dispatch(50, 60);
      if (result.retried() > 0 || result.leaseLost() > 0) {
        log.warn("Recommendation inbox delivery requires retry: {}", result);
      }
    } catch (RuntimeException failure) {
      log.error("Recommendation inbox dispatch failed", failure);
    }
  }
}
