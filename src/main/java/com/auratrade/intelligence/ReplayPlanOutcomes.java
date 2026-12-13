package com.auratrade.intelligence;

import com.auratrade.marketdata.Candle;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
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
      Instant validUntil,
      String policy,
      BigDecimal entry,
      BigDecimal cap,
      BigDecimal stop,
      BigDecimal target,
      Instant enteredAt,
      Instant enteredBarAt) {}

  @Transactional
  public void assess(IntradayWindowReader.Window window, boolean sessionEnd) {
    Instant now = window.start().plusSeconds(60);
    capturePublications(window.session(), now);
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
                select h.id,h.instrument_id,p.valid_until,signal.outcome_policy,
                       (e.trade_plan->>'entry')::numeric,(e.trade_plan->>'maxEntry')::numeric,
                       (e.trade_plan->>'stop')::numeric,(e.trade_plan->>'target')::numeric,
                       a.market_time, p.revision, a.candle_time
                from replay_signal signal
                join recommendation h on h.id=signal.recommendation_id
                join recommendation_revision p on p.recommendation_id=signal.recommendation_id
                  and p.revision=signal.publication_revision
                join strategy_evaluation e on e.run_id=p.run_id and e.instrument_id=p.instrument_id
                left join replay_plan_outcome a on a.recommendation_id=h.id and a.stage='ENTRY'
                left join replay_plan_outcome x on x.recommendation_id=h.id and x.stage='EXIT'
                where h.signal_session=:date and p.published_at<=:start and x.recommendation_id is null
                  and (
                    a.evaluated_revision=p.revision or
                    (a.recommendation_id is null and not exists (
                      select 1 from recommendation_revision terminal
                      where terminal.recommendation_id=h.id and terminal.published_at<=:start
                        and terminal.revision>p.revision
                        and terminal.state in ('EXPIRED','WITHDRAWN','INVALIDATED','STALE')
                    ))
                  )
                order by h.id
                """)
            .param("date", window.session())
            .param("start", Timestamp.from(window.start()))
            .query((rs, n) -> {
              Timestamp entered = rs.getTimestamp(9);
              Timestamp enteredBar = rs.getTimestamp(11);
              return new Plan(
                  rs.getLong(1),
                  rs.getInt(10),
                  rs.getLong(2),
                  rs.getTimestamp(3).toInstant(),
                  rs.getString(4),
                  rs.getBigDecimal(5),
                  rs.getBigDecimal(6),
                  rs.getBigDecimal(7),
                  rs.getBigDecimal(8),
                  entered == null ? null : entered.toInstant(),
                  enteredBar == null ? null : enteredBar.toInstant());
            })
            .list();
    for (var plan : plans) {
      boolean entering = plan.enteredAt() == null;
      if (entering
          ? !now.isBefore(plan.validUntil()) || sessionEnd
          : window.start().isBefore(plan.enteredAt())) {
        continue;
      }
      Candle bar = bars.get(plan.instrumentId());
      if (bar == null) {
        recordCoverageGap(plan.id(), window.start(), "MISSING_OR_INCOMPLETE_BAR");
      } else if (bar.volume() <= 0) {
        recordCoverageGap(plan.id(), window.start(), "NO_TRADED_VOLUME");
      } else if (entering) {
        ReplayBarOutcomePolicy.entry(bar, plan.entry(), plan.cap())
            .ifPresent(d -> append(plan, "ENTRY", bar, now, d));
      } else if (!missedMinuteAfterEntry(plan)) {
        // A missing minute after entry means the path to this bar is unknown: a later stop or
        // target could have happened inside the gap. The exit is withheld, never estimated.
        ReplayBarOutcomePolicy.exit(bar, plan.stop(), plan.target(), sessionEnd)
            .ifPresent(d -> append(plan, "EXIT", bar, now, d));
      }
    }
  }

  private boolean missedMinuteAfterEntry(Plan plan) {
    return jdbc.sql(
            """
            select exists(select 1 from replay_signal_coverage
              where recommendation_id=:id and candle_time>:entered)
            """)
        .param("id", plan.id())
        .param("entered", Timestamp.from(plan.enteredBarAt()))
        .query(Boolean.class)
        .single();
  }

  private void capturePublications(LocalDate session, Instant cutoff) {
    jdbc.sql(
            """
            insert into replay_signal (recommendation_id, publication_revision, outcome_policy)
            select distinct on (h.id) h.id, p.revision, 'CLOSE_ENTRY_OHLC_V1'
            from recommendation h
            join recommendation_revision p on p.recommendation_id=h.id
            join intraday_run_window w on w.run_id=p.run_id
            where h.style='INTRADAY' and h.signal_session=:session and p.session_date=:session
              and p.state='PUBLISHED' and p.published_at<=:cutoff and w.candle_source='UPSTOX'
              and not exists (select 1 from replay_signal prior where prior.recommendation_id=h.id)
            order by h.id, p.revision
            on conflict (recommendation_id) do nothing
            """)
        .param("session", session)
        .param("cutoff", Timestamp.from(cutoff))
        .update();
  }

  /**
   * Marks a replay minute the driver skipped. Every signal of the session that has no exit yet gets
   * a gap at that minute, so a later target cannot be attributed across it.
   */
  @Transactional
  public void recordOmittedFrame(LocalDate session, Instant candleTime) {
    jdbc.sql(
            """
            insert into replay_signal_coverage (recommendation_id, candle_time, reason)
            select signal.recommendation_id, :at, 'FRAME_NOT_REPLAYED'
            from replay_signal signal
            join recommendation h on h.id=signal.recommendation_id
            where h.signal_session=:session
              and not exists (select 1 from replay_plan_outcome x
                where x.recommendation_id=signal.recommendation_id and x.stage='EXIT')
            on conflict (recommendation_id, candle_time) do nothing
            """)
        .param("session", session)
        .param("at", Timestamp.from(candleTime))
        .update();
  }

  private void recordCoverageGap(long recommendationId, Instant candleTime, String reason) {
    jdbc.sql(
            """
            insert into replay_signal_coverage (recommendation_id, candle_time, reason)
            values (:id, :at, :reason)
            on conflict (recommendation_id, candle_time) do nothing
            """)
        .param("id", recommendationId)
        .param("at", Timestamp.from(candleTime))
        .param("reason", reason)
        .update();
  }

  private void append(
      Plan plan, String stage, Candle bar, Instant now, ReplayBarOutcomePolicy.Decision decision) {
    jdbc.sql(
            """
            insert into replay_plan_outcome
              (recommendation_id,evaluated_revision,stage,outcome,candle_time,market_time,price,
               open,high,low,close,volume,policy)
            values (:id,:revision,:stage,:outcome,:time,:market,:price,
                    :open,:high,:low,:close,:volume,:policy)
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
        .param("policy", plan.policy())
        .update();
  }
}
