package com.auratrade.paperbroker;

import com.auratrade.marketdata.TradingCalendar;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Records changed holding suggestions once a minute during the session, where prices are live. */
@Component
@ConditionalOnProperty(name = "auratrade.marketdata.upstox.stream.enabled", havingValue = "true")
final class HoldingSuggestionRuntime {
  private static final Logger log = LoggerFactory.getLogger(HoldingSuggestionRuntime.class);

  private final HoldingSuggestionService suggestions;
  private final TradingCalendar calendar;
  private final Clock clock;
  private final ScheduledExecutorService executor =
      Executors.newSingleThreadScheduledExecutor(
          Thread.ofPlatform().daemon().name("holding-suggestions").factory());

  HoldingSuggestionRuntime(
      HoldingSuggestionService suggestions, TradingCalendar calendar, Clock clock) {
    this.suggestions = suggestions;
    this.calendar = calendar;
    this.clock = clock;
  }

  @EventListener(ApplicationReadyEvent.class)
  void start() {
    executor.scheduleWithFixedDelay(this::cycle, 20, 60, TimeUnit.SECONDS);
  }

  private void cycle() {
    try {
      if (calendar.isWithinSession(clock.instant())) {
        int changed = suggestions.record();
        if (changed > 0) {
          log.info("{} holding suggestions changed", changed);
        }
      }
    } catch (RuntimeException failure) {
      log.warn("Holding suggestions could not be worked out", failure);
    }
  }

  @PreDestroy
  void stop() {
    executor.shutdownNow();
  }
}
