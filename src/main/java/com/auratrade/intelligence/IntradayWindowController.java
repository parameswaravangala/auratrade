package com.auratrade.intelligence;

import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.time.MarketZones;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Owner-only diagnostic evaluation. Does not publish recommendations or create orders. */
@RestController
@Profile("!simulation")
final class IntradayWindowController {
  private final IntradayWindowReader reader;
  private final TradingCalendar calendar;
  private final Clock clock;
  private final IntradayRunRecorder recorder;
  private final IntradayRecommendationPublisher publisher;

  IntradayWindowController(
      IntradayWindowReader reader,
      TradingCalendar calendar,
      Clock clock,
      IntradayRunRecorder recorder,
      IntradayRecommendationPublisher publisher) {
    this.reader = reader;
    this.calendar = calendar;
    this.clock = clock;
    this.recorder = recorder;
    this.publisher = publisher;
  }

  record Evaluation(String symbol, long instrumentId, IntradayWindowEvaluator.Outcome outcome) {}

  record Preview(
      Instant windowStart, int members, int mapped, int covered, List<Evaluation> outcomes) {}

  @PostMapping("/api/v1/operations/intraday-evaluation")
  List<IntradayRunRecorder.Recorded> record(@RequestParam Instant windowStart) {
    validateWindow(windowStart);
    try {
      return recorder.record(windowStart, "UPSTOX_LIVE");
    } catch (IllegalArgumentException failure) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, failure.getMessage());
    }
  }

  @PostMapping("/api/v1/operations/intraday-evaluation/publish")
  List<IntradayRecommendationPublisher.Published> publish(@RequestParam long runId) {
    return publisher.publish(runId);
  }

  private void validateWindow(Instant windowStart) {
    var date = windowStart.atZone(MarketZones.IST).toLocalDate();
    if (!date.equals(clock.instant().atZone(MarketZones.IST).toLocalDate())
        || windowStart.plusSeconds(60).isAfter(clock.instant())
        || !calendar.covers(date.getYear())
        || !calendar.isTradingDay(date)
        || calendar.isSpecialSession(date)) {
      throw new ResponseStatusException(
          HttpStatus.BAD_REQUEST, "Completed regular session required");
    }
  }

  @GetMapping("/api/v1/operations/intraday-evaluation")
  Preview preview(@RequestParam Instant windowStart) {
    var date = windowStart.atZone(MarketZones.IST).toLocalDate();
    if (!date.equals(clock.instant().atZone(MarketZones.IST).toLocalDate())
        || windowStart.plusSeconds(60).isAfter(clock.instant())
        || !calendar.covers(date.getYear())
        || !calendar.isTradingDay(date)
        || calendar.isSpecialSession(date)) {
      throw new ResponseStatusException(
          HttpStatus.BAD_REQUEST, "Completed regular session required");
    }
    IntradayWindowReader.Window window;
    try {
      window = reader.read(windowStart, "UPSTOX_LIVE");
    } catch (IllegalArgumentException failure) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, failure.getMessage());
    }
    List<Evaluation> outcomes =
        window.members().stream()
            .filter(m -> m.instrumentId() != null)
            .flatMap(m ->
                IntradayWindowEvaluator.evaluate(m.instrumentId(), window.start(), m.history())
                    .stream()
                    .map(o -> new Evaluation(m.symbol(), m.instrumentId(), o)))
            .toList();
    int mapped = (int) window.members().stream().filter(m -> m.instrumentId() != null).count();
    int covered =
        (int)
            outcomes.stream()
                .filter(e -> !e.outcome().status().equals("NOT_EVALUATED"))
                .map(Evaluation::instrumentId)
                .distinct()
                .count();
    return new Preview(window.start(), window.members().size(), mapped, covered, outcomes);
  }
}
