package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class LiveQuoteCacheTest {
  private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

  @Test
  void keepsNewestReceivedTickAndMarksOldQuotesStale() {
    LiveQuoteCache cache = new LiveQuoteCache(Clock.fixed(NOW.plusSeconds(31), ZoneOffset.UTC));
    cache.onTick(new LiveMarketTick(7, "NSE_EQ|INE000A01001", NOW, NOW, NOW, 125.5, 10_000L));
    cache.onTick(
        new LiveMarketTick(
            7,
            "NSE_EQ|INE000A01001",
            NOW.minusSeconds(1),
            NOW.minusSeconds(1),
            NOW.minusSeconds(1),
            124.5,
            9_000L));

    var quote = cache.quotes(List.of(7L)).getFirst();
    assertThat(quote.lastPrice()).isEqualTo(125.5);
    assertThat(quote.cumulativeVolume()).isEqualTo(10_000L);
    assertThat(quote.ageMs()).isEqualTo(31_000);
    assertThat(quote.stale()).isTrue();
  }

  @Test
  void doesNotReturnUnknownInstruments() {
    LiveQuoteCache cache = new LiveQuoteCache(Clock.fixed(NOW, ZoneOffset.UTC));
    assertThat(cache.quotes(List.of(7L, 8L))).isEmpty();
  }
}
