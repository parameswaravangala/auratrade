package com.auratrade.api;

import com.auratrade.news.MarketIntelligenceTraceService;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/operations/intelligence/traces")
class IntelligenceTraceController {
  private final MarketIntelligenceTraceService traces;

  private final boolean shadowDraftsEnabled;

  IntelligenceTraceController(
      MarketIntelligenceTraceService traces,
      @Value("${auratrade.news.shadow-review.enabled:false}") boolean shadowDraftsEnabled) {
    this.traces = traces;
    this.shadowDraftsEnabled = shadowDraftsEnabled;
  }

  @GetMapping
  MarketIntelligenceTraceService.Overview overview(
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate day,
      @RequestParam(required = false) String source,
      @RequestParam(required = false) String stage,
      @RequestParam(required = false) String outcome) {
    return traces.overview(day, source, stage, outcome, shadowDraftsEnabled);
  }

  @GetMapping("/{id}")
  MarketIntelligenceTraceService.Trace detail(@PathVariable UUID id) {
    return traces.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
  }
}
