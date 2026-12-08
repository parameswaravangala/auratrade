package com.auratrade.api;

import com.auratrade.selection.DiscoveryRankingService;
import com.auratrade.selection.DiscoveryScorer;
import com.auratrade.selection.OpportunityDiscoveryService;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Dev-only broad discovery endpoints; results are research candidates, not trade approvals.
 * Discovery is read from the per-session stored ranking when there is one (ADR 0071).
 */
@RestController
@Profile("dev")
@RequestMapping("/dev")
class DiscoveryDevController {
  private final DiscoveryRankingService rankings;

  DiscoveryDevController(DiscoveryRankingService rankings) {
    this.rankings = rankings;
  }

  /**
   * Example: /dev/discovery?asOf=2026-11-27&limit=30&minScore=60. Stored sessions answer at once;
   * otherwise (or with live=true) the whole universe is scored, one pass at a time (409 if busy).
   */
  @GetMapping("/discovery")
  View run(
      @RequestParam Optional<LocalDate> asOf,
      @RequestParam(defaultValue = "30") int limit,
      @RequestParam Optional<BigDecimal> minScore,
      @RequestParam(defaultValue = "false") boolean live) {
    var read =
        rankings.discovery(
            asOf, limit, minScore.orElse(OpportunityDiscoveryService.DEFAULT_MIN_SCORE), live);
    var r = read.run();
    return new View(
        r.asOf(),
        r.source(),
        read.origin().name().toLowerCase(Locale.ROOT),
        read.computedAt(),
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

  /**
   * One share's discovery rank in the latest stored session (on or before asOf) and the trading
   * session before it. Example: /dev/discovery/rank?symbol=TCS
   */
  @GetMapping("/discovery/rank")
  DiscoveryRankingService.RankLookup rank(
      @RequestParam String symbol,
      @RequestParam Optional<LocalDate> asOf,
      @RequestParam Optional<BigDecimal> minScore) {
    return rankings.rank(
        symbol, asOf, minScore.orElse(OpportunityDiscoveryService.DEFAULT_MIN_SCORE));
  }

  /**
   * Ranks and stores (or replaces) one session now; takes minutes. Example: POST
   * /dev/discovery/rankings?asOf=2026-12-02
   */
  @PostMapping("/discovery/rankings")
  DiscoveryRankingService.Stored store(@RequestParam LocalDate asOf) {
    return rankings.storeNow(asOf);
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
        c.instrumentId(),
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

  /** origin is "stored" or "live"; computedAt is when the ranking was made (or the pass began). */
  record View(
      LocalDate asOf,
      String source,
      String origin,
      Instant computedAt,
      int evaluated,
      Map<String, Integer> skipped,
      int scored,
      BigDecimal minScore,
      List<PatternRuleView> patternRules,
      int discovered,
      List<CandidateView> candidates) {}

  record PatternRuleView(String id, String rule) {}

  record CandidateView(
      long instrumentId,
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
