package com.auratrade.shadow;

import com.auratrade.backtest.GateRunService.ForwardDay;
import com.auratrade.backtest.GateRunService.ForwardTrade;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Shadow accounts and their booked rows (V24). Booked trades and sessions are insert-only. */
public class ShadowRepository {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final JdbcClient jdbc;

  public ShadowRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** A shadow account. {@code params} holds the strategy's parameter values as plain decimals. */
  public record Account(
      long id,
      String name,
      String strategyId,
      String strategyVersion,
      Map<String, BigDecimal> params,
      int maxHoldSessions,
      LocalDate startedOn,
      BigDecimal initialCapital,
      int maxPositions,
      BigDecimal riskPerTrade,
      BigDecimal maxPosition,
      int slippageBps,
      String hypothesis,
      boolean active,
      Instant createdAt) {}

  public record NewAccount(
      String name,
      String strategyId,
      String strategyVersion,
      Map<String, BigDecimal> params,
      int maxHoldSessions,
      LocalDate startedOn,
      BigDecimal initialCapital,
      int maxPositions,
      BigDecimal riskPerTrade,
      BigDecimal maxPosition,
      int slippageBps,
      String hypothesis,
      Instant createdAt) {}

  public record Drift(LocalDate foundOn, String kind, String detail) {}

  public record Run(
      LocalDate asOf,
      int tradesClosed,
      int tradesBooked,
      int daysBooked,
      int driftFound,
      int openPositions,
      BigDecimal finalEquity,
      int shareFailures,
      long elapsedMs,
      Instant createdAt) {}

  long insert(NewAccount a) {
    return jdbc.sql(
            """
            insert into shadow_account (name, strategy_id, strategy_version, params,
                max_hold_sessions, started_on, initial_capital, max_positions, risk_per_trade,
                max_position, slippage_bps, hypothesis, active, created_at)
            values (:name, :strategy, :version, cast(:params as jsonb), :hold, :started, :capital,
                :positions, :risk, :maxPosition, :slippage, :hypothesis, true, :at)
            returning id
            """)
        .param("name", a.name())
        .param("strategy", a.strategyId())
        .param("version", a.strategyVersion())
        .param("params", toJson(a.params()))
        .param("hold", a.maxHoldSessions())
        .param("started", a.startedOn())
        .param("capital", a.initialCapital())
        .param("positions", a.maxPositions())
        .param("risk", a.riskPerTrade())
        .param("maxPosition", a.maxPosition())
        .param("slippage", a.slippageBps())
        .param("hypothesis", a.hypothesis())
        .param("at", Timestamp.from(a.createdAt()))
        .query(Long.class)
        .single();
  }

  public List<Account> accounts() {
    return jdbc.sql("select * from shadow_account order by id")
        .query((rs, n) -> account(rs, n))
        .list();
  }

  public Optional<Account> account(long id) {
    return jdbc.sql("select * from shadow_account where id = :id")
        .param("id", id)
        .query((rs, n) -> account(rs, n))
        .optional();
  }

  List<Account> active() {
    return accounts().stream().filter(Account::active).toList();
  }

  boolean deactivate(long id) {
    return jdbc.sql("update shadow_account set active = false where id = :id and active")
            .param("id", id)
            .update()
        == 1;
  }

  public List<ForwardTrade> trades(long accountId) {
    return jdbc.sql(
            """
            select * from shadow_trade where account_id = :id order by exit_date, symbol
            """)
        .param("id", accountId)
        .query((rs, n) ->
            new ForwardTrade(
                rs.getString("symbol"),
                rs.getObject("signal_date", LocalDate.class),
                rs.getObject("entry_date", LocalDate.class),
                rs.getBigDecimal("entry_price"),
                rs.getLong("quantity"),
                rs.getObject("exit_date", LocalDate.class),
                rs.getString("exit_reason"),
                rs.getInt("sessions_held"),
                rs.getBigDecimal("net_pnl")))
        .list();
  }

  public List<ForwardDay> equity(long accountId) {
    return jdbc.sql("select * from shadow_equity where account_id = :id order by session_date")
        .param("id", accountId)
        .query((rs, n) ->
            new ForwardDay(
                rs.getObject("session_date", LocalDate.class),
                rs.getBigDecimal("equity"),
                rs.getInt("positions")))
        .list();
  }

  public List<Drift> drift(long accountId) {
    return jdbc.sql(
            "select found_on, kind, detail from shadow_drift where account_id = :id order by id")
        .param("id", accountId)
        .query((rs, n) ->
            new Drift(
                rs.getObject("found_on", LocalDate.class),
                rs.getString("kind"),
                rs.getString("detail")))
        .list();
  }

