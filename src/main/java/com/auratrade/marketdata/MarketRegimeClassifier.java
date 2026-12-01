package com.auratrade.marketdata;

import com.auratrade.indicators.Indicators;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/** Pure NIFTY index-close classifier shared by market-data evidence and strategy evaluation. */
public final class MarketRegimeClassifier {
  public enum Regime {
    BULLISH,
    SIDEWAYS,
    BEARISH
  }

  public static final int MIN_HISTORY = 201;
  private static final int SLOPE_SESSIONS = 10;
  private static final BigDecimal NOT_BEARISH = new BigDecimal("0.5");

  public record Snapshot(Regime regime, BigDecimal score, String evidence) {}

  private MarketRegimeClassifier() {}

  /** Classifies closes ordered oldest first; returns empty when history is insufficient. */
  public static Optional<Snapshot> classify(List<BigDecimal> closes) {
    int n = closes.size();
    if (n < MIN_HISTORY) return Optional.empty();

    BigDecimal close = closes.get(n - 1);
    BigDecimal ema50 = Indicators.ema(closes, 50).orElseThrow();
    BigDecimal ema200 = Indicators.ema(closes, 200).orElseThrow();
    BigDecimal ema50Before =
        Indicators.ema(closes.subList(0, n - SLOPE_SESSIONS), 50).orElseThrow();
    boolean rising = ema50.compareTo(ema50Before) > 0;
    boolean falling = ema50.compareTo(ema50Before) < 0;
    boolean closeAbove50 = close.compareTo(ema50) > 0;
    boolean fiftyAbove200 = ema50.compareTo(ema200) > 0;
    boolean closeAbove200 = close.compareTo(ema200) > 0;
    int bullish = count(closeAbove50, fiftyAbove200, closeAbove200, rising);
    int bearish =
        count(
            close.compareTo(ema50) < 0,
            ema50.compareTo(ema200) < 0,
            close.compareTo(ema200) < 0,
            falling);

    String evidence =
        String.format(
            "NIFTY close %s, EMA50 %s, EMA200 %s, EMA50 %s over %d sessions",
            close.toPlainString(),
            ema50.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString(),
            ema200.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString(),
            rising ? "rising" : "falling",
            SLOPE_SESSIONS);
    if (bullish >= 3 && closeAbove200) {
      return Optional.of(new Snapshot(Regime.BULLISH, BigDecimal.ONE, evidence));
    }
    if (bearish >= 3 && close.compareTo(ema200) < 0) {
      return Optional.of(new Snapshot(Regime.BEARISH, BigDecimal.ZERO, evidence));
    }
    return Optional.of(new Snapshot(Regime.SIDEWAYS, NOT_BEARISH, evidence));
  }

  private static int count(boolean... flags) {
    int result = 0;
    for (boolean flag : flags) if (flag) result++;
    return result;
  }
}
