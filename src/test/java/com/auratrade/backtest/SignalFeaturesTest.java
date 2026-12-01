package com.auratrade.backtest;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class SignalFeaturesTest {
  @Test
  void capturesOnlyDataAvailableAtSignalCloseAndVersionsTheSnapshot() {
    List<Candle> shareBars = new ArrayList<>();
    List<Candle> benchmarkBars = new ArrayList<>();
    for (int i = 0; i < 270; i++) {
      LocalDate date = LocalDate.of(2024, 1, 1).plusDays(i);
      BigDecimal price = BigDecimal.valueOf(100 + i);
      shareBars.add(
          Candle.daily(
              date,
              price,
              price.add(BigDecimal.ONE),
              price.subtract(BigDecimal.ONE),
              price,
              1000 + i * 10L));
      BigDecimal index = BigDecimal.valueOf(1000 + i);
      benchmarkBars.add(Candle.daily(date, index, index, index, index, 100000));
    }
    Series share = new Series(1, "AAA", "AAA Ltd", shareBars);
    Series benchmark = new Series(2, "NIFTY", "NIFTY", benchmarkBars);
    int signalIndex = 259;

    SignalFeatures features =
        SignalFeatures.capture(share, signalIndex, benchmark, signalIndex, new BigDecimal("82.5"));

    assertThat(features.version()).isEqualTo("ohlcv-v1");
    assertThat(features.asOf()).isEqualTo(shareBars.get(signalIndex).tradingDate());
    assertThat(features.signalScore()).isEqualByComparingTo("82.5");
    assertThat(features.return20()).isNotNull();
    assertThat(features.return60()).isNotNull();
    assertThat(features.rsi14()).isNotNull();
    assertThat(features.volumeRatio20()).isNotNull();
    assertThat(features.atrPct14()).isNotNull();
    assertThat(features.distanceFrom52wHigh()).isNotNull();
    assertThat(features.benchmarkReturn20()).isNotNull();
    assertThat(features.marketRegime()).isEqualTo("BULL_ABOVE_SMA200");
    assertThat(features.asOf()).isBefore(shareBars.get(shareBars.size() - 1).tradingDate());
  }

  @Test
  void leavesFeaturesUnavailableWhenHistoryIsInsufficientInsteadOfImputing() {
    List<Candle> bars = new ArrayList<>();
    for (int i = 0; i < 10; i++) {
      BigDecimal price = BigDecimal.valueOf(100 + i);
      bars.add(Candle.daily(LocalDate.of(2025, 1, 1).plusDays(i), price, price, price, price, 100));
    }
    Series share = new Series(1, "AAA", "AAA Ltd", bars);
    SignalFeatures features = SignalFeatures.capture(share, 9, null, null, BigDecimal.TEN);
    assertThat(features.return20()).isNull();
    assertThat(features.rsi14()).isNull();
    assertThat(features.volumeRatio20()).isNull();
    assertThat(features.marketRegime()).isEqualTo("UNKNOWN");
  }
}
