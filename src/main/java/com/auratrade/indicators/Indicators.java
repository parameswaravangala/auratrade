package com.auratrade.indicators;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Technical indicators over a price series, oldest value first. Pure functions with BigDecimal
 * arithmetic (DECIMAL64 for divisions); no I/O. Each returns empty when the series is too short,
 * never a guessed value. Conventions are the common textbook ones and are stated per method.
 */
public final class Indicators {

  public static final MathContext MC = MathContext.DECIMAL64;
  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

  /**
   * Results shared inside {@link #sharingResults}, per thread. Only a cache: every memoised method
   * is a pure function of its arguments, the key compares the input values with {@code equals}
   * (value and scale), and the cached results are immutable, so a hit returns exactly what a fresh
   * computation would.
   */
  private static final ThreadLocal<Map<MemoKey, Object>> SHARED = new ThreadLocal<>();

  private record MemoKey(String method, int n, List<BigDecimal> values) {}

  private Indicators() {}

  /**
   * Runs {@code body} with the results of {@link #ema} and the swing methods shared between calls
   * on the same thread that receive equal values, then forgets them. For callers that evaluate the
   * same candle window several times, for example one strategy at several parameter settings.
   * Results are identical with or without it; only the time differs. Nested calls join the
   * outermost scope.
   */
  public static <T> T sharingResults(Supplier<T> body) {
    if (SHARED.get() != null) {
      return body.get();
    }
    SHARED.set(new HashMap<>());
    try {
      return body.get();
    } finally {
      SHARED.remove();
    }
  }

  @SuppressWarnings("unchecked")
  private static <T> T shared(String method, int n, List<BigDecimal> values, Supplier<T> compute) {
    Map<MemoKey, Object> memo = SHARED.get();
    if (memo == null) {
      return compute.get();
    }
    MemoKey key = new MemoKey(method, n, List.copyOf(values));
    Object hit = memo.get(key);
    if (hit == null) {
      hit = compute.get();
      memo.put(key, hit);
    }
    return (T) hit;
  }

  /** Simple moving average of the last {@code n} values. */
  public static Optional<BigDecimal> sma(List<BigDecimal> values, int n) {
    if (n <= 0 || values.size() < n) {
      return Optional.empty();
    }
    BigDecimal sum = BigDecimal.ZERO;
    for (BigDecimal v : values.subList(values.size() - n, values.size())) {
      sum = sum.add(v);
    }
    return Optional.of(sum.divide(BigDecimal.valueOf(n), MC));
  }

  /**
   * Exponential moving average, seeded with the SMA of the first {@code n} values, smoothing 2 / (n
   * + 1). Needs at least {@code n} values.
   */
  public static Optional<BigDecimal> ema(List<BigDecimal> values, int n) {
    if (n <= 0 || values.size() < n) {
      return Optional.empty();
    }
    return shared("ema", n, values, () -> computeEma(values, n));
  }

  private static Optional<BigDecimal> computeEma(List<BigDecimal> values, int n) {
    BigDecimal k = BigDecimal.valueOf(2).divide(BigDecimal.valueOf(n + 1L), MC);
    BigDecimal ema = sma(values.subList(0, n), n).orElseThrow();
    for (BigDecimal v : values.subList(n, values.size())) {
      ema = v.subtract(ema).multiply(k, MC).add(ema, MC);
    }
    return Optional.of(ema);
  }

  /**
   * Relative Strength Index with Wilder's smoothing: the first average gain and loss are simple
   * averages over {@code n} changes, then avg = (prev * (n - 1) + current) / n. Needs n + 1 values.
   * Returns 100 when there are no losses.
   */
  public static Optional<BigDecimal> rsi(List<BigDecimal> closes, int n) {
    if (n <= 0 || closes.size() < n + 1) {
      return Optional.empty();
    }
    BigDecimal gain = BigDecimal.ZERO;
    BigDecimal loss = BigDecimal.ZERO;
    for (int i = 1; i <= n; i++) {
      BigDecimal change = closes.get(i).subtract(closes.get(i - 1));
      if (change.signum() > 0) {
        gain = gain.add(change);
      } else {
        loss = loss.add(change.negate());
      }
    }
    BigDecimal bn = BigDecimal.valueOf(n);
    BigDecimal avgGain = gain.divide(bn, MC);
    BigDecimal avgLoss = loss.divide(bn, MC);
    BigDecimal nMinus1 = BigDecimal.valueOf(n - 1L);
    for (int i = n + 1; i < closes.size(); i++) {
      BigDecimal change = closes.get(i).subtract(closes.get(i - 1));
      BigDecimal g = change.signum() > 0 ? change : BigDecimal.ZERO;
      BigDecimal l = change.signum() < 0 ? change.negate() : BigDecimal.ZERO;
      avgGain = avgGain.multiply(nMinus1).add(g).divide(bn, MC);
      avgLoss = avgLoss.multiply(nMinus1).add(l).divide(bn, MC);
    }
    if (avgLoss.signum() == 0) {
      return Optional.of(HUNDRED);
    }
    BigDecimal rs = avgGain.divide(avgLoss, MC);
    return Optional.of(HUNDRED.subtract(HUNDRED.divide(BigDecimal.ONE.add(rs), MC)));
  }