  public List<Run> runs(long accountId, int limit) {
    return jdbc.sql(
            """
            select * from shadow_run where account_id = :id order by id desc limit :limit
            """)
        .param("id", accountId)
        .param("limit", limit)
        .query((rs, n) ->
            new Run(
                rs.getObject("as_of", LocalDate.class),
                rs.getInt("trades_closed"),
                rs.getInt("trades_booked"),
                rs.getInt("days_booked"),
                rs.getInt("drift_found"),
                rs.getInt("open_positions"),
                rs.getBigDecimal("final_equity"),
                rs.getInt("share_failures"),
                rs.getLong("elapsed_ms"),
                rs.getTimestamp("created_at").toInstant()))
        .list();
  }

  /** Books one night's result in one transaction (the caller holds it). */
  void book(
      long accountId,
      LocalDate asOf,
      ShadowBooking.Plan plan,
      ForwardRunSummary summary,
      Instant now) {
    Timestamp at = Timestamp.from(now);
    for (ForwardTrade t : plan.newTrades()) {
      jdbc.sql(
              """
              insert into shadow_trade (account_id, symbol, signal_date, entry_date, entry_price,
                  quantity, exit_date, exit_reason, sessions_held, net_pnl, booked_on, booked_at)
              values (:a, :symbol, :signal, :entry, :price, :qty, :exit, :reason, :held, :net,
                  :asOf, :at)
              """)
          .param("a", accountId)
          .param("symbol", t.symbol())
          .param("signal", t.signalDate())
          .param("entry", t.entryDate())
          .param("price", ShadowBooking.stored(t.entryPrice()))
          .param("qty", t.quantity())
          .param("exit", t.exitDate())
          .param("reason", t.exitReason())
          .param("held", t.sessionsHeld())
          .param("net", t.netPnl().setScale(2, java.math.RoundingMode.HALF_UP))
          .param("asOf", asOf)
          .param("at", at)
          .update();
    }
    for (ForwardDay d : plan.newDays()) {
      jdbc.sql(
              """
              insert into shadow_equity (account_id, session_date, equity, positions, booked_at)
              values (:a, :date, :equity, :positions, :at)
              """)
          .param("a", accountId)
          .param("date", d.date())
          .param("equity", d.equity().setScale(2, java.math.RoundingMode.HALF_UP))
          .param("positions", d.positions())
          .param("at", at)
          .update();
    }
    for (ShadowBooking.Drift d : plan.drift()) {
      jdbc.sql(
              """
              insert into shadow_drift (account_id, found_on, kind, detail, created_at)
              values (:a, :asOf, :kind, :detail, :at)
              """)
          .param("a", accountId)
          .param("asOf", asOf)
          .param("kind", d.kind().name())
          .param("detail", d.detail().length() > 2000 ? d.detail().substring(0, 2000) : d.detail())
          .param("at", at)
          .update();
    }
    jdbc.sql(
            """
            insert into shadow_run (account_id, as_of, trades_closed, trades_booked, days_booked,
                drift_found, open_positions, final_equity, share_failures, elapsed_ms, created_at)
            values (:a, :asOf, :closed, :booked, :days, :drift, :open, :equity, :failures,
                :elapsed, :at)
            """)
        .param("a", accountId)
        .param("asOf", asOf)
        .param("closed", summary.tradesClosed())
        .param("booked", plan.newTrades().size())
        .param("days", plan.newDays().size())
        .param("drift", plan.drift().size())
        .param("open", summary.openPositions())
        .param("equity", summary.finalEquity().setScale(2, java.math.RoundingMode.HALF_UP))
        .param("failures", summary.shareFailures())
        .param("elapsed", summary.elapsedMs())
        .param("at", at)
        .update();
  }

  /** What a forward run reported, besides the rows it booked. */
  record ForwardRunSummary(
      int tradesClosed,
      int openPositions,
      BigDecimal finalEquity,
      int shareFailures,
      long elapsedMs) {}

  private Account account(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
    return new Account(
        rs.getLong("id"),
        rs.getString("name"),
        rs.getString("strategy_id"),
        rs.getString("strategy_version"),
        fromJson(rs.getString("params")),
        rs.getInt("max_hold_sessions"),
        rs.getObject("started_on", LocalDate.class),
        rs.getBigDecimal("initial_capital"),
        rs.getInt("max_positions"),
        rs.getBigDecimal("risk_per_trade"),
        rs.getBigDecimal("max_position"),
        rs.getInt("slippage_bps"),
        rs.getString("hypothesis"),
        rs.getBoolean("active"),
        rs.getTimestamp("created_at").toInstant());
  }

  /** Values are written as strings so no decimal ever passes through a double. */
  static String toJson(Map<String, BigDecimal> params) {
    Map<String, String> text = new TreeMap<>();
    params.forEach((k, v) -> text.put(k, v.toPlainString()));
    return JSON.writeValueAsString(text);
  }

  static Map<String, BigDecimal> fromJson(String json) {
    Map<String, String> text = JSON.readValue(json, new TypeReference<Map<String, String>>() {});
    Map<String, BigDecimal> out = new TreeMap<>();
    text.forEach((k, v) -> out.put(k, new BigDecimal(v)));
    return out;
  }
}
