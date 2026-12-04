package com.auratrade.strategy.builtin;

import com.auratrade.indicators.Indicators;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The RGPR v1 market gate on NIFTY 50 closes (pre-registration section 4, amendment 1 section 2.4).
 * Pure: closes in, three measured values out. A value that cannot be measured is empty, and the
 * strategy then records the condition as UNKNOWN, which never passes.
 *
 * <ol>
 *   <li>{@code aboveSma200}: close / SMA200 - 1, open when above 0.
 *   <li>{@code ema50AboveSma200}: EMA50 / SMA200 - 1, open when above 0.
 *   <li>{@code volatilityRank}: the share of the 504 trailing 20-session return variances (the
 *       latest included) strictly below the latest one. The gate is shut at 0.90 or more (top
 *       decile). Ranking variances gives the same order as ranking standard deviations.
 * </ol>
 *
 * <p>Results for the same closes are cached (bounded, least recently used), because a replay asks
 * the same question once per share. The function is pure, so a cached answer equals a fresh one.
 */
final class RgprMarketGate {

  static final int SMA_PERIOD = 200;
  static final int EMA_PERIOD = 50;
  static final int VOL_WINDOW = 20;
  static final int VOL_HISTORY = 504;

  /** Closes needed: 504 variances of 20 returns, each return needing two closes. */
  static final int MIN_CLOSES = VOL_HISTORY + VOL_WINDOW;

  static final int TOP_DECILE_TENTHS = 9;

  private static final MathContext MC = Indicators.MC;
  private static final int CACHE_SIZE = 64;

  record Reading(
      Optional<BigDecimal> aboveSma200,
      Optional<BigDecimal> ema50AboveSma200,
      Optional<Integer> volatilityBelow,
      Optional<BigDecimal> realizedVolatility20) {

    /** volatilityBelow / 504, for display. */
    Optional<BigDecimal> volatilityRank() {
      return volatilityBelow.map(
          b -> BigDecimal.valueOf(b).divide(BigDecimal.valueOf(VOL_HISTORY), MC));
    }

    /** Shut when at least 90% of the 504 observations are below the latest one. */
    Optional<Boolean> volatilityTopDecile() {
      return volatilityBelow.map(b -> (long) b * 10 >= (long) VOL_HISTORY * TOP_DECILE_TENTHS);
    }
  }

  private static final Map<List<BigDecimal>, Reading> CACHE =
      Collections.synchronizedMap(
          new LinkedHashMap<>(CACHE_SIZE, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<List<BigDecimal>, Reading> eldest) {
              return size() > CACHE_SIZE;
            }
          });

  private RgprMarketGate() {}

  /** Reads the gate from NIFTY 50 closes, oldest first, ending on the decision session. */
  static Reading read(List<BigDecimal> closes) {
    List<BigDecimal> key = List.copyOf(closes);
    Reading hit = CACHE.get(key);
    if (hit != null) {
      return hit;
    }
    Reading fresh = compute(key);
    CACHE.put(key, fresh);
    return fresh;
  }

  static Reading compute(List<BigDecimal> closes) {
    Optional<BigDecimal> sma = Indicators.sma(closes, SMA_PERIOD).filter(v -> v.signum() > 0);
    Optional<BigDecimal> ema = Indicators.ema(closes, EMA_PERIOD);
    Optional<BigDecimal> close =
        closes.isEmpty() ? Optional.empty() : Optional.of(closes.get(closes.size() - 1));
    Optional<BigDecimal> above =
        close.flatMap(c -> sma.map(s -> c.divide(s, MC).subtract(BigDecimal.ONE)));
    Optional<BigDecimal> emaAbove =
        ema.flatMap(e -> sma.map(s -> e.divide(s, MC).subtract(BigDecimal.ONE)));

    Optional<Integer> below = Optional.empty();
    Optional<BigDecimal> vol = Optional.empty();
    if (closes.size() >= MIN_CLOSES) {
      List<BigDecimal> tail = closes.subList(closes.size() - MIN_CLOSES, closes.size());
      Optional<List<BigDecimal>> variances =
          Indicators.simpleReturns(tail)
              .flatMap(r -> Indicators.rollingSampleVariance(r, VOL_WINDOW));
      if (variances.isPresent() && variances.get().size() == VOL_HISTORY) {
        List<BigDecimal> v = variances.get();
        BigDecimal latest = v.get(v.size() - 1);
        below = Optional.of(Indicators.countBelow(v, latest));
        vol = Optional.of(latest.sqrt(MC));
      }
    }
    return new Reading(above, emaAbove, below, vol);
  }
}
