package com.auratrade.selection;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.screener.Screen;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DiscoveryTagScreensTest {

  @Test
  void hasTheControlFirstAndOneScreenPerTag() {
    assertThat(DiscoveryTagScreens.all())
        .extracting(Screen::name)
        .containsExactly(
            "all-eligible",
            "momentum-breakout",
            "pullback-continuation",
            "relative-strength-leadership",
            "volume-expansion",
            "52w-high-momentum",
            "potential-trend-reversal");
    assertThat(DiscoveryTagScreens.all())
        .allSatisfy(s -> {
          assertThat(s.lookback()).isEqualTo(253);
          assertThat(s.needsBenchmark()).isTrue();
        });
  }

  @Test
  void tagScreensMatchExactlyWhenTheScorerTagsTheShare() {
    Series leader = series(1, "LEADER", new BigDecimal("0.002"), 500_000);
    Series bench = series(2, "NIFTY 50", new BigDecimal("0.0005"), 100_000);
    var context = new Screen.Context(leader.lastDate(), Optional.of(bench));
    var result = DiscoveryScorer.score(leader, Optional.of(bench)).orElseThrow();

    for (Screen screen : DiscoveryTagScreens.all()) {
      var hit = screen.evaluate(leader, context);
      switch (screen.name()) {
        case "all-eligible" ->
            assertThat(hit.orElseThrow().score()).isEqualByComparingTo(result.discoveryScore());
        case "relative-strength-leadership" ->
            assertThat(hit.orElseThrow().score())
                .isEqualByComparingTo(result.relativeStrength60d());
        default ->
            assertThat(hit.isPresent())
                .as(screen.name())
                .isEqualTo(result.strategyPatterns().contains(screen.name()));
      }
    }
    assertThat(result.strategyPatterns()).contains("momentum-breakout");
  }

  @Test
  void aShortWindowMatchesNothing() {
    Series share = series(1, "NEW", new BigDecimal("0.002"), 500_000);
    Series shortShare =
        new Series(1, "NEW", "NEW", share.candles().subList(share.candles().size() - 100, 260));
    var context = new Screen.Context(shortShare.lastDate(), Optional.empty());

    assertThat(DiscoveryTagScreens.all())
        .allSatisfy(s -> assertThat(s.evaluate(shortShare, context)).isEmpty());
  }

  private static Series series(long id, String symbol, BigDecimal dailyReturn, long lastVolume) {
    List<Candle> candles = new ArrayList<>();
    BigDecimal close = new BigDecimal("100");
    LocalDate date = LocalDate.of(2025, 11, 1);
    for (int i = 0; i < 260; i++) {
      BigDecimal next = close.multiply(BigDecimal.ONE.add(dailyReturn));
      long volume = i == 259 ? lastVolume : 100_000;
      candles.add(Candle.daily(date.plusDays(i), close, next, close, next, volume));
      close = next;
    }
    return new Series(id, symbol, symbol, List.copyOf(candles));
  }
}
