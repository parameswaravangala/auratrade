package com.auratrade.screener;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.screener.MoveWatchService.Measured;
import com.auratrade.screener.MoveWatchService.Note;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Hand-shaped synthetic series; no exchange data. */
class MoveWatchServiceTest {

  static final LocalDate START = LocalDate.parse("2025-01-01");

  /** Closes alternate between 100 and {@code swing}; open = low = close - 1, high = close + 1. */
  static Series swinging(String symbol, String swing, int n) {
    List<Candle> candles = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      BigDecimal c = i % 2 == 0 ? new BigDecimal("100") : new BigDecimal(swing);
      candles.add(
          Candle.daily(
              START.plusDays(i), c, c.add(BigDecimal.ONE), c.subtract(BigDecimal.ONE), c, 1000));
    }
    return new Series(1, symbol, symbol + " LTD", candles);
  }

  static Series withLastBar(Series s, String open, String high, String low, String close, long v) {
    List<Candle> c = new ArrayList<>(s.candles());
    LocalDate d = c.get(c.size() - 1).tradingDate().plusDays(1);
    c.add(
        Candle.daily(
            d,
            new BigDecimal(open),
            new BigDecimal(high),
            new BigDecimal(low),
            new BigDecimal(close),
            v));
    return new Series(s.instrumentId(), s.symbol(), s.name(), c);
  }

  @Test
  void sampleStdDevMatchesHandCalculation() {
    // values 1, 2, 3, 4: mean 2.5, squared deviations 5, divided by 3 -> sqrt(5/3)
    var sd =
        MoveWatchService.sampleStdDev(
            List.of(BigDecimal.ONE, BigDecimal.TWO, BigDecimal.valueOf(3), BigDecimal.valueOf(4)));
    assertThat(sd.doubleValue())
        .isCloseTo(Math.sqrt(5.0 / 3.0), org.assertj.core.data.Offset.offset(1e-12));
  }

  @Test
  void flatSeriesHasZeroVolatility() {
    Measured m = MoveWatchService.measure(swinging("FLAT", "100", 61)).orElseThrow();
    assertThat(m.volatility()).isEqualByComparingTo("0");
    assertThat(m.change()).isEqualByComparingTo("0");
    assertThat(m.notes()).isEmpty();
  }

  @Test
  void ranksMostVolatileFirstAndCapsTheList() {
    List<Measured> measured =
        List.of(
            MoveWatchService.measure(swinging("CALM", "101", 61)).orElseThrow(),
            MoveWatchService.measure(swinging("WILD", "110", 61)).orElseThrow(),
            MoveWatchService.measure(swinging("MID", "105", 61)).orElseThrow());

    var result =
        MoveWatchService.rank(LocalDate.parse("2025-03-02"), "TEST", measured, Map.of(), 2);

    assertThat(result.movers())
        .extracting(MoveWatchService.Mover::symbol)
        .containsExactly("WILD", "MID");
    assertThat(result.movers())
        .extracting(MoveWatchService.Mover::volatilityRank)
        .containsExactly(1, 2);
    assertThat(result.evaluated()).isEqualTo(3);
    assertThat(result.medianVolatilityPct())
        .isEqualByComparingTo(result.movers().get(1).volatilityPct());
    assertThat(result.basis()).contains("not which way");
  }

  @Test
  void limitIsCappedAtFifty() {
    List<Measured> measured = new ArrayList<>();
    for (int i = 0; i < 60; i++) {
      measured.add(MoveWatchService.measure(swinging("S" + i, "101", 61)).orElseThrow());
    }
    var result =
        MoveWatchService.rank(LocalDate.parse("2025-03-02"), "TEST", measured, Map.of(), 500);
    assertThat(result.movers()).hasSize(MoveWatchService.MAX_LIMIT);
  }

  @Test
  void closedAtHighAfterRiseWithVolumeSpikeIsNoted() {
    Series s = withLastBar(swinging("LOCK", "100", 60), "100", "110", "100", "110", 5000);
    Measured m = MoveWatchService.measure(s).orElseThrow();
    assertThat(m.change()).isEqualByComparingTo("0.1");
    assertThat(m.closeLocation()).isEqualByComparingTo("1");
    assertThat(m.notes()).containsExactly(Note.CLOSED_AT_HIGH_AFTER_RISE, Note.VOLUME_SPIKE);
  }

  @Test
  void weakCloseIsNotedAndZeroRangeHasNoLocation() {
    Series weak = withLastBar(swinging("WEAK", "100", 60), "100", "102", "92", "92.5", 1000);
    assertThat(MoveWatchService.measure(weak).orElseThrow().notes())
        .containsExactly(Note.CLOSED_NEAR_LOW);

    Series still = withLastBar(swinging("STILL", "100", 60), "100", "100", "100", "100", 1000);
    Measured m = MoveWatchService.measure(still).orElseThrow();
    assertThat(m.closeLocation()).isNull();
    assertThat(m.toMover(1).closeLocation()).isNull();
  }

  @Test
  void tooShortHistoryIsEmpty() {
    assertThat(MoveWatchService.measure(swinging("NEW", "101", 20))).isEmpty();
  }
}
