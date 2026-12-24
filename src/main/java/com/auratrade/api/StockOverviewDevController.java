package com.auratrade.api;

import com.auratrade.marketdata.Candle;
import com.auratrade.selection.DiscoveryScorer;
import com.auratrade.selection.StockOverviewService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Dev-only overview of one share: strategy results, combined and discovery scores, regime. */
@RestController
@Profile("dev")
@RequestMapping("/dev")
class StockOverviewDevController {

  private final StockOverviewService overviews;

  StockOverviewDevController(StockOverviewService overviews) {
    this.overviews = overviews;
  }

  /** For example /dev/stocks/RELIANCE/overview (asOf defaults to the newest data). */
  @GetMapping("/stocks/{symbol}/overview")
  View overview(@PathVariable String symbol, @RequestParam Optional<LocalDate> asOf) {
    StockOverviewService.Overview o =
        overviews
            .overview(symbol, asOf)
            .orElseThrow(() ->
                new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "no active share with candles for " + symbol));
    return view(o);
  }

  /** The same view serves the stock page outside the dev profile ({@link StockController}). */
  static View view(StockOverviewService.Overview o) {
    return new View(
        o.asOf(),
        o.source(),
        o.instrumentId(),
        o.symbol(),
        o.name(),
        o.indices(),
        bar(o.lastBar()),
        o.previousBar() == null ? null : bar(o.previousBar()),
        o.approvedStrategies(),
        SelectionDevController.profile(o.profile()),
        o.regime() == null
            ? null
            : new SelectionDevController.RegimeView(
                o.regime().regime().name(), o.regime().score(), o.regime().evidence()),
        o.selectionSkip(),
        o.evaluations().stream().map(SelectionDevController::evaluation).toList(),
        o.combinedScore(),
        o.passedStrategies(),
        o.discoverySkip(),
        o.discovery() == null ? null : discovery(o.discovery()));
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail badRequest(IllegalArgumentException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
  }

  @ExceptionHandler(IllegalStateException.class)
  ProblemDetail unavailable(IllegalStateException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
  }

  private static BarView bar(Candle c) {
    return new BarView(c.tradingDate(), c.open(), c.high(), c.low(), c.close(), c.volume());
  }

  private static DiscoveryView discovery(DiscoveryScorer.Result d) {
    return new DiscoveryView(
        d.discoveryScore(),
        d.strategyPatterns(),
        d.availableFactors().stream()
            .map(f ->
                new DiscoveryDevController.FactorView(f.id(), f.score(), f.weight(), f.evidence()))
            .toList(),
        d.unavailableFactors(),
        d.return20d(),
        d.return60d(),
        d.relativeStrength60d(),
        d.volumeRatio20d(),
        d.rsi14(),
        d.distanceFrom52wHigh());
  }

  record View(
      LocalDate asOf,
      String source,
      long instrumentId,
      String symbol,
      String name,
      List<String> indices,
      BarView lastBar,
      BarView previousBar,
      List<String> approvedStrategies,
      SelectionDevController.ProfileView scoringProfile,
      SelectionDevController.RegimeView regime,
      String selectionSkip,
      List<SelectionDevController.EvaluationView> evaluations,
      BigDecimal combinedScore,
      List<String> passedStrategies,
      String discoverySkip,
      DiscoveryView discovery) {}

  record BarView(
      LocalDate date,
      BigDecimal open,
      BigDecimal high,
      BigDecimal low,
      BigDecimal close,
      long volume) {}

  record DiscoveryView(
      BigDecimal score,
      List<String> patterns,
      List<DiscoveryDevController.FactorView> factors,
      List<String> unavailableFactors,
      BigDecimal return20d,
      BigDecimal return60d,
      BigDecimal relativeStrength60d,
      BigDecimal volumeRatio20d,
      BigDecimal rsi14,
      BigDecimal distanceFrom52wHigh) {}
}
