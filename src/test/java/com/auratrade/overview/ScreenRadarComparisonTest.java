package com.auratrade.overview;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.overview.ScreenRadarComparison.RadarHit;
import com.auratrade.overview.ScreenRadarComparison.ScreenHit;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class ScreenRadarComparisonTest {

  private static final LocalDate DAY = LocalDate.of(2026, 12, 3);

  @Test
  void marksEachListWithItsPlaceInTheOther() {
    var shortlist =
        List.of(
            new ScreenHit("AAA", "Aaa Ltd", new BigDecimal("2.3"), "beat Nifty"),
            new ScreenHit("BBB", "Bbb Ltd", new BigDecimal("1.9"), "beat Nifty"));
    var radar =
        List.of(
            new RadarHit("CCC", "Ccc Ltd", new BigDecimal("100"), List.of("breakout")),
            new RadarHit("DDD", "Ddd Ltd", new BigDecimal("97"), List.of()),
            new RadarHit("BBB", "Bbb Ltd", new BigDecimal("90"), List.of("pullback")));

    var r = ScreenRadarComparison.compare(DAY, "rs", "desc", shortlist, radar, 2);

    assertThat(r.radarQualified()).isEqualTo(3);
    // BBB is on the Radar, but at rank 3, outside the top 2 listed.
    assertThat(r.overlap()).isZero();
    assertThat(r.screenPicks())
        .extracting(
            ScreenRadarComparison.ScreenPick::symbol, ScreenRadarComparison.ScreenPick::radarRank)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("AAA", null),
            org.assertj.core.groups.Tuple.tuple("BBB", 3));
    assertThat(r.screenPicks().get(1).radarTags()).containsExactly("pullback");
    assertThat(r.radarTop())
        .extracting(
            ScreenRadarComparison.RadarPick::symbol, ScreenRadarComparison.RadarPick::screenRank)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("CCC", null),
            org.assertj.core.groups.Tuple.tuple("DDD", null));

    var wider = ScreenRadarComparison.compare(DAY, "rs", "desc", shortlist, radar, 10);
    assertThat(wider.overlap()).isEqualTo(1);
    assertThat(wider.radarTop().get(2).screenRank()).isEqualTo(2);
  }
}
