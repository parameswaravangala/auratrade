package com.auratrade.marketdata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class LiveCandlePersistenceWorkerTest {

  private static final Instant TIME = Instant.parse("2026-12-01T03:45:00Z");

  @Test
  void queuesOnlyCompletedCandlesAndReportsOverflowAsGap() throws Exception {
    CandleRepository repository = Mockito.mock(CandleRepository.class);
    CandleQualityRepository quality = Mockito.mock(CandleQualityRepository.class);
    MarketDataGapRegistry gaps = new MarketDataGapRegistry();
    LiveCandlePersistenceWorker worker =
        new LiveCandlePersistenceWorker(
            repository, quality, gaps, Clock.fixed(TIME, ZoneOffset.UTC), 100, 10);

    worker.onCandle(update(42, false));
    assertEquals(0, worker.queueDepth());

    for (int i = 0; i < 101; i++) {
      worker.onCandle(update(42 + i, true));
    }

    assertEquals(100, worker.queueDepth());
    assertEquals(1, worker.overflowCount());
    assertEquals(1, gaps.size());
    assertEquals("DEGRADED", worker.health().getStatus().getCode());
    gaps.clear(142);
    worker.start();
    try {
      long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
      while (worker.persistedCount() < 100 && System.nanoTime() < deadline) {
        Thread.sleep(10);
      }
      assertEquals(100, worker.persistedCount());
      assertEquals("UP", worker.health().getStatus().getCode());
    } finally {
      worker.stop();
    }
  }

  @Test
  void persistsCompletedCandlesAsynchronouslyInBatches() throws Exception {
    CandleRepository repository = Mockito.mock(CandleRepository.class);
    CandleQualityRepository quality = Mockito.mock(CandleQualityRepository.class);
    MarketDataGapRegistry gaps = new MarketDataGapRegistry();
    LiveCandlePersistenceWorker worker =
        new LiveCandlePersistenceWorker(
            repository, quality, gaps, Clock.fixed(TIME, ZoneOffset.UTC), 100, 10);
    worker.start();
    try {
      worker.onCandle(update(42, true));
      long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
      while (worker.persistedCount() == 0 && System.nanoTime() < deadline) {
        Thread.sleep(10);
      }
      assertEquals(1, worker.persistedCount());
      verify(repository).upsert(eq(42L), eq(Interval.MINUTE_1), eq("UPSTOX_LIVE"), any(), any());
      verify(quality).upsert(eq(42L), eq(Interval.MINUTE_1), eq("UPSTOX_LIVE"), any(), any());
    } finally {
      worker.stop();
    }
  }

  private static LiveCandleUpdate update(long instrumentId, boolean completed) {
    Candle candle =
        new Candle(
            TIME,
            new BigDecimal("100.00"),
            new BigDecimal("101.00"),
            new BigDecimal("99.00"),
            new BigDecimal("100.50"),
            120);
    return new LiveCandleUpdate(instrumentId, Interval.MINUTE_1, candle, completed, true);
  }
}
