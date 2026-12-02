package com.auratrade.api;

import com.auratrade.overview.MarketOverview;
import com.auratrade.overview.MarketOverviewService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read-only market overview (ADR 0070) for the Intelligence Center: indices, sectors, breadth,
 * regime conditions and a narrative computed from stored candles. Changes nothing.
 */
@RestController
@RequestMapping("/api/v1/market")
class MarketOverviewController {

  private final MarketOverviewService overview;

  MarketOverviewController(MarketOverviewService overview) {
    this.overview = overview;
  }

  @GetMapping("/overview")
  MarketOverview overview() {
    return overview.overview();
  }

  @ExceptionHandler(IllegalStateException.class)
  ProblemDetail notReady(IllegalStateException e) {
    ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    p.setTitle("Market overview not available");
    return p;
  }
}
