package com.auratrade.marketdata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class IntradayCandleAggregatorTest {

  private static final long INSTRUMENT = 42;
  private static final String KEY = "NSE_EQ|INE000000000";

  @Test
  void buildsMinuteAndDerivedThreeMinuteBars() {
    IntradayCandleAggregator aggregator = new IntradayCandleAggregator();
    aggregator.onTick(tick("2026-12-01T03:45:01Z", 100, 100));
    aggregator.onTick(tick("2026-12-01T03:45:20Z", 102, 120));

    List<LiveCandleUpdate> minuteTwo = aggregator.onTick(tick("2026-12-01T03:46:01Z", 101, 130));
    LiveCandleUpdate firstMinute = minuteTwo.getFirst();
    assertEquals(Interval.MINUTE_1, firstMinute.interval());
    assertTrue(firstMinute.completed());
    assertEquals(20, firstMinute.candle().volume());
    assertFalse(firstMinute.volumeComplete());

    aggregator.onTick(tick("2026-12-01T03:47:01Z", 103, 150));
    List<LiveCandleUpdate> minuteFour = aggregator.onTick(tick("2026-12-01T03:48:01Z", 104, 180));
    LiveCandleUpdate threeMinute =
        minuteFour.stream()
            .filter(update -> update.interval() == Interval.MINUTE_3)
            .findFirst()
            .orElseThrow();
    assertTrue(threeMinute.completed());
    assertEquals(100.0, threeMinute.candle().open().doubleValue());
    assertEquals(103.0, threeMinute.candle().close().doubleValue());
    assertEquals(50, threeMinute.candle().volume());
  }

  @Test
  void rejectsOutOfOrderTicks() {
    IntradayCandleAggregator aggregator = new IntradayCandleAggregator();
    aggregator.onTick(tick("2026-12-01T03:45:20Z", 100, 100));
    assertTrue(aggregator.onTick(tick("2026-12-01T03:45:10Z", 95, 90)).isEmpty());
    assertEquals(1, aggregator.outOfOrderTicks(INSTRUMENT));
  }

  private static LiveMarketTick tick(String timestamp, double price, long volume) {
    Instant time = Instant.parse(timestamp);
    return new LiveMarketTick(INSTRUMENT, KEY, time, time, time, price, volume);
  }
}