  /**
   * Average True Range with Wilder's smoothing. True range = max(high - low, |high - previous
   * close|, |low - previous close|). Needs n + 1 bars.
   */
  public static Optional<BigDecimal> atr(
      List<BigDecimal> highs, List<BigDecimal> lows, List<BigDecimal> closes, int n) {
    int size = closes.size();
    if (n <= 0 || size < n + 1 || highs.size() != size || lows.size() != size) {
      return Optional.empty();
    }
    BigDecimal first = BigDecimal.ZERO;
    for (int i = 1; i <= n; i++) {
      first = first.add(trueRange(highs.get(i), lows.get(i), closes.get(i - 1)));
    }
    BigDecimal bn = BigDecimal.valueOf(n);
    BigDecimal atr = first.divide(bn, MC);
    for (int i = n + 1; i < size; i++) {
      BigDecimal tr = trueRange(highs.get(i), lows.get(i), closes.get(i - 1));
      atr = atr.multiply(BigDecimal.valueOf(n - 1L)).add(tr).divide(bn, MC);
    }
    return Optional.of(atr);
  }

  static BigDecimal trueRange(BigDecimal high, BigDecimal low, BigDecimal prevClose) {
    return high.subtract(low)
        .max(high.subtract(prevClose).abs())
        .max(low.subtract(prevClose).abs());
  }

  /** Highest of the last {@code n} values, optionally skipping the most recent {@code skip}. */
  public static Optional<BigDecimal> highest(List<BigDecimal> values, int n, int skip) {
    return window(values, n, skip).map(w -> w.stream().reduce(BigDecimal::max).orElseThrow());
  }

  /** Lowest of the last {@code n} values, optionally skipping the most recent {@code skip}. */
  public static Optional<BigDecimal> lowest(List<BigDecimal> values, int n, int skip) {
    return window(values, n, skip).map(w -> w.stream().reduce(BigDecimal::min).orElseThrow());
  }

  /** Fractional change over {@code n} periods: last / value n periods earlier - 1. */
  public static Optional<BigDecimal> change(List<BigDecimal> values, int n) {
    if (n <= 0 || values.size() < n + 1) {
      return Optional.empty();
    }
    BigDecimal then = values.get(values.size() - 1 - n);
    if (then.signum() <= 0) {
      return Optional.empty();
    }
    return Optional.of(values.get(values.size() - 1).divide(then, MC).subtract(BigDecimal.ONE));
  }

  /**
   * Simple one-period returns, oldest first: element {@code i} is {@code values[i + 1] / values[i]
   * - 1}. Empty when there are fewer than two values or any divisor is not positive (fail closed).
   */
  public static Optional<List<BigDecimal>> simpleReturns(List<BigDecimal> values) {
    if (values.size() < 2) {
      return Optional.empty();
    }
    List<BigDecimal> out = new ArrayList<>(values.size() - 1);
    for (int i = 1; i < values.size(); i++) {
      BigDecimal prev = values.get(i - 1);
      if (prev.signum() <= 0) {
        return Optional.empty();
      }
      out.add(values.get(i).divide(prev, MC).subtract(BigDecimal.ONE));
    }
    return Optional.of(List.copyOf(out));
  }

  /**
   * Sample variance (divisor {@code n - 1}) of every run of {@code n} consecutive values, oldest
   * first: element {@code k} covers {@code values[k .. k + n - 1]}. Running sums are exact; each
   * variance is {@code (n * sumSq - sum^2) / (n * (n - 1))}, so only that one division rounds.
   * Empty when {@code n < 2} or there are fewer than {@code n} values.
   */
  public static Optional<List<BigDecimal>> rollingSampleVariance(List<BigDecimal> values, int n) {
    if (n < 2 || values.size() < n) {
      return Optional.empty();
    }
    BigDecimal bn = BigDecimal.valueOf(n);
    BigDecimal denominator = BigDecimal.valueOf((long) n * (n - 1));
    BigDecimal sum = BigDecimal.ZERO;
    BigDecimal sumSq = BigDecimal.ZERO;
    List<BigDecimal> out = new ArrayList<>(values.size() - n + 1);
    for (int i = 0; i < values.size(); i++) {
      BigDecimal v = values.get(i);
      sum = sum.add(v);
      sumSq = sumSq.add(v.multiply(v));
      if (i >= n) {
        BigDecimal old = values.get(i - n);
        sum = sum.subtract(old);
        sumSq = sumSq.subtract(old.multiply(old));
      }
      if (i >= n - 1) {
        BigDecimal numerator = bn.multiply(sumSq).subtract(sum.multiply(sum));
        out.add(numerator.max(BigDecimal.ZERO).divide(denominator, MC));
      }
    }
    return Optional.of(List.copyOf(out));
  }

  /** How many of {@code values} are strictly below {@code x}. */
  public static int countBelow(List<BigDecimal> values, BigDecimal x) {
    int count = 0;
    for (BigDecimal v : values) {
      if (v.compareTo(x) < 0) {
        count++;
      }
    }
    return count;
  }

