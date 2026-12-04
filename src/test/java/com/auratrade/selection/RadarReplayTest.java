package com.auratrade.selection;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.screener.Screen;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class RadarReplayTest {

  private static DiscoveryScorer.Result result(
      long id, String symbol, String score, String rs, List<String> tags) {
    return new DiscoveryScorer.Result(
        id,
        symbol,
        symbol,
        new BigDecimal(score),
        tags,
        List.of(),
        List.of(),
        null,
        null,
        rs == null ? null : new BigDecimal(rs),
        null,
        null,
        null);
  }

  private static List<String> select(List<DiscoveryScorer.Result> scored, int keep) {
    List<Screen.Hit> hits = scored.stream().map(RadarReplay::hit).toList();
    double[] strengths =
        hits.stream()
            .map(RadarReplay::relativeStrength)
            .flatMap(java.util.Optional::stream)
            .mapToDouble(BigDecimal::doubleValue)
            .toArray();
    List<Screen.Hit> candidates = hits.stream().filter(RadarReplay::candidate).toList();
    return RadarReplay.selectDay(candidates, RadarReplay.leaderCutoff(strengths), keep).stream()
        .map(Screen.Hit::symbol)
        .toList();
  }

  @Test
  void anUntaggedShareQualifiesOnlyInTheTopTenthByRelativeStrength() {
    List<DiscoveryScorer.Result> scored = new ArrayList<>();
    // 20 shares with relative strength 0.01 to 0.20: the top 10% are the best two.
    for (int i = 1; i <= 20; i++) {
      scored.add(result(i, "S" + i, "70", String.valueOf(i / 100.0), List.of()));
    }
    scored.add(result(21, "TAGGED", "65", "-0.05", List.of("pullback-continuation")));
    scored.add(result(22, "LOW", "59.99", "0.50", List.of("momentum-breakout")));

    // LOW is the strongest but scores under 60; TAGGED needs no relative strength.
    assertThat(select(scored, 10)).containsExactly("S19", "S20", "TAGGED");
    assertThat(select(scored, 2)).containsExactly("S19", "S20");
  }

  @Test
  void matchesTheLiveRankingOnRandomDays() {
    Random random = new Random(42);
    for (int day = 0; day < 200; day++) {
      List<DiscoveryScorer.Result> scored = new ArrayList<>();
      int n = 1 + random.nextInt(60);
      for (int i = 0; i < n; i++) {
        String rs =
            random.nextInt(8) == 0
                ? null
                : BigDecimal.valueOf(random.nextInt(2001) - 1000, 3).toPlainString();
        List<String> tags =
            random.nextInt(3) == 0 ? List.of("momentum-breakout") : List.<String>of();
        String score = BigDecimal.valueOf(4000 + random.nextInt(6001), 2).toPlainString();
        scored.add(result(i, "S" + String.format("%03d", i), score, rs, tags));
      }
      List<String> live =
          OpportunityDiscoveryService.qualify(scored, OpportunityDiscoveryService.DEFAULT_MIN_SCORE)
              .stream()
              .map(DiscoveryScorer.Result::symbol)
              .limit(30)
              .toList();
      assertThat(select(scored, 30)).as("day %d", day).isEqualTo(live);
    }
  }
}
