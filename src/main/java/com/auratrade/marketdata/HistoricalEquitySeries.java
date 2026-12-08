package com.auratrade.marketdata;

import com.auratrade.platform.time.MarketZones;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** Historical EOD indicator inputs; never adjusts same-session execution prices. */
@Service
@Profile("simulation")
public class HistoricalEquitySeries {
  private final SimulationMasterData master;
  private final TradingCalendar calendar;

  HistoricalEquitySeries(SimulationMasterData master, TradingCalendar calendar) {
    this.master = master;
    this.calendar = calendar;
  }

  public record Series(
      long instrumentId,
      Instant knowledgeCutoff,
      LocalDate through,
      List<LocalDate> missingSessions,
      List<Candle> raw,
      List<Candle> adjusted,
      List<SimulationMasterData.AdjustmentObservation> adjustmentEvidence,
      boolean unresolvedAdjustments,
      String adjustmentCoverage) {}

  public Series read(long instrumentId, Instant asOf, int lookback) {
    if (instrumentId <= 0 || lookback < 1 || lookback > 1000) {
      throw new IllegalArgumentException("Invalid historical EOD window");
    }
    LocalDate session = asOf.atZone(MarketZones.IST).toLocalDate();
    // Intraday research uses only earlier sessions; today's EOD is not yet an input.
    LocalDate through = calendar.previousTradingDay(session);
    LocalDate from = through;
    for (int i = 1; i < lookback; i++) {
      from = calendar.previousTradingDay(from);
    }
    var raw = master.knownEquityHistory(instrumentId, from, through, asOf);
    var evidence = master.knownAdjustments(instrumentId, asOf);
    var dates = raw.stream().map(Candle::tradingDate).collect(java.util.stream.Collectors.toSet());
    if (dates.size() != raw.size()) {
      throw new IllegalArgumentException("Duplicate historical EOD session");
    }
    var expected = calendar.tradingDaysBetween(from, through);
    if (!expected.containsAll(dates)) {
      throw new IllegalArgumentException("Unexpected historical EOD session");
    }
    var missing = expected.stream().filter(d -> !dates.contains(d)).toList();
    boolean unresolved =
        evidence.stream()
            .anyMatch(e ->
                !e.removed() && !e.status().equals("ACTIVE") && !e.status().equals("REJECTED"));
    return new Series(
        instrumentId,
        asOf,
        through,
        missing,
        List.copyOf(raw),
        adjust(raw, evidence, asOf),
        List.copyOf(evidence),
        unresolved,
        "OBSERVED_LEDGER_ONLY_NOT_COMPLETE_HISTORY");
  }

  static List<Candle> adjust(
      List<Candle> raw,
      List<SimulationMasterData.AdjustmentObservation> evidence,
      Instant asOf) {
    LocalDate date = asOf.atZone(MarketZones.IST).toLocalDate();
    var factors =
        evidence.stream()
            .filter(e -> !e.observedAt().isAfter(asOf) && !e.exDate().isAfter(date))
            .filter(e -> !e.removed() && e.status().equals("ACTIVE") && e.factor() != null)
            .map(e -> new PriceAdjustments.Factor(e.exDate(), e.factor()))
            .toList();
    return PriceAdjustments.apply(raw, factors);
  }
}
