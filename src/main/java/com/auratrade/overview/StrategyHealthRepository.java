package com.auratrade.overview;

import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Stored gate runs, lifecycle rows, paper accounts and NIFTY closes. Read-only. */
class StrategyHealthRepository {

  static final String VALIDATION_JOB = "STRATEGY_VALIDATION";

  private final JdbcClient jdbc;

  StrategyHealthRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  record JobRow(
      UUID id,
      String displayName,
      String status,
      Instant createdAt,
      Instant finishedAt,
      String resultJson,
      String error) {}

  /** Every strategy-validation job, newest first. */
  List<JobRow> validationJobs() {
    return jdbc.sql(
            """
            select id, display_name, status, created_at, finished_at, result_json, error
            from execution_job where job_type = :type order by created_at desc
            """)
        .param("type", VALIDATION_JOB)
        .query((rs, n) ->
            new JobRow(
                rs.getObject(1, UUID.class),
                rs.getString(2),
                rs.getString(3),
                instant(rs.getTimestamp(4)),
                instant(rs.getTimestamp(5)),
                rs.getString(6),
                rs.getString(7)))
        .list();
  }

  /** The most recently updated lifecycle status per strategy id. */
  Map<String, String> lifecycleStatus() {
    Map<String, String> out = new HashMap<>();
    jdbc.sql("select strategy_id, status from strategy_lifecycle order by updated_at desc")
        .query(rs -> {
          out.putIfAbsent(rs.getString(1), rs.getString(2));
        });
    return out;
  }

  record PaperAccountRow(
      long id,
      String name,
      String screen,
      boolean active,
      LocalDate startedOn,
      BigDecimal initialCapital,
      LocalDate session,
      BigDecimal equity,
      Integer positions,
      int closedTrades,
      int winningTrades,
      String strategyRef) {}

  /** Paper accounts with their latest equity row and closed-trade counts. */
  List<PaperAccountRow> paperAccounts() {
    return jdbc.sql(
            """
            select a.id, a.name, a.screen, a.active, a.started_on, a.initial_capital,
                   e.session_date, e.equity, e.positions,
                   (select count(*) from paper_trade t where t.account_id = a.id),
                   (select count(*) from paper_trade t where t.account_id = a.id and t.net_pnl > 0),
                   (select l.strategy_ref from strategy_lifecycle l
                     where l.paper_account_id = a.id order by l.updated_at desc limit 1)
            from paper_account a
            left join lateral (
              select session_date, equity, positions from paper_equity
              where account_id = a.id order by session_date desc limit 1
            ) e on true
            order by a.id
            """)
        .query((rs, n) ->
            new PaperAccountRow(
                rs.getLong(1),
                rs.getString(2),
                rs.getString(3),
                rs.getBoolean(4),
                rs.getObject(5, LocalDate.class),
                rs.getBigDecimal(6),
                rs.getObject(7, LocalDate.class),
                rs.getBigDecimal(8),
                (Integer) rs.getObject(9),
                rs.getInt(10),
                rs.getInt(11),
                rs.getString(12)))
        .list();
  }

  /** The close of the index on the last session strictly before {@code day}. */
  Optional<BigDecimal> indexCloseBefore(String symbol, String source, LocalDate day) {
    return jdbc.sql(
            """
            select c.close from candle c join instrument_live i on i.id = c.instrument_id
            where i.exchange = 'NSE' and i.segment = 'INDEX' and i.trading_symbol = :symbol
              and c.bar_interval = 'DAY' and c.source = :source and c.ts < :until
            order by c.ts desc limit 1
            """)
        .param("symbol", symbol)
        .param("source", source)
        .param("until", Timestamp.from(day.atStartOfDay(MarketZones.IST).toInstant()))
        .query(BigDecimal.class)
        .optional();
  }

  private static Instant instant(Timestamp ts) {
    return ts == null ? null : ts.toInstant();
  }
}
