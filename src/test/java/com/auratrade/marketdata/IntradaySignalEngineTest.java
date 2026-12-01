package com.auratrade.marketdata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

class IntradaySignalEngineTest {
  private static final long INSTRUMENT = 42L;

  @Test
  void emitsOpeningRangeBreakoutOnlyAfterVolumeLookbackAndRangeClose() {
    ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    IntradaySignalEngine engine = new IntradaySignalEngine(events);

    // 09:15-09:29 IST establishes the opening range; 09:30-09:34 builds volume history.
    for (int minute = 0; minute < 20; minute++) {
      double close = minute < 15 ? 100.0 : 100.2;
      double high = minute < 15 ? 101.0 : 100.5;
      engine.onCandle(update(minute, close, high, 100, true));
    }

    engine.onCandle(update(20, 102.0, 102.5, 250, true));

    ArgumentCaptor<IntradaySignal> captor = ArgumentCaptor.forClass(IntradaySignal.class);
    verify(events, org.mockito.Mockito.atLeastOnce()).publishEvent(captor.capture());
    IntradaySignal signal =
        captor.getAllValues().stream()
            .filter(value -> value.type() == IntradaySignal.Type.OPENING_RANGE_BREAKOUT)
            .findFirst()
            .orElseThrow();
    assertEquals(42L, signal.instrumentId());
    assertTrue(signal.relativeVolume() >= 2.5);
    assertTrue(signal.score() >= 65);
  }

  @Test
  void suppressesVolumeSignalsWhenCandleVolumeIsIncomplete() {
    ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    IntradaySignalEngine engine = new IntradaySignalEngine(events);

    for (int minute = 0; minute < 21; minute++) {
      engine.onCandle(update(minute, 102.0, 103.0, 500, false));
    }

    org.mockito.Mockito.verifyNoInteractions(events);
  }

  @Test
  void emitsFailedBreakoutAfterPriceFallsBackBelowRangeAndObservedVwap() {
    ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    IntradaySignalEngine engine = new IntradaySignalEngine(events);
    for (int minute = 0; minute < 20; minute++) {
      engine.onCandle(update(minute, 100.0, minute < 15 ? 101.0 : 100.5, 100, true));
    }
    engine.onCandle(update(20, 102.0, 102.5, 250, true));
    engine.onCandle(update(21, 99.0, 99.5, 250, true));

    ArgumentCaptor<IntradaySignal> captor = ArgumentCaptor.forClass(IntradaySignal.class);
    verify(events, org.mockito.Mockito.atLeast(2)).publishEvent(captor.capture());
    List<IntradaySignal.Type> types =
        captor.getAllValues().stream().map(IntradaySignal::type).toList();
    assertTrue(types.contains(IntradaySignal.Type.OPENING_RANGE_BREAKOUT));
    assertTrue(types.contains(IntradaySignal.Type.FAILED_BREAKOUT));
  }


  @Test
  void doesNotInventOpeningRangeWhenApplicationStartsAfterTheFirstFifteenMinutes() {
    ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    IntradaySignalEngine engine = new IntradaySignalEngine(events);

    // Start at 09:35 IST: there is no trustworthy opening range in this process.
    for (int minute = 20; minute < 45; minute++) {
      double close = minute == 44 ? 103.0 : 100.0;
      engine.onCandle(update(minute, close, close + 0.5, minute == 44 ? 500 : 100, true));
    }

    ArgumentCaptor<IntradaySignal> captor = ArgumentCaptor.forClass(IntradaySignal.class);
    org.mockito.Mockito.verify(events, org.mockito.Mockito.atLeastOnce()).publishEvent(captor.capture());
    assertTrue(
        captor.getAllValues().stream()
            .noneMatch(value -> value.type() == IntradaySignal.Type.OPENING_RANGE_BREAKOUT));
  }

  private static LiveCandleUpdate update(
      int minute, double close, double high, long volume, boolean volumeComplete) {
    Instant time = Instant.parse("2026-12-01T03:45:00Z").plusSeconds(minute * 60L);
    Candle candle =
        new Candle(
            time,
            BigDecimal.valueOf(Math.min(100.0, close)),
            BigDecimal.valueOf(high),
            BigDecimal.valueOf(Math.min(99.0, close)),
            BigDecimal.valueOf(close),
            volume);
    return new LiveCandleUpdate(INSTRUMENT, Interval.MINUTE_1, candle, true, volumeComplete);
  }
}
