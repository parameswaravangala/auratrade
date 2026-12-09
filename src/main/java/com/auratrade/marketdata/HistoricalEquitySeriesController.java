package com.auratrade.marketdata;

import com.auratrade.platform.time.ReplayMarketClock;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Diagnostic read of adjusted indicator history at the current virtual market time. */
@RestController
@Profile("simulation")
final class HistoricalEquitySeriesController {
  private final HistoricalEquitySeries history;
  private final ReplayMarketClock clock;

  HistoricalEquitySeriesController(HistoricalEquitySeries history, ReplayMarketClock clock) {
    this.history = history;
    this.clock = clock;
  }

  @GetMapping("/api/v1/operations/simulation/eod-history")
  HistoricalEquitySeries.Series history(
      @RequestParam long instrumentId, @RequestParam(defaultValue = "200") int lookback) {
    var asOf = clock.currentOrNull();
    if (asOf == null) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "Start replay first");
    }
    try {
      return history.read(instrumentId, asOf, lookback);
    } catch (IllegalArgumentException failure) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, failure.getMessage());
    }
  }
}
