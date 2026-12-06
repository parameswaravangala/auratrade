package com.auratrade.api;

import com.auratrade.news.MarketReactionBenchmark;
import com.auratrade.news.MarketReactionBenchmark.Sample;
import com.auratrade.news.OfficialSourceCoverageAudit;
import com.auratrade.news.OfficialSourceCoverageAudit.Reference;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/operations/intelligence")
class IntelligenceReactionController {

  private final OfficialSourceCoverageAudit coverage;

  IntelligenceReactionController(OfficialSourceCoverageAudit coverage) {
    this.coverage = coverage;
  }

  record CoverageRequest(
      @NotNull @Size(max = 100) List<@NotNull Reference> references,
      @Min(0) @Max(86_400) long allowedDelaySeconds) {}

  record ReactionRequest(
      @NotNull UUID traceId,
      @NotNull Instant eventAt,
      Instant recommendationPublishedAt,
      @Min(1) @Max(86_400) long horizonSeconds,
      @NotNull @Positive BigDecimal thresholdBps,
      @NotNull @Size(max = 5_000) List<@NotNull Sample> observations) {}

  @PostMapping(path = "/coverage/audit", consumes = MediaType.APPLICATION_JSON_VALUE)
  List<OfficialSourceCoverageAudit.Observation> audit(@Valid @RequestBody CoverageRequest request) {
    return coverage.audit(request.references(), Duration.ofSeconds(request.allowedDelaySeconds()));
  }

  @PostMapping(path = "/coverage/summary", consumes = MediaType.APPLICATION_JSON_VALUE)
  List<OfficialSourceCoverageAudit.SourceCoverage> summarize(
      @Valid @RequestBody CoverageRequest request) {
    return coverage.summarize(
        request.references(), Duration.ofSeconds(request.allowedDelaySeconds()));
  }

  @PostMapping(path = "/reaction/benchmark", consumes = MediaType.APPLICATION_JSON_VALUE)
  MarketReactionBenchmark.Result benchmark(@Valid @RequestBody ReactionRequest request) {
    return MarketReactionBenchmark.evaluate(
        request.traceId(),
        request.eventAt(),
        request.recommendationPublishedAt(),
        Duration.ofSeconds(request.horizonSeconds()),
        request.thresholdBps(),
        request.observations());
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail invalidObservation(IllegalArgumentException error) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, error.getMessage());
  }
}
