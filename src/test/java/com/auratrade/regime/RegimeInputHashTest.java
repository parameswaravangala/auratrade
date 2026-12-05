package com.auratrade.regime;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader.RegimeBar;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class RegimeInputHashTest {
  @Test
  void hashIsStableAcrossBarOrderIngestionTimesAndNumericScale() {
    LocalDate d1 = LocalDate.of(2026, 1, 5);
    LocalDate d2 = d1.plusDays(1);
    Candle a =
        Candle.daily(
            d1,
            new BigDecimal("100.0000"),
            new BigDecimal("102.0"),
            new BigDecimal("99"),
            new BigDecimal("101.5000"),
            100);
    Candle b =
        Candle.daily(
            d2,
            new BigDecimal("101"),
            new BigDecimal("103"),
            new BigDecimal("100"),
            new BigDecimal("102"),
            110);
    List<LocalDate> dates = List.of(d1, d2);
    RegimeData data =
        new RegimeData(11, "NIFTY", "UPSTOX", "ADJUSTED", d2, dates, List.of(a, b), List.of());
    List<RegimeBar> first =
        List.of(
            new RegimeBar(a, Instant.parse("2026-01-06T00:00:00Z")),
            new RegimeBar(b, Instant.parse("2026-01-07T00:00:00Z")));
    Candle scaledA =
        Candle.daily(
            d1,
            new BigDecimal("100"),
            new BigDecimal("102"),
            new BigDecimal("99.0000"),
            new BigDecimal("101.5"),
            100);
    List<RegimeBar> reordered =
        List.of(
            new RegimeBar(b, Instant.parse("2030-01-01T00:00:00Z")),
            new RegimeBar(scaledA, Instant.parse("2030-01-02T00:00:00Z")));

    String one = RegimeInputHash.calculate(new NiftyTrendMethodology(), data, "INDEX", first);
    String two = RegimeInputHash.calculate(new NiftyTrendMethodology(), data, "INDEX", reordered);

    assertThat(two).isEqualTo(one);
    assertThat(RegimeInputHash.digest("a=1\n")).hasSize(64);
  }

  @Test
  void aLogicalOhlcvChangeChangesTheHash() {
    LocalDate d = LocalDate.of(2026, 1, 5);
    Candle base =
        Candle.daily(
            d,
            BigDecimal.TEN,
            BigDecimal.valueOf(12),
            BigDecimal.valueOf(9),
            BigDecimal.valueOf(11),
            100);
    Candle changed =
        Candle.daily(
            d,
            BigDecimal.TEN,
            BigDecimal.valueOf(12),
            BigDecimal.valueOf(9),
            BigDecimal.valueOf(11),
            101);
    RegimeData first =
        new RegimeData(1, "NIFTY", "UPSTOX", "ADJUSTED", d, List.of(d), List.of(base), List.of());
    RegimeData second =
        new RegimeData(
            9, "NIFTY", "UPSTOX", "ADJUSTED", d, List.of(d), List.of(changed), List.of());
    String a =
        RegimeInputHash.calculate(
            new NiftyTrendMethodology(),
            first,
            "INDEX",
            List.of(new RegimeBar(base, Instant.EPOCH)));
    String b =
        RegimeInputHash.calculate(
            new NiftyTrendMethodology(),
            second,
            "INDEX",
            List.of(new RegimeBar(changed, Instant.EPOCH)));
    assertThat(a).isNotEqualTo(b);
  }
}
