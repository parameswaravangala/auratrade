package com.auratrade.intelligence;

import com.auratrade.backtest.ReplayCapitalModel;
import com.auratrade.marketdata.SimulationRuntime;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Independent modeled results from the same published signals used for capital accounting. */
@RestController
@Profile("simulation")
final class ReplayPerformanceController {
  private static final MathContext MC = MathContext.DECIMAL128;

  private record Strategy(String id, String version) {}

  private final ReplaySignalReader signals;
  private final SimulationRuntime runtime;

  ReplayPerformanceController(ReplaySignalReader signals, SimulationRuntime runtime) {
    this.signals = signals;
    this.runtime = runtime;
  }

  record Metrics(
      String strategy,
      String version,
      long published,
      long entered,
      long resolved,
      long wins,
      long losses,
      long breakeven,
      long ambiguous,
      long awaitingExit,
      long exitsWithheldAfterGap,
      long conditionalEntries,
      long notEntered,
      long unknownLineage,
      long signalsWithCoverageGaps,
      BigDecimal winRatePct,
      BigDecimal averageGrossReturnPct,
      BigDecimal averageRealizedR,
      long netModeled,
      BigDecimal averageNetReturnPct) {}

  record Performance(
      LocalDate session,
      Instant marketTime,
      List<Metrics> strategies,
      ReplayCapitalModel.ExecutionAssumptions assumptions,
      String executionPolicy) {}

  @GetMapping("/api/v1/operations/simulation/performance")
  Performance performance(
      @RequestParam(defaultValue = "0") int costBps,
      @RequestParam(defaultValue = "5") int slippageBps,
      @RequestParam(defaultValue = "0") int spreadBps,
      @RequestParam(defaultValue = "1") BigDecimal participationPct) {
    ReplayCapitalModel.ExecutionAssumptions assumptions;
    try {
      assumptions =
          new ReplayCapitalModel.ExecutionAssumptions(
              costBps, slippageBps, spreadBps, participationPct.movePointLeft(2));
    } catch (IllegalArgumentException failure) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, failure.getMessage());
    }
    var status = runtime.status();
    if (!status.fullMarket() || status.replayDate() == null || status.marketTime() == null) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "Start full-market replay first");
    }
    var rows =
        signals.at(status.replayDate(), status.marketTime()).stream()
            .collect(
                Collectors.groupingBy(
                    signal -> new Strategy(signal.strategy(), signal.version()),
                    LinkedHashMap::new,
                    Collectors.toList()));
    return new Performance(
        status.replayDate(),
        status.marketTime(),
        rows.entrySet().stream().map(group -> summarize(group, assumptions)).toList(),
        assumptions,
        ReplayCapitalModel.EXECUTION_POLICY);
  }

  private static Metrics summarize(
      Map.Entry<Strategy, List<ReplaySignalReader.Signal>> group,
      ReplayCapitalModel.ExecutionAssumptions assumptions) {
    long entered = 0;
    long wins = 0;
    long losses = 0;
    long breakeven = 0;
    long ambiguous = 0;
    long awaiting = 0;
    long withheld = 0;
    long conditional = 0;
    long notEntered = 0;
    long unknown = 0;
    long gaps = 0;
    long netCount = 0;
    long riskCount = 0;
    BigDecimal grossSum = BigDecimal.ZERO;
    BigDecimal riskSum = BigDecimal.ZERO;
    BigDecimal netSum = BigDecimal.ZERO;
    for (var signal : group.getValue()) {
      if (signal.coverageGap()) gaps++;
      if (signal.unknownLineage()) unknown++;
      if (signal.conditionalEntry()) {
        // A minute before entry was missing: the entry is an observed estimate, kept out of clean
        // metrics.
        conditional++;
        continue;
      }
      if (signal.entry() == null) {
        if (!signal.unknownLineage()) notEntered++;
        continue;
      }
      entered++;
      if (signal.exit() == null) {
        if (signal.postEntryGap()) withheld++;
        else if (!signal.unknownLineage()) awaiting++;
        continue;
      }
      if (signal.exit().price() == null) {
        ambiguous++;
        continue;
      }
      BigDecimal entry = signal.entry().price();
      BigDecimal profit = signal.exit().price().subtract(entry);
      int sign = profit.signum();
      if (sign > 0) wins++;
      if (sign < 0) losses++;
      if (sign == 0) breakeven++;
      grossSum = grossSum.add(profit.divide(entry, MC).movePointRight(2));
      if (entry.compareTo(signal.stop()) != 0) {
        riskCount++;
        riskSum = riskSum.add(profit.divide(entry.subtract(signal.stop()), MC));
      }
      var net =
          ReplayCapitalModel.independentNetReturn(
              assumptions, signal.event(signal.entry(), true), signal.event(signal.exit(), false));
      if (net.isPresent()) {
        netCount++;
        netSum = netSum.add(net.orElseThrow());
      }
    }
    long resolved = wins + losses + breakeven;
    return new Metrics(
        group.getKey().id(),
        group.getKey().version(),
        group.getValue().size(),
        entered,
        resolved,
        wins,
        losses,
        breakeven,
        ambiguous,
        awaiting,
        withheld,
        conditional,
        notEntered,
        unknown,
        gaps,
        average(BigDecimal.valueOf(wins).movePointRight(2), resolved, 2),
        average(grossSum, resolved, 4),
        average(riskSum, riskCount, 4),
        netCount,
        average(netSum, netCount, 4));
  }

  private static BigDecimal average(BigDecimal total, long samples, int precision) {
    return samples == 0
        ? null
        : total.divide(BigDecimal.valueOf(samples), precision, RoundingMode.HALF_UP);
  }
}
