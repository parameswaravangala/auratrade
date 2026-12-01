package com.auratrade.platform.diagnostics;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Read-only database and historical market-data diagnostics for the local operator. */
@Component
public class DatabaseDiagnosticsService {

  public record DatabaseIdentity(String database, String user, String serverVersion) {}

  public record MigrationStatus(int appliedMigrations, String latestVersion, String latestDescription) {}

  public record CandleCoverage(
      String interval,
      long rows,
      long instruments,
      LocalDate firstTradingDate,
      LocalDate lastTradingDate,
      long sources) {}

  public record IndexCoverage(
      String indexCode,
      LocalDate snapshotDate,
      long constituents,
      long matchedInstruments,
      long constituentsWithDailyCandles) {}

  public record TableCount(String table, long rows) {}

  public record Report(
      Instant generatedAt,
      DatabaseIdentity database,
      MigrationStatus migrations,
      List<CandleCoverage> candleCoverage,
      List<IndexCoverage> indexCoverage,
      List<TableCount> tableCounts) {}

  private final JdbcClient jdbc;
  private final Clock clock;

  public DatabaseDiagnosticsService(JdbcClient jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  /** Runs SELECT-only diagnostics. No market data or trading records are modified. */
  @Transactional(readOnly = true)
  public Report inspect() {
    DatabaseIdentity identity =
        jdbc.sql("select current_database(), current_user, version()")
            .query(
                (rs, row) ->
                    new DatabaseIdentity(rs.getString(1), rs.getString(2), rs.getString(3)))
            .single();

    MigrationStatus migrations =
        jdbc.sql(
                """
                select count(*) filter (where success),
                       (select version from flyway_schema_history
                         where success order by installed_rank desc limit 1),
                       (select description from flyway_schema_history
                         where success order by installed_rank desc limit 1)
                  from flyway_schema_history
                """)
            .query(
                (rs, row) ->
                    new MigrationStatus(
                        rs.getInt(1), rs.getString(2), rs.getString(3)))
            .single();

    List<CandleCoverage> candles =
        jdbc.sql(
                """
                select bar_interval,
                       count(*),
                       count(distinct instrument_id),
                       min((ts at time zone 'Asia/Kolkata')::date),
                       max((ts at time zone 'Asia/Kolkata')::date),
                       count(distinct source)
                  from candle
                 group by bar_interval
                 order by bar_interval
                """)
            .query(
                (rs, row) ->
                    new CandleCoverage(
                        rs.getString(1),
                        rs.getLong(2),
                        rs.getLong(3),
                        rs.getObject(4, LocalDate.class),
                        rs.getObject(5, LocalDate.class),
                        rs.getLong(6)))
            .list();

    List<IndexCoverage> indexes =
        jdbc.sql(
                """
                with daily_instruments as (
                  select distinct instrument_id
                    from candle
                   where bar_interval = 'DAY'
                )
                select ic.index_code, ic.snapshot_date,
                       count(distinct ic.isin),
                       count(distinct i.id),
                       count(distinct case when di.instrument_id is not null then ic.isin end)
                  from index_constituent ic
                  left join instrument i
                    on i.exchange = 'NSE' and i.trading_symbol = ic.trading_symbol
                  left join daily_instruments di on di.instrument_id = i.id
                 group by ic.index_code, ic.snapshot_date
                 order by ic.snapshot_date desc, ic.index_code
                """)
            .query(
                (rs, row) ->
                    new IndexCoverage(
                        rs.getString(1),
                        rs.getObject(2, LocalDate.class),
                        rs.getLong(3),
                        rs.getLong(4),
                        rs.getLong(5)))
            .list();

    List<TableCount> counts =
        List.of(
            count("instrument", "instrument"),
            count("candle", "candle"),
            count("candle_quality", "candle_quality"),
            count("index_constituent", "index_constituent"),
            count("market_context_observation", "market_context_observation"),
            count("paper_account", "paper_account"),
            count("paper_order", "paper_order"),
            count("paper_trade", "paper_trade"));

    return new Report( clock.instant(), identity, migrations, candles, indexes, counts);
  }

  private TableCount count(String label, String table) {
    Long rows =
        jdbc.sql("select count(*) from " + table).query(Long.class).single();
    return new TableCount(label, rows);
  }
}
