package com.auratrade.marketdata;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Back-adjusts raw candles for splits and bonuses (ADR 0068). Pure, no I/O.
 *
 * <p>A bar dated before an ex-date is multiplied by that event's factor (prices) and divided by it
 * (volume), so turnover stays the same. Bars on or after the ex-date are untouched, so the latest
 * bar is always the raw traded price. Callers pass only events on or before the read's as-of date,
 * so a backtest never sees an event from its future.
 */
public final class PriceAdjustments {

  private static final MathContext MC = MathContext.DECIMAL64;

  /** Decimal places of a stored price: {@code candle} prices are NUMERIC(18,4). */
  static final int PRICE_SCALE = 4;

  /** One factor that applies to every bar before {@code exDate}. */
  public record Factor(LocalDate exDate, BigDecimal factor) {}

  private PriceAdjustments() {}

  /** Candles oldest first; returns a new list, or the same list when nothing applies. */
  public static List<Candle> apply(List<Candle> candles, List<Factor> factors) {
    if (factors.isEmpty() || candles.isEmpty()) return candles;
    List<Factor> newestFirst =
        factors.stream().sorted(Comparator.comparing(Factor::exDate).reversed()).toList();
    List<Candle> out = new ArrayList<>(candles.size());
    BigDecimal cumulative = BigDecimal.ONE;
    int next = 0;
    for (int i = candles.size() - 1; i >= 0; i--) {
      Candle c = candles.get(i);
      LocalDate date = c.tradingDate();
      while (next < newestFirst.size() && date.isBefore(newestFirst.get(next).exDate())) {
        cumulative = cumulative.multiply(newestFirst.get(next).factor(), MC);
        next++;
      }
      out.add(cumulative.compareTo(BigDecimal.ONE) == 0 ? c : scale(c, cumulative));
    }
    Collections.reverse(out);
    return List.copyOf(out);
  }

  private static Candle scale(Candle c, BigDecimal f) {
    long volume =
        BigDecimal.valueOf(c.volume()).divide(f, MC).setScale(0, RoundingMode.HALF_UP).longValue();
    return new Candle(
        c.ts(),
        price(c.open(), f),
        price(c.high(), f),
        price(c.low(), f),
        price(c.close(), f),
        volume);
  }

  /**
   * An adjusted price at the stored precision (4 decimal places, as in {@code candle}), so readers
   * that hold prices as exact fixed-point units keep working. Rounding is monotone, so the order of
   * open, high, low and close is kept.
   */
  private static BigDecimal price(BigDecimal raw, BigDecimal f) {
    return raw.multiply(f, MC).setScale(PRICE_SCALE, RoundingMode.HALF_UP);
  }
}
