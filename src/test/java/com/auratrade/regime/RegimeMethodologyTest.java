package com.auratrade.regime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.marketdata.Candle;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class RegimeMethodologyTest {
  private static List<Candle> candles(int count) {
    List<Candle> out = new ArrayList<>();
    LocalDate first = LocalDate.of(2024, 1, 1);
    for (int i = 0; i < count; i++) {
      BigDecimal close = BigDecimal.valueOf(100L + i);
      out.add(
          Candle.daily(
              first.plusDays(i),
              close,
              close.add(BigDecimal.ONE),
              close.subtract(BigDecimal.ONE),
              close,
              1000));
    }
    return out;
  }

  private static RegimeData data(
      List<Candle> candles, List<LocalDate> expected, List<LocalDate> missing) {
    return new RegimeData(
        1, "NIFTY", "UPSTOX", "ADJUSTED", expected.getLast(), expected, candles, missing);
  }

  @Test
  void trendMatchesTheExistingClassifierForAComplete201BarWindow() {
    List<Candle> candles = candles(201);
    RegimeData data = data(candles, candles.stream().map(Candle::tradingDate).toList(), List.of());

    RegimeReading reading = new NiftyTrendMethodology().read(data);

    assertThat(reading.state()).isEqualTo("BULLISH");
    assertThat(reading.unknownReason()).isNull();
    assertThat(reading.complete()).isTrue();
    assertThat(reading.features()).containsKey("ema200SeedWeight");
  }

  @Test
  void anyMissingExpectedSessionFailsClosedAndKeepsTheMissingDate() {
    List<Candle> all = candles(250);
    LocalDate missing = all.get(117).tradingDate();
    List<Candle> stored = all.stream().filter(c -> !c.tradingDate().equals(missing)).toList();
    List<LocalDate> expected = all.stream().map(Candle::tradingDate).toList();

    RegimeReading reading =
        new NiftyTrendMethodology().read(data(stored, expected, List.of(missing)));

    assertThat(reading.state()).isEqualTo("UNKNOWN");
    assertThat(reading.unknownReason()).isEqualTo("missing expected bars");
    assertThat(reading.missingSessions()).containsExactly(missing);
    assertThat(reading.complete()).isFalse();
  }

  @Test
  void shortHistoryIsUnknownRatherThanAClassifierResult() {
    List<Candle> candles = candles(200);
    RegimeReading reading =
        new NiftyTrendMethodology()
            .read(data(candles, candles.stream().map(Candle::tradingDate).toList(), List.of()));

    assertThat(reading.state()).isEqualTo("UNKNOWN");
    assertThat(reading.unknownReason()).contains("201");
  }

  @Test
  void sma200RequiresTheAsOfBarAndExactlyCompleteExpectedInput() {
    List<Candle> candles = candles(200);
    RegimeReading reading =
        new NiftyAboveSma200Methodology()
            .read(data(candles, candles.stream().map(Candle::tradingDate).toList(), List.of()));
    assertThat(reading.state()).isEqualTo("ABOVE");
    assertThat(reading.barsUsed()).isEqualTo(200);
    assertThat(reading.features()).containsKey("sma200");

    List<Candle> missingAsOf = candles.subList(0, 199);
    LocalDate last = candles.getLast().tradingDate();
    RegimeData gap =
        new RegimeData(
            1,
            "NIFTY",
            "UPSTOX",
            "ADJUSTED",
            last,
            candles.stream().map(Candle::tradingDate).toList(),
            missingAsOf,
            List.of(last));
    assertThat(new NiftyAboveSma200Methodology().read(gap).state()).isEqualTo("UNKNOWN");
  }

  @Test
  void lookAheadBarsAreRejected() {
    List<Candle> input = new ArrayList<>(candles(201));
    LocalDate asOf = input.getLast().tradingDate();
    input.add(
        Candle.daily(
            asOf.plusDays(1),
            BigDecimal.TEN,
            BigDecimal.valueOf(11),
            BigDecimal.valueOf(9),
            BigDecimal.TEN,
            10));
    List<LocalDate> expected = input.stream().map(Candle::tradingDate).toList();
    RegimeData data =
        new RegimeData(1, "NIFTY", "UPSTOX", "ADJUSTED", asOf, expected, input, List.of());

    assertThatThrownBy(() -> new NiftyTrendMethodology().read(data))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("after as-of");
  }

  @Test
  void registryRejectsMalformedAndDuplicateKeys() {
    RegimeMethodology valid = new NiftyTrendMethodology();
    assertThatThrownBy(() -> new RegimeMethodologies(List.of(valid, valid)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("duplicate");
    RegimeMethodology malformed =
        new RegimeMethodology() {
          @Override
          public String id() {
            return "NIFTY_TREND";
          }

          @Override
          public String version() {
            return "1.0.0";
          }

          @Override
          public java.util.Set<String> states() {
            return java.util.Set.of("UNKNOWN");
          }

          @Override
          public RegimeInputs inputs() {
            return new NiftyTrendMethodology().inputs();
          }

          @Override
          public RegimeReading read(RegimeData data) {
            return RegimeReading.unknown("test", data);
          }
        };
    assertThatThrownBy(() -> new RegimeMethodologies(List.of(malformed)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("invalid methodology id");
  }
}
