package com.auratrade.api;

import com.auratrade.overview.MarketOverview;
import com.auratrade.overview.MarketOverviewService;
import com.auratrade.overview.OpportunityBoard;
import com.auratrade.overview.OpportunityBoardService;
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
  private final OpportunityBoardService board;

  MarketOverviewController(MarketOverviewService overview, OpportunityBoardService board) {
    this.overview = overview;
    this.board = board;
  }

  @GetMapping("/overview")
  MarketOverview overview() {
    return overview.overview();
  }

  /**
   * Discovery candidates as cards (ADR 0071): rank change, end-of-day price, sparkline and each
   * tag's measured hit rate. Research candidates, not trade approvals.
   */
  @GetMapping("/opportunities")
  OpportunityBoard opportunities() {
    return board.board();
  }

  @ExceptionHandler(IllegalStateException.class)
  ProblemDetail notReady(IllegalStateException e) {
    ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    p.setTitle("Market data not available");
    return p;
  }
}
