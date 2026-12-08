package com.auratrade.marketdata;

import com.auratrade.platform.time.MarketZones;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Locale;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** Checks historical availability in the master database without copying candles. */
@Service
@Profile("simulation")
class SimulationHistoricalImport {
  private final SimulationMasterData master;
  private final TradingCalendar calendar;
  private final Clock clock;

  SimulationHistoricalImport(
      SimulationMasterData master, TradingCalendar calendar, Clock clock) {
    this.master = master;
    this.calendar = calendar;
    this.clock = clock;
  }

  SimulationMasterData.Selection load(String symbol, LocalDate date) {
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
    var selection = master.available(symbol.strip().toUpperCase(Locale.ROOT), date);
    SimulationRuntime.validateReplay(
        master.minutes(selection.instrumentId(), date, selection.source()),
        date.atTime(9, 15).atZone(MarketZones.IST).toInstant());
    return selection;
  }
}
