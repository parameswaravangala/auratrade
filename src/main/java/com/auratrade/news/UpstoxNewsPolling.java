package com.auratrade.news;

import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** Runs the same bounded source read while the UI is closed when explicitly enabled. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "auratrade.news.upstox.polling-enabled", havingValue = "true")
class UpstoxNewsPolling {
  private static final Logger log = LoggerFactory.getLogger(UpstoxNewsPolling.class);
  private final UpstoxNewsSource source;

  UpstoxNewsPolling(UpstoxNewsSource source) {
    this.source = source;
  }

  @Scheduled(fixedDelayString = "${auratrade.news.upstox.poll-interval:PT30S}")
  void poll() {
    try {
      source.latest();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    } catch (IOException unavailable) {
      log.warn("Upstox instrument news poll failed: {}", unavailable.getMessage());
    }
  }
}
