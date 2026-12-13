package com.auratrade.intelligence;

import com.auratrade.backtest.ReplayCapitalModel;
import com.auratrade.marketdata.CalendarNotCoveredException;
import com.auratrade.platform.time.MarketClock;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/operations/intelligence/swing-shadow")
final class SwingShadowReplayController {
  private final SwingShadowReplay replay;
  private final MarketClock clock;
  private final SwingShadowPortfolio portfolio;

  SwingShadowReplayController(
      SwingShadowReplay replay, MarketClock clock, SwingShadowPortfolio portfolio) {
    this.replay = replay;
    this.clock = clock;
    this.portfolio = portfolio;
  }

  record Request(@NotNull LocalDate session, Instant evaluatedThrough) {}

  @GetMapping
  List<SwingShadowReplay.Snapshot> latest(
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate session) {
    return replay.latest(session);
  }

  @GetMapping("/portfolio")
  SwingShadowPortfolio.Report portfolio(
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate session,
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant evaluatedThrough,
      @RequestParam(defaultValue = "100000") BigDecimal capital,
      @RequestParam(defaultValue = "1") BigDecimal riskPct,
      @RequestParam(defaultValue = "20") BigDecimal positionPct,
      @RequestParam(defaultValue = "5") int maxPositions,
      @RequestParam(defaultValue = "0") int costBps,
      @RequestParam(defaultValue = "5") int slippageBps,
      @RequestParam(defaultValue = "0") int spreadBps,
      @RequestParam(defaultValue = "1") BigDecimal participationPct) {
    try {
      var assumptions =
          new ReplayCapitalModel.Settings(
              capital,
              riskPct.movePointLeft(2),
              positionPct.movePointLeft(2),
              maxPositions,
              costBps,
              slippageBps,
              spreadBps,
              participationPct.movePointLeft(2));
      return portfolio.value(session, evaluatedThrough, assumptions);
    } catch (IllegalArgumentException failure) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, failure.getMessage(), failure);
    }
  }

  @PostMapping
  List<SwingShadowReplay.Snapshot> run(@Valid @RequestBody Request request) {
    try {
      Instant cutoff =
          request.evaluatedThrough() == null ? clock.instant() : request.evaluatedThrough();
      return replay.replay(request.session(), cutoff);
    } catch (CalendarNotCoveredException | IllegalArgumentException failure) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, failure.getMessage(), failure);
    }
  }
}
