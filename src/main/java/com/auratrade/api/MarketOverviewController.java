package com.auratrade.api;

import com.auratrade.overview.MarketOverview;
import com.auratrade.overview.MarketOverviewService;
import com.auratrade.overview.OpportunityBoard;
import com.auratrade.overview.OpportunityBoardService;
import com.auratrade.overview.ScreenRadarComparison;
import com.auratrade.overview.ScreenRadarService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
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
  private final ScreenRadarService screenRadar;

  MarketOverviewController(
      MarketOverviewService overview,
      OpportunityBoardService board,
      ScreenRadarService screenRadar) {
    this.overview = overview;
    this.board = board;
    this.screenRadar = screenRadar;
  }

  @GetMapping("/overview")
  MarketOverview overview() {
    return overview.overview();
  }

  /**
   * Discovery candidates as cards (ADR 0072): rank change, end-of-day price, sparkline and each
   * tag's measured hit rate. Research candidates, not trade approvals.
   */
  @GetMapping("/opportunities")
  OpportunityBoard opportunities() {
    return board.board();
  }

  /**
   * A screen's shortlist next to the Radar's top shares for the latest stored Radar session, each
   * marked with its place in the other list. Read-only.
   */
  @GetMapping("/screen-vs-radar")
  ScreenRadarComparison.Result screenVsRadar(
      @RequestParam(defaultValue = "relative-strength-leaders") String screen) {
    return screenRadar.compare(screen);
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail badRequest(IllegalArgumentException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
  }

  @ExceptionHandler(IllegalStateException.class)
  ProblemDetail notReady(IllegalStateException e) {
    ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    p.setTitle("Market data not available");
    return p;
  }
}
