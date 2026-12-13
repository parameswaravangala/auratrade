package com.auratrade.intelligence;

import com.auratrade.backtest.ReplayCapitalModel;
import com.auratrade.marketdata.SimulationRuntime;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Read-only what-if portfolio accounting from the current replay outcome journal. */
@RestController
@Profile("simulation")
final class ReplayCapitalController {
  private final JdbcClient jdbc;
  private final SimulationRuntime runtime;
  private final ReplaySignalReader signals;

  ReplayCapitalController(JdbcClient jdbc, SimulationRuntime runtime, ReplaySignalReader signals) {
    this.jdbc = jdbc;
    this.runtime = runtime;
    this.signals = signals;
  }

  record Portfolio(
      LocalDate session,
      Instant marketTime,
      ReplayCapitalModel.Settings settings,
      String executionPolicy,
      long eligibleSignals,
      long excludedUnknownLineage,
      long conditionalEntries,
      long exitsWithheldAfterGap,
      ReplayCapitalModel.Result result) {}

  @GetMapping("/api/v1/operations/simulation/capital")
  Portfolio portfolio(
      @RequestParam(defaultValue = "100000") BigDecimal capital,
      @RequestParam(defaultValue = "1") BigDecimal riskPct,
      @RequestParam(defaultValue = "20") BigDecimal positionPct,
      @RequestParam(defaultValue = "5") int maxPositions,
      @RequestParam(defaultValue = "0") int costBps,
      @RequestParam(defaultValue = "5") int slippageBps,
      @RequestParam(defaultValue = "0") int spreadBps,
      @RequestParam(defaultValue = "1") BigDecimal participationPct) {
    ReplayCapitalModel.Settings settings;
    try {
      settings =
          new ReplayCapitalModel.Settings(
              capital,
              riskPct.movePointLeft(2),
              positionPct.movePointLeft(2),
              maxPositions,
              costBps,
              slippageBps,
              spreadBps,
              participationPct.movePointLeft(2));
    } catch (IllegalArgumentException failure) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, failure.getMessage());
    }
    var status = runtime.status();
    if (!status.fullMarket() || status.replayDate() == null || status.marketTime() == null) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "Start full-market replay first");
    }
    var eligible = signals.at(status.replayDate(), status.marketTime());
    var events = new ArrayList<ReplayCapitalModel.Event>();
    long excluded = 0;
    long conditional = 0;
    long withheld = 0;
    for (var signal : eligible) {
      if (signal.unknownLineage()) excluded++;
      if (signal.conditionalEntry()) conditional++;
      if (!signal.clean()) continue;
      events.add(signal.event(signal.entry(), true));
      if (signal.exit() != null) {
        events.add(signal.event(signal.exit(), false));
      } else if (signal.postEntryGap()) {
        // Unknown path after a missed minute: held and uncertain, never released or certified.
        events.add(signal.uncertainty(signal.firstPostEntryGap()));
        withheld++;
      }
    }
    var marks =
        jdbc.sql(
                """
                select pin.instrument_id,w.window_end,min(pin.close)
                from intraday_evaluation_evidence pin
                join intraday_run_window w on w.run_id=pin.run_id
                join strategy_run s on s.id=pin.run_id
                where w.membership_date=:date and w.candle_source='UPSTOX'
                  and w.window_end<=:now and s.completed_at<=:now
                  and pin.observed_at<=:now and pin.volume_complete and pin.volume>0
                  and exists (
                    select 1 from replay_plan_outcome a
                    join replay_signal signal on signal.recommendation_id=a.recommendation_id
                      and signal.publication_revision=a.evaluated_revision
                    join recommendation h on h.id=a.recommendation_id
                    where h.instrument_id=pin.instrument_id and h.signal_session=:date
                      and a.stage='ENTRY' and a.market_time<=w.window_end
                  )
                group by pin.instrument_id,w.window_end
                having min(pin.close)=max(pin.close)
                """)
            .param("date", status.replayDate())
            .param("now", Timestamp.from(status.marketTime()))
            .query((rs, n) ->
                new ReplayCapitalModel.Mark(
                    rs.getLong(1), rs.getTimestamp(2).toInstant(), rs.getBigDecimal(3)))
            .list();
    var boundaries = new ArrayList<Instant>();
    Instant open = status.replayDate().atTime(9, 15).atZone(MarketZones.IST).toInstant();
    for (Instant at = open; !at.isAfter(status.marketTime()); at = at.plusSeconds(60)) {
      boundaries.add(at);
    }
    return new Portfolio(
        status.replayDate(),
        status.marketTime(),
        settings,
        ReplayCapitalModel.EXECUTION_POLICY,
        eligible.size(),
        excluded,
        conditional,
        withheld,
        ReplayCapitalModel.calculate(settings, events, marks, boundaries));
  }
}
