package com.auratrade.intelligence;

import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.LiveCandleUpdate;
import com.auratrade.marketdata.SimulationMasterData;
import com.auratrade.platform.time.MarketZones;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Reads one synchronized historical window without writing to either database. */
@Component
@Profile("simulation")
final class HistoricalIntradayWindowReader {
  private final SimulationMasterData master;

  HistoricalIntradayWindowReader(SimulationMasterData master) {
    this.master = master;
  }

  IntradayWindowReader.Window read(Instant start) {
    var session = start.atZone(MarketZones.IST).toLocalDate();
    var universe = master.universe(session);
    Map<Long, List<LiveCandleUpdate>> histories = new HashMap<>();
    for (var bar : master.window(universe, start)) {
      histories
          .computeIfAbsent(bar.instrumentId(), ignored -> new ArrayList<>())
          .add(
              new LiveCandleUpdate(
                  bar.instrumentId(),
                  Interval.MINUTE_1,
                  bar.candle(),
                  true,
                  true,
                  LiveCandleUpdate.Origin.REPLAY));
    }
    return new IntradayWindowReader.Window(
        session,
        start,
        "UPSTOX",
        universe.members().stream()
            .map(m ->
                new IntradayWindowReader.Member(
                    m.isin(),
                    m.symbol(),
                    m.instrumentId(),
                    List.copyOf(histories.getOrDefault(m.instrumentId(), List.of()))))
            .toList());
  }
}
