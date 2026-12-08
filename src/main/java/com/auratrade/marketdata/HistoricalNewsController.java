package com.auratrade.marketdata;

import com.auratrade.context.PointInTimeContextProvider;
import com.auratrade.platform.time.ReplayMarketClock;
import java.time.Instant;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Recorded company context at the current replay boundary; never polls a provider. */
@RestController
@Profile("simulation")
final class HistoricalNewsController {
  private final SimulationMasterData master;
  private final ReplayMarketClock marketClock;

  HistoricalNewsController(SimulationMasterData master, ReplayMarketClock marketClock) {
    this.master = master;
    this.marketClock = marketClock;
  }

  record News(
      Instant marketTime,
      String subject,
      String availability,
      List<PointInTimeContextProvider.Evidence> evidence) {}

  @GetMapping("/api/v1/operations/simulation/news")
  News news(@RequestParam String isin) {
    Instant asOf = marketClock.currentOrNull();
    if (asOf == null) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "Start replay first");
    }
    if (!isin.matches("[A-Z0-9]{12}")) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid ISIN");
    }
    String subject = "NSE:" + isin;
    var evidence = master.newsAt(subject, asOf);
    return new News(asOf, subject, evidence.isEmpty() ? "UNAVAILABLE" : "RECORDED", evidence);
  }
}
