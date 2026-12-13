package com.auratrade.intelligence;

import com.auratrade.marketdata.Candle;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Independent research outcome journal keyed to canonical recommendations. */
@Service
@Profile("simulation")
class ReplayPlanOutcomes {
  private final JdbcClient jdbc;

  ReplayPlanOutcomes(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  private record Plan(
      long id,
      int revision,
      long instrumentId,
      Instant publishedAt,
      Instant validUntil,
      String state,
      BigDecimal entry,
      BigDecimal cap,
      BigDecimal stop,
      BigDecimal target,
      Instant enteredAt) {}

  @Transactional
  public void assess(IntradayWindowReader.Window window, boolean sessionEnd) {
    Instant now = window.start().plusSeconds(60);
    Map<Long, Candle> bars = new HashMap<>();
    for (var member : window.members()) {
      if (!member.history().isEmpty()) {
        var update = member.history().getLast();
        if (update.completed()
            && update.volumeComplete()
            && update.candle().ts().equals(window.start())) {
          bars.put(member.instrumentId(), update.candle());
        }
      }
    }
    var plans =
        jdbc.sql(
                """
                select h.id,h.instrument_id,h.first_published_at,p.valid_until,p.state,
                       (e.trade_plan->>'entry')::numeric,(e.trade_plan->>'maxEntry')::numeric,
                       (e.trade_plan->>'stop')::numeric,(e.trade_plan->>'target')::numeric,
                       a.market_time, p.revision
                from recommendation h
                cross join lateral (
                  select * from recommendation_revision where recommendation_id=h.id
                  order by revision desc limit 1
                ) p
                join strategy_evaluation e on e.run_id=p.run_id and e.instrument_id=p.instrument_id
                join intraday_run_window w on w.run_id=p.run_id
                left join replay_plan_outcome a on a.recommendation_id=h.id and a.stage='ENTRY'
                left join replay_plan_outcome x on x.recommendation_id=h.id and x.stage='EXIT'
                where h.style='INTRADAY' and h.signal_session=:date
                  and w.candle_source='UPSTOX' and x.recommendation_id is null
                  and (a.recommendation_id is not null or p.state='PUBLISHED')
                order by h.id
                """)
            .param("date", window.session())
            .query((rs, n) -> {
              Timestamp entered = rs.getTimestamp(10);
              return new Plan(
                  rs.getLong(1),
                  rs.getInt(11),
                  rs.getLong(2),
                  rs.getTimestamp(3).toInstant(),
                  rs.getTimestamp(4).toInstant(),
                  rs.getString(5),
                  rs.getBigDecimal(6),
                  rs.getBigDecimal(7),
                  rs.getBigDecimal(8),
                  rs.getBigDecimal(9),
                  entered == null ? null : entered.toInstant());
            })
            .list();
    for (var plan : plans) {
      Candle bar = bars.get(plan.instrumentId());
      if (bar == null || bar.ts().isBefore(plan.publishedAt())) continue;
      if (plan.enteredAt() == null) {
        if (!now.isBefore(plan.validUntil()) || sessionEnd) continue;
        ReplayBarOutcomePolicy.entry(bar, plan.entry(), plan.cap())
            .ifPresent(d -> append(plan, "ENTRY", bar, now, d));
      } else if (!bar.ts().isBefore(plan.enteredAt())) {
        ReplayBarOutcomePolicy.exit(bar, plan.stop(), plan.target(), sessionEnd)
            .ifPresent(d -> append(plan, "EXIT", bar, now, d));
      }
    }
  }

  private void append(
      Plan plan, String stage, Candle bar, Instant now, ReplayBarOutcomePolicy.Decision decision) {
    jdbc.sql(
            """
            insert into replay_plan_outcome
              (recommendation_id,evaluated_revision,stage,outcome,candle_time,market_time,price,
               open,high,low,close,volume,policy)
            values (:id,:revision,:stage,:outcome,:time,:market,:price,
                    :open,:high,:low,:close,:volume,'CLOSE_ENTRY_OHLC_V1')
            on conflict (recommendation_id,stage) do nothing
            """)
        .param("id", plan.id())
        .param("revision", plan.revision())
        .param("stage", stage)
        .param("outcome", decision.outcome())
        .param("time", Timestamp.from(bar.ts()))
        .param("market", Timestamp.from(now))
        .param("price", decision.price(), java.sql.Types.NUMERIC)
        .param("open", bar.open())
        .param("high", bar.high())
        .param("low", bar.low())
        .param("close", bar.close())
        .param("volume", bar.volume())
        .update();
  }
}
