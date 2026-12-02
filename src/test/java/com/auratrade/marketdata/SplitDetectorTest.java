package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Synthetic prices only. */
class SplitDetectorTest {

  private static final LocalDate START = LocalDate.of(2025, 1, 1);

  @Test
  void confirmsAOneForFiveSplitWhenVolumeRisesWithIt() {
    List<Candle> bars = series(40, "1000", 100_000, 20, "0.2", 500_000);

    var found = SplitDetector.detect(bars);

    assertThat(found).hasSize(1);
    var d = found.get(0);
    assertThat(d.exDate()).isEqualTo(START.plusDays(20));
    assertThat(d.ratio().id()).isEqualTo("1/5");
    assertThat(d.status()).isEqualTo(SplitDetector.Status.ACTIVE);
    assertThat(d.volumeRatio()).isEqualByComparingTo("5");
  }

  @Test
  void aHalvingWithoutMoreVolumeIsOnlyUnconfirmed() {
    List<Candle> bars = series(40, "500", 100_000, 20, "0.5", 100_000);

    var found = SplitDetector.detect(bars);

    assertThat(found)
        .singleElement()
        .satisfies(d -> {
          assertThat(d.ratio().id()).isEqualTo("1/2");
          assertThat(d.status()).isEqualTo(SplitDetector.Status.UNCONFIRMED);
        });
  }

  @Test
  void aGapMatchingNoStandardRatioIsIgnored() {
    // 0.37 of the previous close: nearest ratios 1/3 (11% away) and 2/5 (7.5% away).
    List<Candle> bars = series(40, "500", 100_000, 20, "0.37", 400_000);

    assertThat(SplitDetector.detect(bars))
        .singleElement()
        .satisfies(d -> {
          assertThat(d.status()).isEqualTo(SplitDetector.Status.UNMATCHED);
          assertThat(d.ratio()).isNull();
          assertThat(d.previousDate()).isEqualTo(START.plusDays(19));
          assertThat(d.previousClose()).isEqualByComparingTo("500");
        });
  }

  @Test
  void aShallowFallIsNeverASplit() {
    List<Candle> bars = series(40, "500", 100_000, 20, "0.75", 400_000);

    assertThat(SplitDetector.detect(bars)).isEmpty();
  }

  @Test
  void aGapThatRecoversByTheCloseIsNotASplit() {
    List<Candle> bars = new ArrayList<>(series(40, "500", 100_000, 20, "0.5", 300_000));
    Candle gapDay = bars.get(20);
    bars.set(
        20,
        new Candle(
            gapDay.ts(),
            gapDay.open(),
            new BigDecimal("480"),
            gapDay.low(),
            new BigDecimal("470"),
            gapDay.volume()));

    // The recovered gap day is unmatched; it is not treated as a split.
    var gap = SplitDetector.detect(bars).get(0);
    assertThat(gap.exDate()).isEqualTo(START.plusDays(20));
    assertThat(gap.status()).isEqualTo(SplitDetector.Status.UNMATCHED);
  }

  @Test
  void aSplitOnTheLastSessionWaitsForVolume() {
    List<Candle> bars = series(21, "500", 100_000, 20, "0.5", 300_000);

    assertThat(SplitDetector.detect(bars))
        .singleElement()
        .satisfies(d -> assertThat(d.status()).isEqualTo(SplitDetector.Status.PENDING));
  }

  @Test
  void ratiosCloseTogetherAreNotGuessed() {
    assertThat(SplitDetector.match(new BigDecimal("0.50"))).isPresent();
    assertThat(SplitDetector.match(new BigDecimal("0.52"))).isPresent();
    assertThat(SplitDetector.match(new BigDecimal("0.55"))).isEmpty();
  }

  /**
   * {@code n} flat sessions at {@code price}; from session {@code at} on, prices are multiplied by
   * {@code ratio} and volume becomes {@code volumeAfter}.
   */
  static List<Candle> series(
      int n, String price, long volume, int at, String ratio, long volumeAfter) {
    List<Candle> out = new ArrayList<>();
    BigDecimal p = new BigDecimal(price);
    BigDecimal after = p.multiply(new BigDecimal(ratio));
    for (int i = 0; i < n; i++) {
      BigDecimal c = i < at ? p : after;
      out.add(Candle.daily(START.plusDays(i), c, c, c, c, i < at ? volume : volumeAfter));
    }
    return out;
  }
}
