package com.auratrade.intelligence;

import com.auratrade.platform.time.MarketClock;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Current execution evidence for the exact evaluated plans in an immutable report. */
@Service
final class EodExecutionEvidence {
  record Plan(
      long runId,
      long instrumentId,
      String strategyId,
      String symbol,
      Long recommendationId,
      Integer revision,
      Long accountId,
      Long orderId,
      String orderStatus,
      String statusNote,
      BigDecimal fillPrice,
      Instant filledAt,
      Long openShares,
      long linkedExitShares,
      BigDecimal linkedRealizedPnl,
      LocalDate markSession,
      BigDecimal markPrice,
      BigDecimal openMarkedPnl,
      String shadowEntry,
      String shadowExit) {}

  private final JdbcClient jdbc;

  private final MarketClock clock;

  EodExecutionEvidence(JdbcClient jdbc, MarketClock clock) {
    this.clock = clock;
    this.jdbc = jdbc;
  }

  List<Plan> find(long reportId) {
    return jdbc.sql(
            """
            with report_plans as (
              select distinct (input->>'runId')::bigint as run_id,
                     (input->>'instrumentId')::bigint as instrument_id,
                     (input->>'recommendationId')::bigint as recommendation_id,
                     (input->>'revision')::int as revision,
                     input->>'strategyId' as strategy_id
              from eod_intelligence_report report
              cross join lateral jsonb_array_elements(report.evidence) input
              where report.id = :report and input->>'evaluationStatus' = 'PASSED'
            )
            select plan.*, evaluation.symbol, orders.account_id, orders.id as order_id,
                   orders.status, orders.status_note, orders.fill_price, orders.filled_at,
                   position.quantity as open_shares, exits.shares as linked_exit_shares,
                   exits.realized as linked_realized_pnl,
                   mark.session as mark_session, mark.close as mark_price,
                   (mark.close - position.entry_price) * position.quantity
                     - position.entry_costs as open_marked_pnl,
                   replay_entry.outcome as shadow_entry, replay_exit.outcome as shadow_exit
            from report_plans plan
            join strategy_evaluation evaluation using (run_id, instrument_id)
            join strategy_run run on run.id = plan.run_id
            left join paper_strategy_authorization approval using (run_id, instrument_id)
            left join paper_order orders on orders.id = approval.entry_order_id
            left join paper_position position on position.strategy_entry_order_id = orders.id
            left join lateral (
              select coalesce(sum(trade.quantity), 0) as shares, sum(trade.net_pnl) as realized
              from paper_strategy_exit exit
              join paper_trade trade on trade.id = exit.paper_trade_id
              where exit.entry_order_id = orders.id
            ) exits on true
            left join lateral (
              select (candle.ts at time zone 'Asia/Kolkata')::date as session, candle.close
              from candle
              where candle.instrument_id = position.instrument_id
                and candle.bar_interval = 'DAY' and candle.source = run.provider
                and candle.ts >= (cast(position.entry_date as timestamp) at time zone 'Asia/Kolkata')
                and candle.ts < :asOf and candle.history_confirmed_at <= :asOf
                and candle.ingested_at <= :asOf
                and not exists (
                  select 1 from paper_review review
                  where review.account_id = position.account_id and review.instrument_id = position.instrument_id
                    and review.status = 'OPEN'
                )
              order by candle.ts desc limit 1
            ) mark on true
            left join replay_plan_outcome replay_entry on replay_entry.recommendation_id = plan.recommendation_id
              and replay_entry.evaluated_revision = plan.revision and replay_entry.stage = 'ENTRY'
            left join replay_plan_outcome replay_exit on replay_exit.recommendation_id = plan.recommendation_id
              and replay_exit.evaluated_revision = plan.revision and replay_exit.stage = 'EXIT'
            order by plan.strategy_id, evaluation.symbol, plan.run_id, orders.id
            """)
        .param("report", reportId)
        .param("asOf", Timestamp.from(clock.instant()))
        .query((row, n) -> {
          Timestamp filledAt = row.getTimestamp("filled_at");
          return new Plan(
              row.getLong("run_id"),
              row.getLong("instrument_id"),
              row.getString("strategy_id"),
              row.getString("symbol"),
              row.getObject("recommendation_id", Long.class),
              row.getObject("revision", Integer.class),
              row.getObject("account_id", Long.class),
              row.getObject("order_id", Long.class),
              row.getString("status"),
              row.getString("status_note"),
              row.getBigDecimal("fill_price"),
              filledAt == null ? null : filledAt.toInstant(),
              row.getObject("open_shares", Long.class),
              row.getLong("linked_exit_shares"),
              row.getBigDecimal("linked_realized_pnl"),
              row.getObject("mark_session", LocalDate.class),
              row.getBigDecimal("mark_price"),
              row.getBigDecimal("open_marked_pnl"),
              row.getString("shadow_entry"),
              row.getString("shadow_exit"));
        })
        .list();
  }
}
