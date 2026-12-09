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

  ReplayCapitalController(JdbcClient jdbc, SimulationRuntime runtime) {
    this.jdbc = jdbc;
    this.runtime = runtime;
  }

  record Portfolio(
      LocalDate session,
      Instant marketTime,
      ReplayCapitalModel.Settings settings,
      ReplayCapitalModel.Result result) {}

  @GetMapping("/api/v1/operations/simulation/capital")
  Portfolio portfolio(
      @RequestParam(defaultValue = "100000") BigDecimal capital,
      @RequestParam(defaultValue = "1") BigDecimal riskPct,
      @RequestParam(defaultValue = "20") BigDecimal positionPct,
      @RequestParam(defaultValue = "5") int maxPositions,
      @RequestParam(defaultValue = "0") int costBps) {
    ReplayCapitalModel.Settings settings;
    try {
      settings =
          new ReplayCapitalModel.Settings(
              capital,
              riskPct.movePointLeft(2),
              positionPct.movePointLeft(2),
              maxPositions,
              costBps);
    } catch (IllegalArgumentException failure) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, failure.getMessage());
    }
    var status = runtime.status();
    if (!status.fullMarket() || status.replayDate() == null || status.marketTime() == null) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "Start full-market replay first");
    }
    var events =
        jdbc.sql(
                """
                select h.id,h.instrument_id,o.market_time,o.stage='ENTRY',o.price,
                       (e.trade_plan->>'stop')::numeric,r.rank_in_run,e.score
                from replay_plan_outcome o
                join recommendation h on h.id=o.recommendation_id
                join recommendation_revision r on r.recommendation_id=h.id and r.revision=1
                join intraday_run_window w on w.run_id=r.run_id
                join strategy_evaluation e on e.run_id=r.run_id and e.instrument_id=h.instrument_id
                where h.style='INTRADAY' and h.signal_session=:date
                  and w.candle_source='UPSTOX' and o.market_time<=:now
                  and r.published_at<=:now
                """)
            .param("date", status.replayDate())
            .param("now", Timestamp.from(status.marketTime()))
            .query((rs, n) ->
                new ReplayCapitalModel.Event(
                    rs.getLong(1),
                    rs.getLong(2),
                    rs.getTimestamp(3).toInstant(),
                    rs.getBoolean(4),
                    rs.getBigDecimal(5),
                    rs.getBigDecimal(6),
                    rs.getInt(7),
                    rs.getBigDecimal(8)))
            .list();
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
        ReplayCapitalModel.calculate(settings, events, marks, boundaries));
  }
}
