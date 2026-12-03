package com.auratrade.strategy.builtin;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.strategy.StrategyContext;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * The share's return over the last {@code sessions} sessions minus the benchmark's return over the
 * same dates, matched by date (not by position, so a missing benchmark bar makes it unknown rather
 * than misaligned). Empty if the share or benchmark is too short, the benchmark has no bar on
 * either date, or the start price is not positive.
 */
final class RelativeReturn {

  private static final MathContext MC = MathContext.DECIMAL64;

  private RelativeReturn() {}

  static Optional<BigDecimal> excess(Series share, StrategyContext context, int sessions) {
    if (context.benchmark().isEmpty()) {
      return Optional.empty();
    }
    List<Candle> c = share.candles();
    int n = c.size();
    if (n <= sessions) {
      return Optional.empty();
    }
    Candle start = c.get(n - 1 - sessions);
    Candle end = c.get(n - 1);
    List<Candle> bench = context.benchmark().get().candles();
    BigDecimal benchStart = closeOn(bench, start.tradingDate());
    BigDecimal benchEnd = closeOn(bench, context.asOf());
    if (benchStart == null
        || benchEnd == null
        || benchStart.signum() <= 0
        || start.close().signum() <= 0) {
      return Optional.empty();
    }
    BigDecimal shareReturn = end.close().divide(start.close(), MC).subtract(BigDecimal.ONE);
    BigDecimal benchReturn = benchEnd.divide(benchStart, MC).subtract(BigDecimal.ONE);
    return Optional.of(shareReturn.subtract(benchReturn));
  }

  /**
   * The close of the last bar dated {@code date}, or null. Searches from the newest bar, where the
   * dates asked for are, and returns the same bar a date-to-close map filled oldest first would.
   */
  private static BigDecimal closeOn(List<Candle> bars, LocalDate date) {
    for (int i = bars.size() - 1; i >= 0; i--) {
      Candle k = bars.get(i);
      if (k.tradingDate().equals(date)) {
        return k.close();
      }
    }
    return null;
  }
}
