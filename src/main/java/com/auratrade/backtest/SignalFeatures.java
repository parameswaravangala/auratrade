package com.auratrade.backtest;

import com.auratrade.indicators.Indicators;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import java.math.BigDecimal;
import java.util.List;

/**
 * Point-in-time feature snapshot known at the signal session close.
 *
 * <p>Null values mean the source series did not contain enough observations; they are never
 * imputed. Returns and relative distances are fractions (0.05 means 5%). The snapshot contains only
 * fields supported by historical OHLCV and benchmark data currently available.
 */
public record SignalFeatures(
    String version,
    java.time.LocalDate asOf,
    BigDecimal signalScore,
    BigDecimal return20,
    BigDecimal return60,
    BigDecimal rsi14,
    BigDecimal volumeRatio20,
    BigDecimal atrPct14,
    BigDecimal distanceFrom52wHigh,
    BigDecimal priceVsSma20,
    BigDecimal priceVsSma50,
    BigDecimal benchmarkReturn20,
    BigDecimal relativeStrength20,
    String marketRegime) {

  static final String VERSION = "ohlcv-v1";

  /**
   * The same snapshot with another signal score. Every other field depends only on the share, the
   * session and the benchmark, so one capture can serve several strategy settings.
   */
  SignalFeatures withSignalScore(BigDecimal score) {
    return new SignalFeatures(
        version,
        asOf,
        score,
        return20,
        return60,
        rsi14,
        volumeRatio20,
        atrPct14,
        distanceFrom52wHigh,
        priceVsSma20,
        priceVsSma50,
        benchmarkReturn20,
        relativeStrength20,
        marketRegime);
  }

  public static SignalFeatures capture(
      Series share,
      int shareIndex,
      Series benchmark,
      Integer benchmarkIndex,
      BigDecimal signalScore) {
    List<Candle> bars = share.candles().subList(0, shareIndex + 1);
    List<BigDecimal> closes = bars.stream().map(Candle::close).toList();
    List<BigDecimal> highs = bars.stream().map(Candle::high).toList();
    List<BigDecimal> lows = bars.stream().map(Candle::low).toList();
    List<BigDecimal> volumes = bars.stream().map(c -> BigDecimal.valueOf(c.volume())).toList();
    BigDecimal close = closes.get(closes.size() - 1);
    BigDecimal atr = Indicators.atr(highs, lows, closes, 14).orElse(null);
    BigDecimal sma20 = Indicators.sma(closes, 20).orElse(null);
    BigDecimal sma50 = Indicators.sma(closes, 50).orElse(null);
    BigDecimal high252 = bars.size() >= 252 ? Indicators.highest(highs, 252, 0).orElse(null) : null;
    BigDecimal shareReturn20 = Indicators.change(closes, 20).orElse(null);
    BigDecimal benchmarkReturn20 = null;
    String regime = "UNKNOWN";

    if (benchmark != null && benchmarkIndex != null && benchmarkIndex >= 0) {
      List<Candle> benchmarkBars = benchmark.candles().subList(0, benchmarkIndex + 1);
      List<BigDecimal> benchmarkCloses = benchmarkBars.stream().map(Candle::close).toList();
      benchmarkReturn20 = Indicators.change(benchmarkCloses, 20).orElse(null);
      if (benchmarkCloses.size() >= 200) {
        BigDecimal average = Indicators.sma(benchmarkCloses, 200).orElseThrow();
        regime =
            benchmarkCloses.get(benchmarkCloses.size() - 1).compareTo(average) > 0
                ? "BULL_ABOVE_SMA200"
                : "BEAR_BELOW_SMA200";
      }
    }

    return new SignalFeatures(
        VERSION,
        bars.get(bars.size() - 1).tradingDate(),
        signalScore,
        shareReturn20,
        Indicators.change(closes, 60).orElse(null),
        Indicators.rsi(closes, 14).orElse(null),
        Indicators.ratioToAverage(volumes, 20).orElse(null),
        atr == null || close.signum() <= 0 ? null : atr.divide(close, Indicators.MC),
        high252 == null || high252.signum() <= 0
            ? null
            : close.divide(high252, Indicators.MC).subtract(BigDecimal.ONE),
        sma20 == null || sma20.signum() <= 0
            ? null
            : close.divide(sma20, Indicators.MC).subtract(BigDecimal.ONE),
        sma50 == null || sma50.signum() <= 0
            ? null
            : close.divide(sma50, Indicators.MC).subtract(BigDecimal.ONE),
        benchmarkReturn20,
        shareReturn20 == null || benchmarkReturn20 == null
            ? null
            : shareReturn20.subtract(benchmarkReturn20),
        regime);
  }
}
