package com.auratrade.selection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.screener.ScreenerService;
import com.auratrade.strategy.StrategyRegistry;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class StockSelectionServiceTest {

  private static final LocalDate DAY = LocalDate.of(2026, 12, 23);

  private final CandleSeriesReader reader = mock(CandleSeriesReader.class);

  @Test
  void theNewestListIsKeptUntilACandleOfThatSessionChanges() {
    MarketDataProvider provider = mock(MarketDataProvider.class);
    StrategyRegistry registry = mock(StrategyRegistry.class);
    when(provider.name()).thenReturn("UPSTOX");
    when(registry.all()).thenReturn(List.of());
    when(reader.latestDate("UPSTOX", Interval.DAY)).thenReturn(Optional.of(DAY));
    when(reader.index(any(), any(), any(), any(), anyInt())).thenReturn(Optional.empty());
    when(reader.stamp("UPSTOX", Interval.DAY, DAY)).thenReturn("1 a", "1 a", "2 b");
    var service =
        new StockSelectionService(reader, provider, mock(ScreenerService.class), registry, "");

    var first = service.newest();
    assertThat(service.newest()).isSameAs(first);
    passes(1);

    assertThat(service.newest()).isNotSameAs(first);
    passes(2);
  }

  private void passes(int n) {
    verify(reader, times(n)).forEachShare(any(), any(), any(), anyInt(), any(), any());
  }
}
