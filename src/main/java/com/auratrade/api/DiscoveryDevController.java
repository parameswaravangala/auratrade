package com.auratrade.api;

import com.auratrade.selection.DiscoveryScorer;
import com.auratrade.selection.OpportunityDiscoveryService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Dev-only broad discovery endpoint; results are research candidates, not trade approvals. */
@RestController
@Profile("dev")
@RequestMapping("/dev")
class DiscoveryDevController {
  private final OpportunityDiscoveryService discovery;

  DiscoveryDevController(OpportunityDiscoveryService discovery) {
    this.discovery = discovery;
  }

  /** Example: /dev/discovery?asOf=2026-11-27&limit=30&minScore=60 */
  @GetMapping("/discovery")
  View run(
      @RequestParam Optional<LocalDate> asOf,
      @RequestParam(defaultValue = "30") int limit,
      @RequestParam Optional<BigDecimal> minScore) {
    var r =
        discovery.run(asOf, limit, minScore.orElse(OpportunityDiscoveryService.DEFAULT_MIN_SCORE));
    return new View(
        r.asOf(),
        r.source(),
        r.evaluated(),
        r.skipped(),
        r.scored(),
        r.minScore(),
        DiscoveryScorer.PATTERN_RULES.entrySet().stream()
            .map(e -> new PatternRuleView(e.getKey(), e.getValue()))
            .toList(),
        r.discovered(),
        r.candidates().stream().map(DiscoveryDevController::candidate).toList());
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail badRequest(IllegalArgumentException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
  }

  @ExceptionHandler(IllegalStateException.class)
  ProblemDetail unavailable(IllegalStateException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
  }

  private static CandidateView candidate(DiscoveryScorer.Result c) {
    return new CandidateView(
        c.symbol(),
        c.name(),
        c.discoveryScore(),
        c.strategyPatterns(),
        c.availableFactors().stream()
            .map(f -> new FactorView(f.id(), f.score(), f.weight(), f.evidence()))
            .toList(),
        c.unavailableFactors(),
        c.return20d(),
        c.return60d(),
        c.relativeStrength60d(),
        c.volumeRatio20d(),
        c.rsi14(),
        c.distanceFrom52wHigh());
  }

  record View(
      LocalDate asOf,
      String source,
      int evaluated,
      Map<String, Integer> skipped,
      int scored,
      BigDecimal minScore,
      List<PatternRuleView> patternRules,
      int discovered,
      List<CandidateView> candidates) {}

  record PatternRuleView(String id, String rule) {}

  record CandidateView(
      String symbol,
      String name,
      BigDecimal discoveryScore,
      List<String> strategyPatterns,
      List<FactorView> availableFactors,
      List<String> unavailableFactors,
      BigDecimal return20d,
      BigDecimal return60d,
      BigDecimal relativeStrength60d,
      BigDecimal volumeRatio20d,
      BigDecimal rsi14,
      BigDecimal distanceFrom52wHigh) {}

  record FactorView(String id, BigDecimal score, BigDecimal weight, String evidence) {}
}
