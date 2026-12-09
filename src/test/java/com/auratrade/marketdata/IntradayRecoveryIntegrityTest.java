package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class IntradayRecoveryIntegrityTest {
  private static final Instant OPEN = Instant.parse("2026-12-08T03:45:00Z");

  @Test
  void concurrentNewGapCannotBeClearedByEarlierRecovery() {
    var gaps = new MarketDataGapRegistry();
    gaps.mark(42);
    var first = gaps.nextBatch(1).getFirst();
    gaps.mark(42);
    assertThat(gaps.clear(first)).isFalse();
    assertThat(gaps.snapshot()).containsExactly(42L);
    assertThat(gaps.clear(gaps.nextBatch(1).getFirst())).isTrue();
    assertThat(gaps.size()).isZero();
  }

  @Test
  void failedRequestsRotateInsteadOfStarvingOtherInstruments() {
    var gaps = new MarketDataGapRegistry();
    gaps.markAll(List.of(1L, 2L, 3L));
    assertThat(gaps.nextBatch(2))
        .extracting(MarketDataGapRegistry.Claim::instrumentId)
        .containsExactly(1L, 2L);
    assertThat(gaps.nextBatch(2))
        .extracting(MarketDataGapRegistry.Claim::instrumentId)
        .containsExactly(3L, 1L);
    assertThat(gaps.size()).isEqualTo(3);
  }

  @Test
  void partialDuplicateAndFormingMinuteCannotProveCoverage() {
    var calendar = new TradingCalendar(Set.of(), Set.of(), Set.of(2026));
    var window = IntradayRecoveryWindow.at(calendar, OPEN.plusSeconds(185)).orElseThrow();
    var a = bar(OPEN);
    var b = bar(OPEN.plusSeconds(60));
    var c = bar(OPEN.plusSeconds(120));
    assertThat(window.complete(List.of(a, b, c))).isTrue();
    assertThat(window.complete(List.of(a, c))).isFalse();
    assertThat(window.complete(List.of(a, a, c))).isFalse();
    assertThat(window.complete(List.of())).isFalse();
    assertThat(window.contains(OPEN.plusSeconds(180))).isFalse();
    assertThat(window.contains(OPEN.plusSeconds(1))).isFalse();
    assertThat(window.contains(OPEN.minusSeconds(60))).isFalse();
  }

  @Test
  void noRecoveryWindowOnUnverifiedClosedOrSpecialSessions() {
    var date = LocalDate.of(2026, 12, 8);
    assertThat(
            IntradayRecoveryWindow.at(
                new TradingCalendar(Set.of(), Set.of(), Set.of()), OPEN.plusSeconds(60)))
        .isEmpty();
    assertThat(
            IntradayRecoveryWindow.at(
                new TradingCalendar(Set.of(date), Set.of(), Set.of(2026)), OPEN.plusSeconds(60)))
        .isEmpty();
    assertThat(
            IntradayRecoveryWindow.at(
                new TradingCalendar(Set.of(), Set.of(date), Set.of(2026)), OPEN.plusSeconds(60)))
        .isEmpty();
    assertThat(
            IntradayRecoveryWindow.at(new TradingCalendar(Set.of(), Set.of(), Set.of(2026)), OPEN))
        .isEmpty();
  }

  @Test
  void regularSessionEndsAtVerifiedClose() {
    var calendar = new TradingCalendar(Set.of(), Set.of(), Set.of(2026));
    var window = IntradayRecoveryWindow.at(calendar, OPEN.plusSeconds(3600 * 10)).orElseThrow();
    assertThat(window.until()).isEqualTo(OPEN.plusSeconds(375 * 60L));
  }

  private static Candle bar(Instant ts) {
    return new Candle(ts, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, 100);
  }
}
