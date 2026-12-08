package com.auratrade.intelligence;

import com.auratrade.marketdata.SimulationRuntime;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Read-only research results for the current isolated historical replay session. */
@RestController
@Profile("simulation")
final class ReplayPerformanceController {
  private final JdbcClient jdbc;
  private final SimulationRuntime runtime;

  ReplayPerformanceController(JdbcClient jdbc, SimulationRuntime runtime) {
    this.jdbc = jdbc;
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
      long notEntered,
      BigDecimal winRatePct,
      BigDecimal averageGrossReturnPct,
      BigDecimal averageRealizedR) {}

  record Performance(LocalDate session, Instant marketTime, List<Metrics> strategies) {}

  @GetMapping("/api/v1/operations/simulation/performance")
  Performance performance() {
    var status = runtime.status();
    if (!status.fullMarket() || status.replayDate() == null || status.marketTime() == null) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "Start full-market replay first");
    }
    var rows =
        jdbc.sql(
                """
                with plans as (
                  select h.strategy_id,h.strategy_version,h.id,a.price as entry_price,
                         x.price as exit_price,x.outcome as exit_outcome,
                         (e.trade_plan->>'stop')::numeric as stop_price
                  from recommendation h
                  join recommendation_revision r on r.recommendation_id=h.id and r.revision=1
                  join intraday_run_window w on w.run_id=r.run_id
                  join strategy_evaluation e on e.run_id=r.run_id and e.instrument_id=h.instrument_id
                  left join replay_plan_outcome a on a.recommendation_id=h.id
                    and a.stage='ENTRY' and a.market_time<=:now
                  left join replay_plan_outcome x on x.recommendation_id=h.id
                    and x.stage='EXIT' and x.market_time<=:now
                  where h.style='INTRADAY' and h.signal_session=:date
                    and w.candle_source='UPSTOX' and r.published_at<=:now
                ), totals as (
                  select strategy_id,strategy_version,count(*) as published,
                    count(entry_price) as entered,
                    count(exit_price) as resolved,
                    count(*) filter (where exit_price>entry_price) as wins,
                    count(*) filter (where exit_price<entry_price) as losses,
                    count(*) filter (where exit_price=entry_price) as breakeven,
                    count(*) filter (where exit_outcome='AMBIGUOUS') as ambiguous,
                    count(*) filter (where entry_price is not null and exit_outcome is null) as awaiting_exit,
                    count(*) filter (where entry_price is null) as not_entered,
                    avg(100*(exit_price-entry_price)/nullif(entry_price,0)) as gross_return,
                    avg((exit_price-entry_price)/nullif(entry_price-stop_price,0)) as realized_r
                  from plans group by strategy_id,strategy_version
                )
                select strategy_id,strategy_version,published,entered,resolved,wins,losses,
                       breakeven,ambiguous,awaiting_exit,not_entered,
                       round(100.0*wins/nullif(resolved,0),2),
                       round(gross_return,4),round(realized_r,4)
                from totals order by strategy_id,strategy_version
                """)
            .param("date", status.replayDate())
            .param("now", Timestamp.from(status.marketTime()))
            .query((rs, n) ->
                new Metrics(
                    rs.getString(1),
                    rs.getString(2),
                    rs.getLong(3),
                    rs.getLong(4),
                    rs.getLong(5),
                    rs.getLong(6),
                    rs.getLong(7),
                    rs.getLong(8),
                    rs.getLong(9),
                    rs.getLong(10),
                    rs.getLong(11),
                    rs.getBigDecimal(12),
                    rs.getBigDecimal(13),
                    rs.getBigDecimal(14)))
            .list();
    return new Performance(status.replayDate(), status.marketTime(), rows);
  }
}
