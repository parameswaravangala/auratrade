package com.auratrade.selection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.marketdata.InstrumentRepository;
import com.auratrade.marketdata.Interval;
import com.auratrade.screener.ScreenerService;
import com.auratrade.strategy.StrategyContext;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class StockOverviewServiceTest {

  private static final int HISTORY = 210;

  private final CandleSeriesReader reader = mock(CandleSeriesReader.class);
  private final ScreenerService screener = mock(ScreenerService.class);
  private final StockSelectionService selection = mock(StockSelectionService.class);
  private final InstrumentRepository instruments = mock(InstrumentRepository.class);
  private final StockOverviewService service =
      new StockOverviewService(reader, screener, selection, instruments);

  private final Series share = series(7, "LEADER", new BigDecimal("0.002"), 300);
  private final LocalDate asOf = share.lastDate();
  private final StrategyContext context = new StrategyContext(asOf, Optional.empty());

  @BeforeEach
  void setUp() {
    when(selection.prepare(Optional.empty()))
        .thenReturn(new StockSelectionService.Session("upstox", asOf, 200, HISTORY, context, null));
    when(selection.approvedStrategies()).thenReturn(List.of("relative-strength"));
    when(selection.profile()).thenReturn(ScoringProfile.BALANCED_SWING);
    when(screener.series()).thenReturn(List.of("EQ"));
    when(screener.benchmark()).thenReturn("NIFTY 50");
    when(reader.shareId("LEADER", List.of("EQ"))).thenReturn(Optional.of(7L));
    when(instruments.indexMemberships(7L)).thenReturn(List.of("NIFTY500"));
    when(reader.index(anyString(), any(), anyString(), any(), anyInt()))
        .thenReturn(Optional.of(series(2, "NIFTY 50", new BigDecimal("0.0005"), 260)));
    doAnswer(
            inv -> {
              Consumer<Series> sink = inv.getArgument(5);
              sink.accept(share);
              return null;
            })
        .when(reader)
        .forEachInstrument(
            eq("upstox"), eq(Interval.DAY), eq(asOf), eq(253), eq(List.of(7L)), any());
  }

  @Test
  void aShareOutsideTheScreenedSeriesShowsItsPricesWithoutScores() {
    when(reader.shareId("LEADER", List.of("EQ"))).thenReturn(Optional.empty());
    when(reader.shareId("LEADER", CandleSeriesReader.SHARE_SERIES)).thenReturn(Optional.of(7L));

    var o = service.overview("LEADER", Optional.empty()).orElseThrow();

    assertThat(o.lastBar().tradingDate()).isEqualTo(asOf);
    assertThat(o.selectionSkip()).isEqualTo(StockOverviewService.OTHER_SERIES);
    assertThat(o.discoverySkip()).isEqualTo(StockOverviewService.OTHER_SERIES);
    assertThat(o.evaluations()).isEmpty();
    assertThat(o.discovery()).isNull();
  }

  @Test
  void unknownSymbolIsEmpty() {
    when(reader.shareId("NOPE", List.of("EQ"))).thenReturn(Optional.empty());

    assertThat(service.overview("nope", Optional.empty())).isEmpty();
  }

  @Test
  void eligibleShareIsEvaluatedOnTheSameHistoryAsTheFullRuns() {
    when(selection.evaluate(any(), eq(context))).thenReturn(List.of());
    when(selection.rankOne(any()))
        .thenReturn(new Selection.Result(1, Map.of(), List.of(), List.of(), 0));

    var o = service.overview(" leader ", Optional.empty()).orElseThrow();

    ArgumentCaptor<Series> evaluated = ArgumentCaptor.forClass(Series.class);
    verify(selection).evaluate(evaluated.capture(), eq(context));
    assertThat(evaluated.getValue().candles()).hasSize(HISTORY);
    assertThat(evaluated.getValue().lastDate()).isEqualTo(asOf);
    assertThat(o.selectionSkip()).isNull();
    assertThat(o.combinedScore()).as("no approved strategy passed").isNull();
    assertThat(o.passedStrategies()).isEmpty();
    assertThat(o.discoverySkip()).isNull();
    assertThat(o.discovery().discoveryScore()).isPositive();
    assertThat(o.discovery().strategyPatterns()).doesNotContain("relative-strength-leadership");
    assertThat(o.lastBar()).isEqualTo(share.candles().get(299));
    assertThat(o.previousBar()).isEqualTo(share.candles().get(298));
    assertThat(o.approvedStrategies()).containsExactly("relative-strength");
    assertThat(o.indices()).containsExactly("NIFTY500");
  }

  @Test
  void guardedShareIsNotEvaluatedAndSaysWhy() {
    when(screener.guard(any(), eq(asOf), anyInt())).thenReturn("ILLIQUID");

    var o = service.overview("LEADER", Optional.empty()).orElseThrow();

    assertThat(o.selectionSkip()).isEqualTo("ILLIQUID");
    assertThat(o.discoverySkip()).isEqualTo("ILLIQUID");
    assertThat(o.evaluations()).isEmpty();
    assertThat(o.discovery()).isNull();
    verify(selection, never()).evaluate(any(), any());
  }

  @Test
  void tailKeepsTheNewestCandles() {
    Series cut = StockOverviewService.tail(share, 10);

    assertThat(cut.candles()).hasSize(10).last().isEqualTo(share.candles().get(299));
    assertThat(StockOverviewService.tail(share, 500)).isSameAs(share);
  }

  private static Series series(long id, String symbol, BigDecimal dailyReturn, int n) {
    List<Candle> candles = new ArrayList<>();
    BigDecimal close = new BigDecimal("100");
    LocalDate date = LocalDate.of(2025, 11, 1);
    for (int i = 0; i < n; i++) {
      BigDecimal next = close.multiply(BigDecimal.ONE.add(dailyReturn));
      long volume = i == n - 1 ? 500_000 : 100_000;
      candles.add(Candle.daily(date.plusDays(i), close, next, close, next, volume));
      close = next;
    }
    return new Series(id, symbol, symbol, List.copyOf(candles));
  }
}
