package com.auratrade.regime;

import com.auratrade.marketdata.Candle;
import java.time.LocalDate;
import java.util.List;

/** One coherent, provider-specific input window assembled by the persistence adapter. */
public record RegimeData(
    long instrumentId,
    String indexSymbol,
    String candleSource,
    String adjustment,
    LocalDate asOf,
    List<LocalDate> expectedSessions,
    List<Candle> candles,
    List<LocalDate> missingSessions) {
  public RegimeData {
    expectedSessions = List.copyOf(expectedSessions);
    candles = List.copyOf(candles);
    missingSessions = List.copyOf(missingSessions);
  }

  /** Enforces the no-look-ahead contract before any methodology uses the input series. */
  public void validateAsOf() {
    LocalDate prior = null;
    for (Candle candle : candles) {
      LocalDate date = candle.tradingDate();
      if (date.isAfter(asOf))
        throw new IllegalArgumentException("bar after as-of session: " + date);
      if (prior != null && !date.isAfter(prior))
        throw new IllegalArgumentException("regime bars must be unique and oldest first");
      prior = date;
    }
  }
}
