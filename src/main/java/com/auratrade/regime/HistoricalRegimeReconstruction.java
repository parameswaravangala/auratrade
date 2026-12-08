package com.auratrade.regime;

import com.auratrade.marketdata.CandleSeriesReader.IndexHistory;
import com.auratrade.marketdata.CandleSeriesReader.RegimeBar;
import com.auratrade.marketdata.SimulationMasterData;
import com.auratrade.marketdata.TradingCalendar;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** Reuses the existing NIFTY methodology without treating a new calculation as an old snapshot. */
@Service
@Profile("simulation")
public class HistoricalRegimeReconstruction {
  private final SimulationMasterData master;
  private final TradingCalendar calendar;

  HistoricalRegimeReconstruction(SimulationMasterData master, TradingCalendar calendar) {
    this.master = master;
    this.calendar = calendar;
  }

  public record Result(
      LocalDate session, RegimeReading reading, String inputHash, Instant maxIngestedAt) {}

  public Result reconstruct(LocalDate session, Instant asOf) {
    var method = new NiftyTrendMethodology();
    LocalDate earliest = session;
    for (int i = 1; i < method.inputs().maxBars(); i++) {
      earliest = calendar.previousTradingDay(earliest);
    }
    var history = master.knownIndexHistory(earliest, session, asOf);
    return calculate(calendar, history, earliest, session, asOf, Instant.now());
  }

  static Result calculate(
      TradingCalendar calendar,
      IndexHistory history,
      LocalDate earliest,
      LocalDate session,
      Instant asOf,
      Instant reconstructedAt) {
    var method = new NiftyTrendMethodology();
    LocalDate start = earliest;
    if (history.firstDate() != null && history.firstDate().isAfter(start)) {
      start = history.firstDate();
    }
    var expected = calendar.tradingDaysBetween(start, session);
    var byDate =
        history.bars().stream()
            .filter(b -> !b.ingestedAt().isAfter(asOf))
            .filter(b -> expected.contains(b.candle().tradingDate()))
            .collect(Collectors.toMap(b -> b.candle().tradingDate(), b -> b));
    var missing = expected.stream().filter(d -> !byDate.containsKey(d)).toList();
    var bars = expected.stream().map(byDate::get).filter(java.util.Objects::nonNull).toList();
    var data =
        new RegimeData(
            history.instrumentId(),
            history.symbol(),
            "UPSTOX",
            "ADJUSTED",
            session,
            expected,
            bars.stream().map(RegimeBar::candle).toList(),
            missing);
    var reading = method.read(data);
    Map<String, Object> features = new HashMap<>(reading.features());
    features.put("replayRegimeProvenance", "RECONSTRUCTED_KNOWN_INPUTS");
    features.put("reconstructedAt", reconstructedAt.toString());
    features.put("knowledgeCutoff", asOf.toString());
    features.put("candleVersions", "CURRENT_STORED_VERSIONS_NOT_REVISION_ARCHIVE");
    var labelled =
        new RegimeReading(
            reading.state(),
            reading.unknownReason(),
            reading.confidence(),
            reading.calibration(),
            reading.barsUsed(),
            reading.dataAsOf(),
            reading.complete(),
            reading.missingSessions(),
            features);
    return new Result(
        session,
        labelled,
        RegimeInputHash.calculate(method, data, history.segment(), bars),
        bars.stream().map(RegimeBar::ingestedAt).max(Comparator.naturalOrder()).orElse(null));
  }
}
