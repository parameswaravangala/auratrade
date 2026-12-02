package com.auratrade.marketdata;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * Finds likely splits and bonus issues in raw daily candles (ADR 0068). Pure, no I/O.
 *
 * <p>A session is a candidate when its open is at most {@link #MAX_GAP} of the previous close and
 * the gap is within {@link #TOLERANCE} of a standard ratio (a 1:2 split or 1:1 bonus halves the
 * price, and so on). The close must stay near the same ratio, and volume must rise roughly in
 * proportion, because a split multiplies the share count. Real crashes rarely do both. Gaps that
 * match no standard ratio (demergers, rights issues, crashes) are not adjusted.
 */
public final class SplitDetector {

  static final MathContext MC = MathContext.DECIMAL64;

  /** Only gaps at least this deep are considered: a 1:3 bonus (factor 0.75) is out of scope. */
  static final BigDecimal MAX_GAP = new BigDecimal("0.70");

  static final BigDecimal TOLERANCE = new BigDecimal("0.04");
  static final BigDecimal CLOSE_TOLERANCE = new BigDecimal("0.15");

  /** Median volume after / before must reach this share of the expected 1 / factor. */
  static final BigDecimal VOLUME_SHARE = new BigDecimal("0.75");

  static final int VOLUME_SESSIONS = 20;
  static final int MIN_BEFORE = 10;
  static final int MIN_AFTER = 3;

  /**
   * Standard factors: splits 1:2, 1:5, 1:10, face value 5 to 2; bonuses 1:1, 2:1, 3:1, 4:1, 1:2.
   */
  static final List<Ratio> RATIOS =
      List.of(
          new Ratio("1/2", "a 1:2 split or 1:1 bonus", 1, 2),
          new Ratio("1/3", "a 1:3 split or 2:1 bonus", 1, 3),
          new Ratio("1/4", "a 1:4 split or 3:1 bonus", 1, 4),
          new Ratio("1/5", "a 1:5 split or 4:1 bonus", 1, 5),
          new Ratio("1/10", "a 1:10 split", 1, 10),
          new Ratio("2/3", "a 1:2 bonus", 2, 3),
          new Ratio("2/5", "a face-value split from 5 to 2", 2, 5));

  public record Ratio(String id, String meaning, int numerator, int denominator) {
    public BigDecimal factor() {
      return BigDecimal.valueOf(numerator).divide(BigDecimal.valueOf(denominator), MC);
    }
  }

  public enum Status {
    /** Ratio, close and volume agree: applied by readers. */
    ACTIVE,
    /** Too few sessions after the gap to check volume yet; checked again on the next run. */
    PENDING,
    /** The gap matches a ratio but volume does not confirm it: shown for review, not applied. */
    UNCONFIRMED,
    /** A deep gap that matches no standard ratio (demerger, rights, crash): never applied. */
    UNMATCHED
  }

  /**
   * One deep opening gap. {@code ratio} and {@code volumeRatio} are null when they do not apply.
   * {@code previousDate} and {@code previousClose} are the stored session before the gap, so the
   * provider's history can be compared with ours.
   */
  public record Detection(
      LocalDate exDate,
      LocalDate previousDate,
      BigDecimal previousClose,
      Ratio ratio,
      BigDecimal observedRatio,
      BigDecimal volumeRatio,
      Status status,
      String detail) {}

  private SplitDetector() {}

  /** Every deep opening gap in raw candles (oldest first), classified. */
  public static List<Detection> detect(List<Candle> candles) {
    List<Detection> out = new ArrayList<>();
    for (int i = 1; i < candles.size(); i++) {
      Candle previous = candles.get(i - 1);
      BigDecimal prev = previous.close();
      Candle bar = candles.get(i);
      if (prev.signum() <= 0) continue;
      BigDecimal gap = bar.open().divide(prev, MC);
      if (gap.compareTo(MAX_GAP) > 0) continue;
      String opening =
          "Open at "
              + gap.setScale(3, RoundingMode.HALF_UP).toPlainString()
              + " of the previous close";
      Optional<Ratio> match = match(gap);
      if (match.isEmpty()) {
        out.add(
            unmatched(bar, previous, gap, opening + " matches no standard split or bonus ratio"));
        continue;
      }
      Ratio ratio = match.get();
      BigDecimal factor = ratio.factor();
      BigDecimal closeRatio = bar.close().divide(prev, MC);
      if (relativeError(closeRatio, factor).compareTo(CLOSE_TOLERANCE) > 0) {
        out.add(
            unmatched(
                bar,
                previous,
                gap,
                opening
                    + " matches "
                    + ratio.meaning()
                    + ", but the close at "
                    + closeRatio.setScale(3, RoundingMode.HALF_UP).toPlainString()
                    + " does not"));
        continue;
      }
      long[] before = volumes(candles, Math.max(0, i - VOLUME_SESSIONS), i);
      long[] after = volumes(candles, i, Math.min(candles.size(), i + VOLUME_SESSIONS));
      long medianBefore = before.length < MIN_BEFORE ? 0 : median(before);
      String matched = opening + " matches " + ratio.meaning();
      if (medianBefore <= 0) {
        out.add(
            new Detection(
                bar.tradingDate(),
                previous.tradingDate(),
                prev,
                ratio,
                gap,
                null,
                Status.UNCONFIRMED,
                matched + "; too little volume history before it to confirm"));
        continue;
      }
      if (after.length < MIN_AFTER) {
        out.add(
            new Detection(
                bar.tradingDate(),
                previous.tradingDate(),
                prev,
                ratio,
                gap,
                null,
                Status.PENDING,
                matched + "; only " + after.length + " session(s) since, volume not checked yet"));
        continue;
      }
      BigDecimal volumeRatio =
          BigDecimal.valueOf(median(after)).divide(BigDecimal.valueOf(medianBefore), MC);
      BigDecimal needed = VOLUME_SHARE.divide(factor, MC);
      out.add(
          new Detection(
              bar.tradingDate(),
              previous.tradingDate(),
              prev,
              ratio,
              gap,
              volumeRatio,
              volumeRatio.compareTo(needed) >= 0 ? Status.ACTIVE : Status.UNCONFIRMED,
              matched
                  + "; median volume after/before "
                  + volumeRatio.setScale(2, RoundingMode.HALF_UP).toPlainString()
                  + "x, needs "
                  + needed.setScale(2, RoundingMode.HALF_UP).toPlainString()
                  + "x"));
    }
    return out;
  }

  private static Detection unmatched(Candle bar, Candle previous, BigDecimal gap, String detail) {
    return new Detection(
        bar.tradingDate(),
        previous.tradingDate(),
        previous.close(),
        null,
        gap,
        null,
        Status.UNMATCHED,
        detail);
  }

  /** The standard ratio within tolerance, if exactly one is that close. */
  static Optional<Ratio> match(BigDecimal gap) {
    List<Ratio> near =
        RATIOS.stream()
            .filter(r -> relativeError(gap, r.factor()).compareTo(TOLERANCE) <= 0)
            .toList();
    return near.size() == 1 ? Optional.of(near.get(0)) : Optional.empty();
  }

  private static BigDecimal relativeError(BigDecimal observed, BigDecimal expected) {
    return observed.divide(expected, MC).subtract(BigDecimal.ONE).abs();
  }

  private static long[] volumes(List<Candle> candles, int from, int to) {
    return candles.subList(from, to).stream().mapToLong(Candle::volume).toArray();
  }

  private static long median(long[] values) {
    long[] sorted = values.clone();
    Arrays.sort(sorted);
    int n = sorted.length;
    return n % 2 == 1 ? sorted[n / 2] : (sorted[n / 2 - 1] + sorted[n / 2]) / 2;
  }
}
