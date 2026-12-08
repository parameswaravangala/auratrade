package com.auratrade.intelligence;

import com.auratrade.marketdata.SimulationMasterData;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.time.MarketZones;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Read-only research diagnostic; master instrument IDs are not local transactional IDs. */
@RestController
@Profile("simulation")
final class HistoricalIntradayPreviewController {
  private final HistoricalIntradayWindowReader reader;
  private final TradingCalendar calendar;
  private final Clock clock;
  private final SimulationMasterData master;

  HistoricalIntradayPreviewController(
      HistoricalIntradayWindowReader reader,
      TradingCalendar calendar,
      Clock clock,
      SimulationMasterData master) {
    this.reader = reader;
    this.calendar = calendar;
    this.clock = clock;
    this.master = master;
  }

  record Preview(
      Instant windowStart,
      int members,
      int mapped,
      int covered,
      List<IntradayWindowController.Evaluation> outcomes,
      SimulationMasterData.HistoricalRegime priorRegime,
      boolean regimeAvailable) {}

  @GetMapping("/api/v1/operations/simulation/window-preview")
  Preview preview(@RequestParam Instant windowStart) {
    var date = windowStart.atZone(MarketZones.IST).toLocalDate();
    if (!date.isBefore(clock.instant().atZone(MarketZones.IST).toLocalDate())
        || !calendar.covers(date.getYear())
        || !calendar.isTradingDay(date)
        || calendar.isSpecialSession(date)) {
      throw new ResponseStatusException(
          HttpStatus.BAD_REQUEST, "Historical regular session required");
    }
    IntradayWindowReader.Window window;
    try {
      window = reader.read(windowStart);
    } catch (IllegalArgumentException failure) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, failure.getMessage());
    }
    var outcomes =
        window.members().stream()
            .filter(m -> m.instrumentId() != null)
            .flatMap(m ->
                IntradayWindowEvaluator.evaluate(m.instrumentId(), window.start(), m.history())
                    .stream()
                    .map(o ->
                        new IntradayWindowController.Evaluation(m.symbol(), m.instrumentId(), o)))
            .toList();
    int mapped = (int) window.members().stream().filter(m -> m.instrumentId() != null).count();
    int covered =
        (int)
            outcomes.stream()
                .filter(e -> !e.outcome().status().equals("NOT_EVALUATED"))
                .map(IntradayWindowController.Evaluation::instrumentId)
                .distinct()
                .count();
    var regime =
        master.priorRegime(calendar.previousTradingDay(date), windowStart.plusSeconds(60));
    return new Preview(
        windowStart,
        window.members().size(),
        mapped,
        covered,
        outcomes,
        regime.orElse(null),
        regime.filter(r -> r.complete() && !r.state().equals("UNKNOWN")).isPresent());
  }
}
