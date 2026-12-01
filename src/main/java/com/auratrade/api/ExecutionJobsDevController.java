package com.auratrade.api;

import com.auratrade.backtest.GateRunService;
import com.auratrade.backtest.PortfolioSimulationService;
import com.auratrade.platform.jobs.ExecutionJobService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Dev-only endpoints for the reusable execution-job framework and strategy validation job. */
@RestController
@Profile("dev")
@RequestMapping("/dev")
class ExecutionJobsDevController {

  private final ExecutionJobService jobs;
  private final GateRunService gate;
  private final PortfolioSimulationService portfolio;

  ExecutionJobsDevController(
      ExecutionJobService jobs, GateRunService gate, PortfolioSimulationService portfolio) {
    this.jobs = jobs;
    this.gate = gate;
    this.portfolio = portfolio;
  }

  /** Submit a strategy gate without holding the HTTP request open. */
  @PostMapping("/strategies/{id}/gate/jobs")
  @ResponseStatus(HttpStatus.ACCEPTED)
  ExecutionJobService.Snapshot submitGate(
      @PathVariable String id,
      @RequestParam(defaultValue = "2019-01-01") LocalDate from,
      @RequestParam(defaultValue = "2023-01-01") LocalDate oosStart,
      @RequestParam(defaultValue = "2026-12-31") LocalDate to) {
    GateRunService.Request request = new GateRunService.Request(id, from, oosStart, to);
    return jobs.submit(
        "STRATEGY_VALIDATION",
        "Strategy validation · " + id,
        java.util.List.of(
            new ExecutionJobService.StageDefinition("prepare", "Prepare historical data", 1),
            new ExecutionJobService.StageDefinition(
                "signal-replay", "Replay signals across the share universe", 2),
            new ExecutionJobService.StageDefinition(
                "candidate-bars", "Load candidate price histories", 3),
            new ExecutionJobService.StageDefinition(
                "portfolio-simulation", "Simulate parameter combinations", 4),
            new ExecutionJobService.StageDefinition(
                "gate-evaluation", "Evaluate validation checks", 5)),
        reporter -> gateView(gate.run(request, reporter)));
  }

  private static GateView gateView(GateRunService.Run run) {
    var report = run.report();
    return new GateView(
        report.strategyRef(),
        report.passed(),
        run.from(),
        run.oosStart(),
        run.to(),
        run.source(),
        run.benchmark(),
        run.settings(),
        run.candidateShares(),
        run.seconds(),
        report.chosenSettingId(),
        report.checks().stream()
            .map(x -> new GateCheck(x.name(), x.passed(), x.value(), x.threshold()))
            .toList(),
        metrics(report.outOfSample()),
        metrics(report.walkForward()),
        report.settingsBeatingNifty(),
        report.settingCount(),
        report.defaultMaxDrawdown(),
        run.diagnostics(),
        run.caveats());
  }

  private static GateMetrics metrics(com.auratrade.backtest.GateEvaluator.Metrics metrics) {
    return new GateMetrics(
        metrics.trades(),
        metrics.winRate(),
        metrics.expectancy(),
        metrics.profitFactor().orElse(null),
        metrics.totalNet());
  }

  record GateView(
      String strategy,
      boolean passed,
      LocalDate from,
      LocalDate oosStart,
      LocalDate to,
      String source,
      String benchmark,
      int settings,
      int candidateShares,
      long seconds,
      String chosenSetting,
      java.util.List<GateCheck> checks,
      GateMetrics outOfSample,
      GateMetrics walkForward,
      int settingsBeatingNifty,
      int settingCount,
      BigDecimal defaultMaxDrawdown,
      com.auratrade.backtest.StrategyFailureAnalyzer.Report diagnostics,
      java.util.List<String> caveats) {}

  record GateCheck(String name, boolean passed, String value, String threshold) {}

  record GateMetrics(
      int trades,
      BigDecimal winRate,
      BigDecimal expectancy,
      BigDecimal profitFactor,
      BigDecimal totalNet) {}

  /** Submit one independent portfolio backtest as a background job. */
  @PostMapping("/backtest/portfolio/jobs")
  @ResponseStatus(HttpStatus.ACCEPTED)
  ExecutionJobService.Snapshot submitPortfolio(@RequestBody PortfolioJobRequest body) {
    PortfolioSimulationService.Request request =
        new PortfolioSimulationService.Request(
            body.screen(),
            body.from(),
            body.to(),
            body.initialCapital(),
            body.maxPositions(),
            body.riskPct(),
            body.maxPositionPct(),
            body.atrMultiple(),
            body.maxHold(),
            body.slippageBps(),
            body.costs(),
            body.regime());
    return jobs.submit(
        "PORTFOLIO_BACKTEST",
        "Portfolio backtest · " + body.screen(),
        java.util.List.of(
            new ExecutionJobService.StageDefinition("prepare", "Prepare historical data", 1),
            new ExecutionJobService.StageDefinition(
                "signal-replay", "Replay signals across the share universe", 2),
            new ExecutionJobService.StageDefinition(
                "candidate-bars", "Load candidate price histories", 3),
            new ExecutionJobService.StageDefinition(
                "portfolio-simulation", "Simulate portfolio and calculate metrics", 4)),
        reporter -> portfolio.run(request, reporter));
  }

  record PortfolioJobRequest(
      String screen,
      LocalDate from,
      LocalDate to,
      BigDecimal initialCapital,
      int maxPositions,
      BigDecimal riskPct,
      BigDecimal maxPositionPct,
      BigDecimal atrMultiple,
      int maxHold,
      int slippageBps,
      boolean costs,
      boolean regime) {}

  @GetMapping("/execution-jobs/{id}")
  ExecutionJobService.Snapshot get(@PathVariable UUID id) {
    return jobs.get(id);
  }

  /** Stream persisted events; Last-Event-ID replays any events missed during a disconnect. */
  @GetMapping(path = "/execution-jobs/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  SseEmitter events(
      @PathVariable UUID id,
      @RequestHeader(name = "Last-Event-ID", required = false) String lastEventId) {
    long after = 0;
    if (lastEventId != null && !lastEventId.isBlank()) {
      try {
        after = Long.parseLong(lastEventId);
      } catch (NumberFormatException e) {
        throw new IllegalArgumentException("Last-Event-ID must be a numeric event id");
      }
    }
    return jobs.subscribe(id, after);
  }

  @PostMapping("/execution-jobs/{id}/cancel")
  CancelResult cancel(@PathVariable UUID id) {
    return new CancelResult(jobs.cancel(id));
  }

  record CancelResult(boolean cancellationRequested) {}
}
