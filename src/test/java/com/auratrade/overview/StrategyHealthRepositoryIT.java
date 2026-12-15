package com.auratrade.overview;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.platform.time.MarketZones;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Stored gate runs, paper accounts and index closes over a real Postgres, synthetic rows. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class StrategyHealthRepositoryIT extends PostgresIntegrationTest {

  @Autowired JdbcClient jdbc;

  private StrategyHealthRepository repository;

  @BeforeEach
  void setUp() {
    jdbc.sql(
            "truncate strategy_lifecycle_event, strategy_lifecycle, execution_job_event,"
                + " execution_job, paper_review, paper_equity, paper_signal_snapshot, paper_trade,"
                + " paper_position, paper_order, paper_account_settings, paper_account_event, paper_account, price_adjustment, candle_quality,"
                + " historical_identity_extraction, historical_identity_observation, nse_bhavcopy_absence, nse_bhavcopy_import_selection, nse_bhavcopy_archive, candle, backfill_item, backfill_request, autonomy_switch_event, paper_account_autonomy, watchlist_item, watchlist, instrument_alias,"
                + " instrument_provider_key, instrument restart identity cascade")
        .update();
    repository = new StrategyHealthRepository(jdbc);
  }

  private void job(String type, String name, String status, String created, String json) {
    jdbc.sql(
            """
            insert into execution_job (id, job_type, display_name, status, result_json, created_at,
                                       finished_at)
            values (:id, :type, :name, :status, :json, :at, :at)
            """)
        .param("id", UUID.randomUUID())
        .param("type", type)
        .param("name", name)
        .param("status", status)
        .param("json", json)
        .param("at", Timestamp.from(Instant.parse(created)))
        .update();
  }

  @Test
  void readsOnlyValidationJobsNewestFirst() {
    job(
        "STRATEGY_VALIDATION",
        "Strategy validation · a",
        "COMPLETED",
        "2026-01-01T00:00:00Z",
        "{}");
    job("STRATEGY_VALIDATION", "Strategy validation · b", "FAILED", "2026-01-02T00:00:00Z", null);
    job("PORTFOLIO_BACKTEST", "Backtest", "COMPLETED", "2026-01-03T00:00:00Z", "{}");

    var jobs = repository.validationJobs();

    assertThat(jobs)
        .extracting(StrategyHealthRepository.JobRow::displayName)
        .containsExactly("Strategy validation · b", "Strategy validation · a");
    assertThat(jobs.get(0).resultJson()).isNull();
  }

  @Test
  void readsAPaperAccountWithItsLatestEquityAndTradeCounts() {
    long account =
        jdbc.sql(
                """
                insert into paper_account (name, screen, initial_capital, cash, max_positions,
                  risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                  slippage_bps, go_live_criteria, started_on, created_at)
                values ('synthetic', 'screen-x', 1000000, 1000000, 10, 0.01, 0.2, 3, 120, true, 5,
                        'synthetic criteria', '2026-01-05', now())
                returning id
                """)
            .query(Long.class)
            .single();
    for (String day : new String[] {"2026-01-05", "2026-01-06"}) {
      jdbc.sql(
              "insert into paper_equity (account_id, session_date, cash, equity, positions)"
                  + " values (:a, :d, 0, :e, 3)")
          .param("a", account)
          .param("d", LocalDate.parse(day))
          .param("e", day.endsWith("06") ? 1010000 : 1000000)
          .update();
    }

    var rows = repository.paperAccounts();

    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).session()).isEqualTo(LocalDate.parse("2026-01-06"));
    assertThat(rows.get(0).equity()).isEqualByComparingTo("1010000");
    assertThat(rows.get(0).positions()).isEqualTo(3);
    assertThat(rows.get(0).closedTrades()).isZero();
    assertThat(rows.get(0).strategyRef()).isNull();
  }

  @Test
  void findsTheIndexCloseOfTheLastSessionBeforeADay() {
    long nifty =
        jdbc.sql(
                """
                insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                        name, tick_size, lot_size, first_seen_on, last_seen_on)
                values ('NSE', 'INDEX', 'NIFTY', 'INDEX', 'INDEX', 'Nifty 50', 0.05, 1,
                        '2026-01-01', '2026-03-01')
                returning id
                """)
            .query(Long.class)
            .single();
    for (int i = 0; i < 3; i++) {
      jdbc.sql(
              """
              insert into candle (instrument_id, bar_interval, source, ts, open, high, low, close,
                                  volume, ingested_at)
              values (:id, 'DAY', 'FAKE', :ts, :c, :c, :c, :c, 0, now())
              """)
          .param("id", nifty)
          .param(
              "ts",
              Timestamp.from(
                  LocalDate.parse("2026-01-05")
                      .plusDays(i)
                      .atStartOfDay(MarketZones.IST)
                      .toInstant()))
          .param("c", 1000 + i)
          .update();
    }

    assertThat(repository.indexCloseBefore("NIFTY", "FAKE", LocalDate.parse("2026-01-07")))
        .hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("1001"));
    assertThat(repository.indexCloseBefore("NIFTY", "FAKE", LocalDate.parse("2026-01-05")))
        .isEmpty();
  }
}
