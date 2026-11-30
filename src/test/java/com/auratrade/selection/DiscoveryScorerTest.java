package com.auratrade.selection;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DiscoveryScorerTest {

  @Test
  void ranksStrongTrendWithRelativeStrengthAndVolumeWithoutRequiringApprovalGate() {
    Series share = series(1, "LEADER", new BigDecimal("100"), new BigDecimal("0.002"));
    Series benchmark = series(2, "NIFTY 50", new BigDecimal("100"), new BigDecimal("0.0005"));
    var result = DiscoveryScorer.score(share, Optional.of(benchmark)).orElseThrow();

    assertThat(result.discoveryScore()).isBetween(new BigDecimal("60"), new BigDecimal("100"));
    assertThat(result.strategyPatterns())
        .contains("relative-strength-leadership", "volume-expansion", "52w-high-momentum");
    assertThat(result.availableFactors())
        .extracting(DiscoveryScorer.Factor::id)
        .contains(
            "momentum-20d",
            "momentum-60d",
            "trend-alignment",
            "volume-expansion",
            "52w-high-proximity",
            "relative-strength-60d",
            "market-context");
    assertThat(result.unavailableFactors())
        .contains(
            "fundamentals",
            "institutional-flows",
            "company-and-sector-news",
            "historical-event-reaction",
            "sector-relative-strength");
  }

  @Test
  void missingBenchmarkDoesNotInventRelativeStrength() {
    Series share = series(1, "TECHNICAL", new BigDecimal("100"), new BigDecimal("0.001"));
    var result = DiscoveryScorer.score(share, Optional.empty()).orElseThrow();

    assertThat(result.relativeStrength60d()).isNull();
    assertThat(result.availableFactors())
        .extracting(DiscoveryScorer.Factor::id)
        .doesNotContain("relative-strength-60d", "market-context");
    assertThat(result.unavailableFactors()).contains("fundamentals", "institutional-flows");
  }

  private static Series series(long id, String symbol, BigDecimal start, BigDecimal dailyReturn) {
    List<Candle> candles = new ArrayList<>();
    BigDecimal close = start;
    LocalDate date = LocalDate.of(2025, 11, 1);
    for (int i = 0; i < 260; i++) {
      BigDecimal next = close.multiply(BigDecimal.ONE.add(dailyReturn));
      long volume = i == 259 ? 500_000 : 100_000;
      candles.add(Candle.daily(date.plusDays(i), close, next, close, next, volume));
      close = next;
    }
    return new Series(id, symbol, symbol, List.copyOf(candles));
  }
}