  /** Largest absolute one-period fractional change within the last {@code n} periods. */
  public static Optional<BigDecimal> largestMove(List<BigDecimal> values, int n) {
    if (n <= 0 || values.size() < n + 1) {
      return Optional.empty();
    }
    BigDecimal max = BigDecimal.ZERO;
    for (int i = values.size() - n; i < values.size(); i++) {
      BigDecimal prev = values.get(i - 1);
      if (prev.signum() > 0) {
        max = max.max(values.get(i).divide(prev, MC).subtract(BigDecimal.ONE).abs());
      }
    }
    return Optional.of(max);
  }

  /**
   * Last value divided by the simple average of the {@code n} values before it, for example today's
   * volume against the previous 20 sessions. Empty when there are fewer than n + 1 values or the
   * average is zero.
   */
  public static Optional<BigDecimal> ratioToAverage(List<BigDecimal> values, int n) {
    if (n <= 0 || values.size() < n + 1) {
      return Optional.empty();
    }
    BigDecimal avg = sma(values.subList(0, values.size() - 1), n).orElseThrow();
    if (avg.signum() == 0) {
      return Optional.empty();
    }
    return Optional.of(values.get(values.size() - 1).divide(avg, MC));
  }

  /** A confirmed swing point: its position in the series (oldest is 0) and its value. */
  public record Swing(int index, BigDecimal value) {}

  /**
   * Confirmed swing highs, oldest first. Bar i is a swing high when its value is strictly above the
   * {@code strength} bars before it and at least as high as the {@code strength} bars after it, so
   * of two equal peaks only the first counts. A swing is confirmed only once {@code strength} later
   * bars exist, so the last {@code strength} bars never qualify (no look-ahead).
   */
  public static List<Swing> swingHighs(List<BigDecimal> values, int strength) {
    return swings(values, strength, 1);
  }

  /** Confirmed swing lows; the mirror image of {@link #swingHighs}. */
  public static List<Swing> swingLows(List<BigDecimal> values, int strength) {
    return swings(values, strength, -1);
  }

  /** The most recent confirmed swing low, for example a structural stop. */
  public static Optional<Swing> lastSwingLow(List<BigDecimal> lows, int strength) {
    List<Swing> s = swingLows(lows, strength);
    return s.isEmpty() ? Optional.empty() : Optional.of(s.get(s.size() - 1));
  }

  /** The most recent confirmed swing high. */
  public static Optional<Swing> lastSwingHigh(List<BigDecimal> highs, int strength) {
    List<Swing> s = swingHighs(highs, strength);
    return s.isEmpty() ? Optional.empty() : Optional.of(s.get(s.size() - 1));
  }

  /**
   * Whether price structure shows higher highs and higher lows: the last two confirmed swing highs
   * rise and the last two confirmed swing lows rise. Empty when either has fewer than two swings.
   */
  public static Optional<Boolean> higherHighsAndLows(
      List<BigDecimal> highs, List<BigDecimal> lows, int strength) {
    List<Swing> h = swingHighs(highs, strength);
    List<Swing> l = swingLows(lows, strength);
    if (h.size() < 2 || l.size() < 2) {
      return Optional.empty();
    }
    boolean higherHigh = h.get(h.size() - 1).value().compareTo(h.get(h.size() - 2).value()) > 0;
    boolean higherLow = l.get(l.size() - 1).value().compareTo(l.get(l.size() - 2).value()) > 0;
    return Optional.of(higherHigh && higherLow);
  }

  private static List<Swing> swings(List<BigDecimal> values, int strength, int sign) {
    if (strength <= 0) {
      return List.of();
    }
    return shared(
        sign > 0 ? "swingHighs" : "swingLows",
        strength,
        values,
        () -> computeSwings(values, strength, sign));
  }

  private static List<Swing> computeSwings(List<BigDecimal> values, int strength, int sign) {
    List<Swing> out = new java.util.ArrayList<>();
    for (int i = strength; i < values.size() - strength; i++) {
      BigDecimal v = values.get(i);
      boolean swing = true;
      for (int j = i - strength; j < i && swing; j++) {
        swing = v.compareTo(values.get(j)) * sign > 0;
      }
      for (int j = i + 1; j <= i + strength && swing; j++) {
        swing = v.compareTo(values.get(j)) * sign >= 0;
      }
      if (swing) {
        out.add(new Swing(i, v));
      }
    }
    return List.copyOf(out);
  }

  /** Percentage rounded for display, for example 0.12345 becomes 12.35. */
  public static BigDecimal percent(BigDecimal fraction) {
    return fraction.multiply(HUNDRED).setScale(2, RoundingMode.HALF_UP);
  }

  private static Optional<List<BigDecimal>> window(List<BigDecimal> values, int n, int skip) {
    if (n <= 0 || skip < 0 || values.size() < n + skip) {
      return Optional.empty();
    }
    int end = values.size() - skip;
    return Optional.of(values.subList(end - n, end));
  }
}
