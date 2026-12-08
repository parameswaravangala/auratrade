package com.auratrade.marketdata;

import com.auratrade.platform.time.MarketZones;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Imports one verified regular session into the isolated simulation database. */
@Service
@Profile("simulation")
class SimulationHistoricalImport {
  private final MarketDataProvider provider;
  private final CandleRepository candles;
  private final TradingCalendar calendar;
  private final TransactionTemplate transactions;
  private final Clock clock;

  SimulationHistoricalImport(
      MarketDataProvider provider,
      CandleRepository candles,
      TradingCalendar calendar,
      TransactionTemplate transactions,
      Clock clock) {
    this.provider = provider;
    this.candles = candles;
    this.calendar = calendar;
    this.transactions = transactions;
    this.clock = clock;
  }

  record Result(
      long instrumentId,
      String symbol,
      LocalDate date,
      String source,
      int minuteBars,
      int dailyBars) {}

  Result load(String symbol, LocalDate date) {
    if (symbol == null
        || symbol.isBlank()
        || date == null
        || !date.isBefore(LocalDate.now(clock.withZone(MarketZones.IST)))
        || !calendar.covers(date.getYear())
        || !calendar.isTradingDay(date)
        || calendar.isSpecialSession(date)) {
      throw new IllegalArgumentException(
          "A symbol and historical regular trading session are required");
    }
    var target =
        candles
            .shareTarget("NSE", symbol.strip().toUpperCase(java.util.Locale.ROOT), provider.name())
            .orElseThrow(() -> new IllegalArgumentException("Instrument master mapping unavailable"));
    List<Candle> minutes = provider.candles(target.providerKey(), Interval.MINUTE_1, date, date);
    SimulationRuntime.validateReplay(
        minutes, date.atTime(9, 15).atZone(MarketZones.IST).toInstant());
    List<Candle> daily = provider.candles(target.providerKey(), Interval.DAY, date, date);
    if (daily.size() != 1
        || !daily.getFirst().ts().equals(date.atStartOfDay(MarketZones.IST).toInstant())
        || daily.getFirst().low().signum() <= 0
        || daily.getFirst().high().compareTo(daily.getFirst().open().max(daily.getFirst().close())) < 0
        || daily.getFirst().low().compareTo(daily.getFirst().open().min(daily.getFirst().close())) > 0
        || daily.getFirst().volume() < 0) {
      throw new IllegalArgumentException("Historical daily candle is incomplete or invalid");
    }
    transactions.executeWithoutResult(tx -> {
      var now = clock.instant();
      candles.upsert(target.instrumentId(), Interval.MINUTE_1, provider.name(), minutes, now);
      candles.upsert(target.instrumentId(), Interval.DAY, provider.name(), daily, now);
    });
    return new Result(
        target.instrumentId(),
        target.tradingSymbol(),
        date,
        provider.name(),
        minutes.size(),
        daily.size());
  }
}
