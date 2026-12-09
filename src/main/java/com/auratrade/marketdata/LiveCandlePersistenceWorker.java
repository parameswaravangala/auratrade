package com.auratrade.marketdata;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Bounded asynchronous completed-candle writer. A failed batch remains owned by the worker and is
 * retried; the producer never blocks on JDBC. Queue overflow is explicit and schedules REST repair.
 */
@Component
public final class LiveCandlePersistenceWorker implements SmartLifecycle, HealthIndicator {
  private static final Logger log = LoggerFactory.getLogger(LiveCandlePersistenceWorker.class);
  private static final String SOURCE = "UPSTOX_LIVE";

  private final CandleRepository candles;
  private final CandleQualityRepository quality;
  private final MarketDataGapRegistry gaps;
  private final Clock clock;
  private final ArrayBlockingQueue<LiveCandleUpdate> queue;
  private final int batchSize;
  private final AtomicBoolean running = new AtomicBoolean();
  private final AtomicLong persisted = new AtomicLong();
  private final AtomicLong failures = new AtomicLong();
  private final AtomicLong overflows = new AtomicLong();
  private final AtomicInteger inFlight = new AtomicInteger();
  private final AtomicBoolean persistenceBlocked = new AtomicBoolean();
  private volatile Instant lastPersistedAt;
  private volatile String lastPersistenceError;
  private volatile Thread worker;

  public LiveCandlePersistenceWorker(
      CandleRepository candles,
      CandleQualityRepository quality,
      MarketDataGapRegistry gaps,
      Clock clock,
      @Value("${auratrade.marketdata.persistence.queue-capacity:20000}") int capacity,
      @Value("${auratrade.marketdata.persistence.batch-size:250}") int batchSize) {
    if (capacity < 100 || batchSize < 1 || batchSize > capacity) {
      throw new IllegalArgumentException("Invalid live candle persistence queue/batch sizing");
    }
    this.candles = candles;
    this.quality = quality;
    this.gaps = gaps;
    this.clock = clock;
    this.queue = new ArrayBlockingQueue<>(capacity);
    this.batchSize = batchSize;
  }

  @EventListener
  public void onCandle(LiveCandleUpdate update) {
    if (!update.completed() || update.origin() != LiveCandleUpdate.Origin.LIVE) return;
    if (!queue.offer(update)) {
      overflows.incrementAndGet();
      gaps.mark(update.instrumentId());
      log.error(
          "Live candle persistence queue full; marked instrument {} for REST reconciliation",
          update.instrumentId());
    }
  }

  @Override
  public void start() {
    if (running.compareAndSet(false, true)) {
      worker = Thread.ofPlatform().daemon().name("live-candle-persistence").start(this::run);
    }
  }

  private void run() {
    while (running.get() || !queue.isEmpty()) {
      try {
        LiveCandleUpdate first = queue.poll(250, TimeUnit.MILLISECONDS);
        if (first == null) continue;
        List<LiveCandleUpdate> batch = new ArrayList<>(batchSize);
        batch.add(first);
        queue.drainTo(batch, batchSize - 1);
        inFlight.set(batch.size());
        persistWithRetry(batch);
        if (!persistenceBlocked.get()) inFlight.set(0);
      } catch (InterruptedException interrupted) {
        if (!running.get() && queue.isEmpty()) break;
        // Do not abandon queued candles merely because shutdown was requested.
      }
    }
  }

  private void persistWithRetry(List<LiveCandleUpdate> batch) {
    long delayMillis = 250;
    while (true) {
      try {
        Map<SeriesKey, List<LiveCandleUpdate>> grouped = new LinkedHashMap<>();
        for (LiveCandleUpdate update : batch) {
          grouped
              .computeIfAbsent(
                  new SeriesKey(update.instrumentId(), update.interval()),
                  ignored -> new ArrayList<>())
              .add(update);
        }
        grouped.forEach((key, values) -> {
          Instant recordedAt = clock.instant();
          candles.upsert(
              key.instrumentId(),
              key.interval(),
              SOURCE,
              values.stream().map(LiveCandleUpdate::candle).toList(),
              recordedAt);
          quality.upsert(key.instrumentId(), key.interval(), SOURCE, values, recordedAt);
        });
        persisted.addAndGet(batch.size());
        lastPersistedAt = clock.instant();
        lastPersistenceError = null;
        persistenceBlocked.set(false);
        return;
      } catch (RuntimeException failure) {
        failures.incrementAndGet();
        lastPersistenceError = failure.getClass().getSimpleName() + " (details omitted)";
        persistenceBlocked.set(true);
        log.error(
            "Unable to persist {} completed live candles; retrying same batch in {} ms",
            batch.size(),
            delayMillis,
            failure);
        try {
          Thread.sleep(delayMillis);
        } catch (InterruptedException interrupted) {
          if (!running.get()) {
            log.warn(
                "Shutdown requested while {} completed candles are in-flight; retaining batch and retrying",
                batch.size());
          }
        }
        delayMillis = Math.min(delayMillis * 2, Duration.ofSeconds(30).toMillis());
      }
    }
  }

  @Override
  public void stop() {
    running.set(false);
    Thread current = worker;
    if (current != null) {
      try {
        current.join(10_000);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      }
      if (current.isAlive()) {
        log.error(
            "Persistence worker has not drained within the shutdown grace period; it was not interrupted to avoid discarding the in-flight batch. queue depth={} (restart REST reconciliation remains required)",
            queue.size());
      }
    }
  }

  @Override
  public void stop(Runnable callback) {
    stop();
    callback.run();
  }

  @Override
  public boolean isRunning() {
    return running.get();
  }

  @Override
  public boolean isAutoStartup() {
    return true;
  }

  @Override
  public int getPhase() {
    return Integer.MAX_VALUE - 100;
  }

  public int queueDepth() {
    return queue.size();
  }

  public int queueCapacity() {
    return queue.size() + queue.remainingCapacity();
  }

  public long persistedCount() {
    return persisted.get();
  }

  public long failureCount() {
    return failures.get();
  }

  public long overflowCount() {
    return overflows.get();
  }

  public int inFlightCount() {
    return inFlight.get();
  }

  /**
   * Operational snapshot; queue depth and counters are process-local, not durable across restarts.
   */
  public PersistenceStatus status() {
    return new PersistenceStatus(
        running.get(),
        queue.size(),
        queueCapacity(),
        inFlight.get(),
        persisted.get(),
        failures.get(),
        overflows.get(),
        persistenceBlocked.get(),
        lastPersistedAt,
        lastPersistenceError);
  }

  public record PersistenceStatus(
      boolean running,
      int queueDepth,
      int queueCapacity,
      int inFlight,
      long persistedCount,
      long failureCount,
      long overflowCount,
      boolean blocked,
      Instant lastPersistedAt,
      String lastError) {}

  @Override
  public Health health() {
    if (persistenceBlocked.get() || gaps.size() > 0 || queue.remainingCapacity() == 0) {
      return Health.status("DEGRADED")
          .withDetail("queueDepth", queue.size())
          .withDetail("queueCapacity", queueCapacity())
          .withDetail("inFlight", inFlight.get())
          .withDetail("persisted", persisted.get())
          .withDetail("failures", failures.get())
          .withDetail("overflows", overflows.get())
          .withDetail("instrumentsAwaitingRecovery", gaps.size())
          .build();
    }
    return Health.up()
        .withDetail("queueDepth", queue.size())
        .withDetail("persisted", persisted.get())
        .build();
  }

  private record SeriesKey(long instrumentId, Interval interval) {}
}
