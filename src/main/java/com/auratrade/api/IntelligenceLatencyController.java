package com.auratrade.api;

import com.auratrade.news.MarketIntelligenceTraceService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class IntelligenceLatencyController {

  private final MarketIntelligenceTraceService traces;

  IntelligenceLatencyController(MarketIntelligenceTraceService traces) {
    this.traces = traces;
  }

  @GetMapping("/api/v1/operations/intelligence/latency")
  List<MarketIntelligenceTraceService.Latency> recentLatency() {
    return traces.recentLatency();
  }
}
