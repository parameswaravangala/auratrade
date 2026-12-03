package com.auratrade.selection;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class OpportunityDiscoveryQualifyTest {
  private static final BigDecimal MIN = new BigDecimal("60");

  @Test
  void dropsSharesBelowTheMinimumScoreOrWithoutAnyTag() {
    var strong = result("STRONG", "80", null, List.of("volume-expansion"));
    var weak = result("WEAK", "59.99", null, List.of("volume-expansion"));
    var untagged = result("UNTAGGED", "95", null, List.of());

    assertThat(OpportunityDiscoveryService.qualify(List.of(weak, untagged, strong), MIN))
        .extracting(DiscoveryScorer.Result::symbol)
        .containsExactly("STRONG");
  }

  @Test
  void leadershipGoesOnlyToTheTopTenPercentByRelativeStrength() {
    List<DiscoveryScorer.Result> scored = new ArrayList<>();
    // Twenty shares, all outperforming the benchmark: 1% to 20% excess return.
    IntStream.rangeClosed(1, 20)
        .forEach(
            i -> scored.add(result("S" + i, "70", "0." + String.format("%02d", i), List.of())));

    var qualified = OpportunityDiscoveryService.qualify(scored, MIN);

    assertThat(qualified).extracting(DiscoveryScorer.Result::symbol).containsExactly("S19", "S20");
    assertThat(qualified)
        .allSatisfy(
            r -> assertThat(r.strategyPatterns()).containsExactly("relative-strength-leadership"));
  }

  @Test
  void underperformersNeverLeadEvenWhenTheyRankFirst() {
    var a = result("A", "70", "-0.01", List.of());
    var b = result("B", "70", "-0.05", List.of());

    assertThat(OpportunityDiscoveryService.qualify(List.of(a, b), MIN)).isEmpty();
  }

  @Test
  void sortsByScoreThenSymbol() {
    var b = result("B", "70", null, List.of("volume-expansion"));
    var a = result("A", "70", null, List.of("volume-expansion"));
    var top = result("Z", "90", null, List.of("volume-expansion"));

    assertThat(OpportunityDiscoveryService.qualify(List.of(b, a, top), MIN))
        .extracting(DiscoveryScorer.Result::symbol)
        .containsExactly("Z", "A", "B");
  }

  @Test
  void rankingKeepsEveryScoredShareBestFirstWithCrossSectionalTags() {
    var weak = result("WEAK", "20", null, List.of());
    var leader = result("LEADER", "50", "0.30", List.of());
    var top = result("TOP", "90", "0.01", List.of("volume-expansion"));

    var ranked = OpportunityDiscoveryService.rankAll(List.of(weak, leader, top));

    assertThat(ranked)
        .extracting(DiscoveryScorer.Result::symbol)
        .containsExactly("TOP", "LEADER", "WEAK");
    assertThat(ranked.get(1).strategyPatterns()).containsExactly("relative-strength-leadership");
  }

  @Test
  void aStoredRankingQualifiesLikeALivePass() {
    var ranking =
        new OpportunityDiscoveryService.Ranking(
            java.time.LocalDate.parse("2026-12-02"),
            "test",
            3,
            java.util.Map.of("STALE", 1),
            OpportunityDiscoveryService.rankAll(
                List.of(
                    result("A", "70", null, List.of("volume-expansion")),
                    result("B", "65", null, List.of("volume-expansion")),
                    result("C", "40", null, List.of("volume-expansion")))));

    var run = ranking.qualify(MIN, 1);

    assertThat(run.scored()).isEqualTo(3);
    assertThat(run.discovered()).isEqualTo(2);
    assertThat(run.candidates()).extracting(DiscoveryScorer.Result::symbol).containsExactly("A");
  }

  private static DiscoveryScorer.Result result(
      String symbol, String score, String relativeStrength, List<String> patterns) {
    return new DiscoveryScorer.Result(
        symbol.hashCode(),
        symbol,
        symbol,
        new BigDecimal(score),
        patterns,
        List.of(),
        List.of(),
        null,
        null,
        relativeStrength == null ? null : new BigDecimal(relativeStrength),
        null,
        null,
        null);
  }
}
