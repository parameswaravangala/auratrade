package com.auratrade.paperbroker;

import com.auratrade.strategy.TradePlan;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** Loads the exact plan attached to a completed swing evaluation. */
final class PaperPlanSelection {
  record Selected(
      long runId,
      long instrumentId,
      String provider,
      String strategyId,
      String strategyVersion,
      LocalDate signalDate,
      Instant completedAt,
      TradePlan plan) {}

  record Authorization(
      long runId, long instrumentId, LocalDate firstSession, LocalDate lastSession) {
    boolean permits(LocalDate session) {
      return !session.isBefore(firstSession) && !session.isAfter(lastSession);
    }
  }

  private final JdbcClient jdbc;
  private final ObjectMapper json;

  PaperPlanSelection(JdbcClient jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  Optional<Selected> lookup(long runId, long instrumentId) {
    return jdbc.sql(
            """
            select r.id, e.instrument_id, r.provider, r.strategy_id, r.strategy_version,
                   r.session_date, r.completed_at, e.trade_plan::text
            from strategy_run r
            join strategy_evaluation e on e.run_id = r.id
            join strategy_version v on v.strategy_id = r.strategy_id
                                   and v.version = r.strategy_version
            where r.id = :runId and e.instrument_id = :instrumentId
              and r.status = 'COMPLETED' and e.evaluation_status = 'PASSED'
              and r.data_as_of = r.session_date
              and v.descriptor ->> 'style' = 'SWING'
            """)
        .param("runId", runId)
        .param("instrumentId", instrumentId)
        .query((row, index) ->
            new Selected(
                row.getLong(1),
                row.getLong(2),
                row.getString(3),
                row.getString(4),
                row.getString(5),
                row.getObject(6, LocalDate.class),
                row.getTimestamp(7).toInstant(),
                decode(json, row.getString(8))))
        .optional();
  }

  List<Long> recentRuns(long instrument, LocalDate signal, String provider, Instant now) {
    return jdbc.sql(
            """
            select r.id
            from strategy_run r
            join strategy_evaluation e on e.run_id = r.id and e.instrument_id = :instrument
            join strategy_version v on v.strategy_id = r.strategy_id and v.version = r.strategy_version
            where r.session_date = :signal and r.data_as_of = r.session_date
              and r.provider = :provider and r.completed_at <= :now
              and r.status = 'COMPLETED' and e.evaluation_status = 'PASSED'
              and v.descriptor ->> 'style' = 'SWING'
              and exists (select 1 from instrument_live il where il.id = :instrument)
            order by r.completed_at desc, r.id desc limit 20
            """)
        .param("instrument", instrument)
        .param("signal", signal)
        .param("provider", provider)
        .param("now", java.sql.Timestamp.from(now))
        .query(Long.class)
        .list();
  }

  Optional<Authorization> authorization(long entryOrderId) {
    return jdbc.sql(
            """
            select run_id, instrument_id, first_session, last_session
            from paper_strategy_authorization where entry_order_id = :id
            """)
        .param("id", entryOrderId)
        .query((row, index) ->
            new Authorization(
                row.getLong(1),
                row.getLong(2),
                row.getObject(3, LocalDate.class),
                row.getObject(4, LocalDate.class)))
        .optional();
  }

  record ManagedPosition(
      long entryOrderId,
      long runId,
      long entryQuantity,
      LocalDate invalidationDate,
      BigDecimal invalidationClose,
      Instant entryObservedAt) {}

  record WatchedPosition(
      long entryOrderId,
      long instrumentId,
      String providerKey,
      BigDecimal stop,
      BigDecimal target,
      int slippageBps) {}

  Optional<ManagedPosition> position(long accountId, long instrumentId) {
    return jdbc.sql(
            """
            select p.strategy_entry_order_id, a.run_id, p.strategy_entry_quantity,
                   p.strategy_invalidation_date, p.strategy_invalidation_close, o.fill_observed_at
            from paper_position p
            join paper_strategy_authorization a on a.entry_order_id = p.strategy_entry_order_id
            join paper_order o on o.id = a.entry_order_id
            where p.account_id = :account and p.instrument_id = :instrument
            """)
        .param("account", accountId)
        .param("instrument", instrumentId)
        .query((row, index) ->
            new ManagedPosition(
                row.getLong(1),
                row.getLong(2),
                row.getLong(3),
                row.getObject(4, LocalDate.class),
                row.getBigDecimal(5),
                row.getTimestamp(6).toInstant()))
        .optional();
  }

  List<WatchedPosition> watch(String provider, LocalDate date) {
    return jdbc.sql(
            """
            select p.strategy_entry_order_id, p.instrument_id, k.provider_key, p.stop_price,
                   target.price, coalesce(settings.slippage_bps, account.slippage_bps)
            from paper_position p
            join paper_account account on account.id = p.account_id
            join paper_strategy_authorization a on a.entry_order_id = p.strategy_entry_order_id
            join strategy_evaluation evaluation on evaluation.run_id = a.run_id
              and evaluation.instrument_id = a.instrument_id
            join strategy_run run on run.id = evaluation.run_id and run.provider = :provider
            join lateral (
              select provider_key from instrument_provider_key
              where instrument_id = p.instrument_id and provider = :provider
                and exists (select 1 from instrument_live il where il.id = p.instrument_id)
              order by last_seen_on desc, provider_key limit 1
            ) k on true
            left join paper_strategy_next_target target on target.entry_order_id = a.entry_order_id
            left join lateral (
              select slippage_bps from paper_account_settings
              where account_id = p.account_id and effective_from <= :date
              order by version desc limit 1
            ) settings on true
            where account.active and account.status in ('ACTIVE', 'CLOSING')
              and account.reset_hold is null
            order by p.strategy_entry_order_id
            """)
        .param("provider", provider)
        .param("date", date)
        .query((row, index) ->
            new WatchedPosition(
                row.getLong(1),
                row.getLong(2),
                row.getString(3),
                row.getBigDecimal(4),
                row.getBigDecimal(5),
                row.getInt(6)))
        .list();
  }

  void recordEntry(long entryOrderId, long accountId, long instrumentId, long quantity) {
    jdbc.sql(
            """
            update paper_position set strategy_entry_order_id = :entry, strategy_entry_quantity = :qty
            where account_id = :account and instrument_id = :instrument
            """)
        .param("entry", entryOrderId)
        .param("qty", quantity)
        .param("account", accountId)
        .param("instrument", instrumentId)
        .update();
  }

  boolean recordInvalidation(long entryOrderId, LocalDate session, BigDecimal close) {
    return jdbc.sql(
                """
                update paper_position set strategy_invalidation_date = :session,
                    strategy_invalidation_close = :close
                where strategy_entry_order_id = :entry and strategy_invalidation_date is null
                """)
            .param("entry", entryOrderId)
            .param("session", session)
            .param("close", close)
            .update()
        == 1;
  }

  List<String> bookedExitRules(long entryOrderId) {
    return jdbc.sql("select rule_key from paper_strategy_exit where entry_order_id = :entry")
        .param("entry", entryOrderId)
        .query(String.class)
        .list();
  }

  void recordExit(
      long entryOrderId,
      String rule,
      long order,
      long trade,
      String providerKey,
      Instant observedAt,
      BigDecimal observed,
      BigDecimal condition) {
    jdbc.sql(
            """
            insert into paper_strategy_exit
                (entry_order_id, rule_key, exit_order_id, paper_trade_id, provider_key,
                 trigger_at, observed_price, condition_price)
            values (:entry, :rule, :order, :trade, :key, :at, :observed, :condition)
            """)
        .param("entry", entryOrderId)
        .param("rule", rule)
        .param("order", order)
        .param("trade", trade)
        .param("key", providerKey)
        .param("at", java.sql.Timestamp.from(observedAt))
        .param("observed", observed)
        .param("condition", condition)
        .update();
  }

  void bind(long entryOrderId, Selected selected, LocalDate firstSession, LocalDate lastSession) {
    int added =
        jdbc.sql(
                """
                insert into paper_strategy_authorization
                    (entry_order_id, run_id, instrument_id, first_session, last_session)
                select id, :run, instrument_id, :firstSession, :lastSession
                from paper_order
                where id = :order and instrument_id = :instrument
                  and side = 'BUY' and status = 'APPROVED' and fill_date = :firstSession
                  and signal_date = :signalDate
                """)
            .param("run", selected.runId())
            .param("order", entryOrderId)
            .param("instrument", selected.instrumentId())
            .param("signalDate", selected.signalDate())
            .param("firstSession", firstSession)
            .param("lastSession", lastSession)
            .update();
    if (added != 1) {
      throw new IllegalStateException(
          "paper entry does not match the selected strategy evaluation");
    }
  }

  /** An amended approval cannot exceed either risk or notional of the original proposal. */
  static long maxShares(PaperRepository.Order order, TradePlan plan) {
    BigDecimal reference = order.referencePrice();
    BigDecimal stop = order.stopPrice();
    if (reference == null || stop == null || reference.compareTo(stop) <= 0) {
      return 0;
    }
    BigDecimal proposed = BigDecimal.valueOf(order.quantity());
    BigDecimal notional = reference.multiply(proposed);
    BigDecimal risk = reference.subtract(stop).multiply(proposed);
    return proposed
        .min(notional.divide(plan.entry().maxPrice(), 0, RoundingMode.FLOOR))
        .min(risk.divide(plan.maxRiskPerShare(), 0, RoundingMode.FLOOR))
        .longValueExact();
  }

  /** Stored record JSON has structural subtypes and no class names or type tags. */
  static TradePlan decode(ObjectMapper json, String payload) {
    JsonNode root = json.readTree(payload);
    JsonNode trailing = root.required("trailing");
    JsonNode invalidation = root.required("invalidation");
    if (!(trailing instanceof ObjectNode)
        || !(invalidation instanceof ObjectNode)
        || !root.required("stop").isNumber()
        || !root.required("stopReason").isString()
        || !root.required("maxHoldSessions").isIntegralNumber()) {
      throw new IllegalArgumentException("invalid stored paper strategy plan");
    }
    TradePlan.TrailingRule trail;
    if (trailing.isEmpty()) {
      trail = new TradePlan.TrailingRule.None();
    } else if (trailing.has("multiple")) {
      trail = json.treeToValue(trailing, TradePlan.TrailingRule.Atr.class);
    } else {
      trail = json.treeToValue(trailing, TradePlan.TrailingRule.Ema.class);
    }
    TradePlan.Invalidation invalidate =
        invalidation.isEmpty()
            ? new TradePlan.Invalidation.None()
            : json.treeToValue(invalidation, TradePlan.Invalidation.CloseBelow.class);
    List<TradePlan.Target> targets =
        List.of(json.treeToValue(root.required("targets"), TradePlan.Target[].class));
    return new TradePlan(
        json.treeToValue(root.required("entry"), TradePlan.Entry.class),
        root.required("stop").decimalValue(),
        root.required("stopReason").asString(),
        targets,
        trail,
        invalidate,
        root.required("maxHoldSessions").asInt());
  }
}
