package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.LiveMarketTick;
import com.auratrade.marketdata.LiveQuoteCache;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class PaperLiveValuationServiceTest {
  private static final LocalDate TODAY = LocalDate.parse("2026-12-07");
  private static final LocalDate PREVIOUS = LocalDate.parse("2026-12-04");
  private static final Instant NOW = Instant.parse("2026-12-07T04:30:00Z");
  private final PaperRepository repository = mock(PaperRepository.class);
  private final CandleSeriesReader candles = mock(CandleSeriesReader.class);
  private final MarketDataProvider provider = mock(MarketDataProvider.class);
  private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
  private final LiveQuoteCache quotes = new LiveQuoteCache(clock);
  private final PaperLiveValuationService valuation =
      new PaperLiveValuationService(
          repository,
          quotes,
          clock,
          candles,
          provider,
          new TradingCalendar(Set.of(), Set.of(), Set.of(2026)));

  @Test
  void usesPreviousCloseForOvernightAndActualEntryCostForSameDayPnl() {
    prepare(position(1, "ACME", "80", PREVIOUS), position(2, "NOVA", "105", TODAY));
    tick(1, 110, NOW.minusSeconds(5));
    tick(2, 110, NOW.minusSeconds(4));

    var result = valuation.value(1);
    assertThat(result.status()).isEqualTo("LIVE");
    assertThat(result.holdings())
        .satisfiesExactly(
            overnight -> {
              assertThat(overnight.markBasis()).isEqualTo("LIVE");
              assertThat(overnight.currentValue()).isEqualByComparingTo("1100");
              assertThat(overnight.dayPnl()).isEqualByComparingTo("100");
              assertThat(overnight.dayReturnPct()).isEqualByComparingTo("10");
              assertThat(overnight.totalPnl()).isEqualByComparingTo("295");
            },
            sameDay -> {
              assertThat(sameDay.dayPnl()).isEqualByComparingTo("45");
              assertThat(sameDay.dayReturnPct()).isEqualByComparingTo("4.2654");
              assertThat(sameDay.totalPnl()).isEqualByComparingTo("45");
            });

    tick(1, 112, NOW.minusSeconds(2));
    var updated = valuation.value(1).holdings().getFirst();
    assertThat(updated.markPrice()).isEqualByComparingTo("112");
    assertThat(updated.currentValue()).isEqualByComparingTo("1120");
    assertThat(updated.dayPnl()).isEqualByComparingTo("120");
    assertThat(updated.totalPnl()).isEqualByComparingTo("315");
  }

  @Test
  void labelsStaleQuoteAndDoesNotUseAPreEntryCloseAsTheCurrentMark() {
    prepare(position(1, "ACME", "80", PREVIOUS), position(2, "NOVA", "105", TODAY));
    tick(1, 120, NOW.minusSeconds(65));
    tick(2, 119, NOW.minusSeconds(62));

    var result = valuation.value(1);
    assertThat(result.status()).isEqualTo("UNAVAILABLE");
    assertThat(result.holdings())
        .satisfiesExactly(
            overnight -> {
              assertThat(overnight.freshness()).isEqualTo("STALE");
              assertThat(overnight.markBasis()).isEqualTo("LAST_CLOSE");
              assertThat(overnight.markSession()).isEqualTo(PREVIOUS);
              assertThat(overnight.currentValue()).isEqualByComparingTo("1000");
              assertThat(overnight.dayPnl()).isNull();
              assertThat(overnight.totalPnl()).isEqualByComparingTo("195");
            },
            sameDay -> {
              assertThat(sameDay.freshness()).isEqualTo("STALE");
              assertThat(sameDay.markBasis()).isEqualTo("UNAVAILABLE");
              assertThat(sameDay.currentValue()).isNull();
              assertThat(sameDay.dayPnl()).isNull();
              assertThat(sameDay.totalPnl()).isNull();
            });
  }

  @Test
  void delayedOlderTickDoesNotReversePortfolioValuation() {
    prepare(position(1, "ACME", "80", PREVIOUS), position(2, "NOVA", "105", TODAY));
    tick(1, 112, NOW.minusSeconds(2));
    tick(1, 100, NOW.minusSeconds(10));

    var holding = valuation.value(1).holdings().getFirst();
    assertThat(holding.markPrice()).isEqualByComparingTo("112");
    assertThat(holding.currentValue()).isEqualByComparingTo("1120");
    assertThat(holding.totalPnl()).isEqualByComparingTo("315");
  }

  private void prepare(PaperRepository.Position first, PaperRepository.Position second) {
    when(repository.positions(1)).thenReturn(List.of(first, second));
    when(provider.name()).thenReturn("SYNTHETIC");
    doAnswer(
            call -> {
              Consumer<CandleSeriesReader.Series> consumer = call.getArgument(5);
              BigDecimal close = new BigDecimal("100");
              var bar = Candle.daily(PREVIOUS, close, close, close, close, 1000);
              for (var position : List.of(first, second)) {
                consumer.accept(
                    new CandleSeriesReader.Series(
                        position.instrumentId(),
                        position.symbol(),
                        position.symbol(),
                        List.of(bar)));
              }
              return null;
            })
        .when(candles)
        .forEachInstrument(
            eq("SYNTHETIC"), eq(Interval.DAY), eq(TODAY), eq(2), eq(List.of(1L, 2L)), any());
  }

  private void tick(long instrument, double price, Instant observed) {
    quotes.onTick(
        new LiveMarketTick(
            instrument,
            "TEST-" + instrument,
            observed,
            observed,
            NOW.minusSeconds(1),
            price,
            100L));
  }

  private static PaperRepository.Position position(
      long instrument, String symbol, String entry, LocalDate date) {
    return new PaperRepository.Position(
        1,
        instrument,
        symbol,
        10,
        new BigDecimal(entry),
        date,
        BigDecimal.valueOf(5),
        BigDecimal.valueOf(70),
        0);
  }
}
