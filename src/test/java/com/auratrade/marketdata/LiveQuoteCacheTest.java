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
  void carriesThePreviousCloseOnlyForItsOwnInstrument() {
    LiveQuoteCache cache = new LiveQuoteCache(Clock.fixed(NOW, ZoneOffset.UTC));
    cache.onTick(new LiveMarketTick(7, "TEST", NOW, NOW, NOW, 110, 1L));
    cache.onTick(new LiveMarketTick(8, "TEST8", NOW, NOW, NOW, 50, 1L));
    cache.onPreviousClose(new PreviousClose(7, 100));

    assertThat(cache.quotes(List.of(7L)).getFirst().previousClose()).isEqualTo(100);
    assertThat(cache.quotes(List.of(8L)).getFirst().previousClose()).isNull();
  }

  @Test
  void delayedOlderMarketObservationCannotOverwriteNewerPrice() {
    LiveQuoteCache cache = new LiveQuoteCache(Clock.fixed(NOW.plusSeconds(10), ZoneOffset.UTC));
    cache.onTick(new LiveMarketTick(7, "TEST", NOW, NOW, NOW, 125.5, 100L));
    cache.onTick(
        new LiveMarketTick(
            7, "TEST", NOW.minusSeconds(5), NOW.minusSeconds(5), NOW.plusSeconds(2), 120, 90L));

    assertThat(cache.quotes(List.of(7L)).getFirst().lastPrice()).isEqualTo(125.5);
  }

  @Test
  void rejectsFutureAndUnorderedTimestamps() {
    LiveQuoteCache cache = new LiveQuoteCache(Clock.fixed(NOW, ZoneOffset.UTC));
    cache.onTick(
        new LiveMarketTick(
            7, "TEST", NOW.plusSeconds(1), NOW.plusSeconds(1), NOW.plusSeconds(2), 120, 100L));
    cache.onTick(new LiveMarketTick(8, "TEST", NOW, NOW, NOW.minusSeconds(1), 125, 100L));

    assertThat(cache.quotes(List.of(7L, 8L))).isEmpty();
  }

  @Test
  void doesNotReturnUnknownInstruments() {
    LiveQuoteCache cache = new LiveQuoteCache(Clock.fixed(NOW, ZoneOffset.UTC));
    assertThat(cache.quotes(List.of(7L, 8L))).isEmpty();
  }
}
