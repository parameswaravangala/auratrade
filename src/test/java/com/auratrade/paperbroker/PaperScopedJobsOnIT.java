package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleIngestionService;
import com.auratrade.marketdata.CandleRepository;
import com.auratrade.marketdata.CandleValidator;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.QualityRules;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * OM-27 slice 1 of the full scope: the scoped paper job runs with the job runner on (jobs enabled,
 * the named allowlist, the paper-test scope), through the runner's own gates (allowlist, admission,
 * lease) and the plan that reads a completed end-of-day run. The session's bars are stored through
 * the real ingestion path. Only the scoped account may get a proposal; a second account outside the
 * scope must stay untouched.
 *
 * <p>Controlled prerequisites, not fresh data: the end-of-day run is a recorded fixture (job_run
 * row), and the bars are synthetic. The scope ends in 2026 because the trading calendar covers only
 * up to 2026; the window must end inside the calendar's years for the job's admission to pass.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
      "auratrade.jobs.enabled=true",
      "auratrade.jobs.allowlist=paper-trading-test",
      "auratrade.paper-test.enabled=true",
      "auratrade.paper-test.account-id=" + PaperScopedJobsOnIT.SCOPED,
      "auratrade.paper-test.starts-at=2024-01-01T00:00:00+05:30",
      "auratrade.paper-test.ends-at=2026-12-31T23:59:59+05:30"
    })
class PaperScopedJobsOnIT extends PostgresIntegrationTest {

  static final long SCOPED = 987654341L;
  static final long OTHER = 987654342L;
  private static final BigDecimal CASH = new BigDecimal("1000000");

  @Autowired JobRunner jobRunner;
  @Autowired PaperTradingJob paperJob;
  @Autowired PaperRepository repo;
  @Autowired TradingCalendar calendar;
  @Autowired CandleRepository candleRepository;
  @Autowired MarketDataProvider provider;
  @Autowired JdbcClient jdbc;

  private LocalDate session; // the breakout session: the recorded end-of-day run ends here

  @BeforeEach
  void setUp() {
    for (String sql :
        new String[] {
          "DELETE FROM paper_test_eligibility_revocation WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_test_eligibility WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_review WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_equity WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_signal_snapshot WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_trade WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_position WHERE account_id IN (:a, :b)",
          "DELETE FROM paper_order WHERE account_id IN (:a, :b)"
        }) {
      jdbc.sql(sql).param("a", SCOPED).param("b", OTHER).update();
    }
    insertAccount(SCOPED);
    insertAccount(OTHER);
    jdbc.sql("DELETE FROM job_run WHERE job_name = :job").param("job", "eod-candles").update();
    jdbc.sql("update job_lock set locked_until = timestamptz '2000-01-01 00:00:00+00'").update();

    String tag = Long.toString(System.nanoTime() % 1_000_000_000L);
    String symbol = "JO" + tag.substring(0, Math.min(6, tag.length()));
    long instrument = insertInstrument(symbol, tag);
    List<LocalDate> days =
        calendar.tradingDaysBetween(LocalDate.parse("2024-01-01"), LocalDate.parse("2025-03-31"));
    int start = days.size() - 257;
    List<Candle> bars = new ArrayList<>();
    for (int i = start; i < start + 252; i++) {
      bars.add(bar(days.get(i), "100", "101", "99", "100", 200_000));
    }
    session = days.get(start + 252);
    bars.add(bar(session, "104", "106", "103", "105", 600_000)); // breakout on 3x volume
    bars.add(bar(days.get(start + 253), "105", "107", "104", "106", 300_000));
    var result =
        ingestion(bars, symbol)
            .ingest(symbol, Interval.DAY, days.get(start), days.get(start + 253));
    assertThat(result.hasErrors()).isFalse();
    assertThat(result.stored()).isEqualTo(bars.size());
    assertThat(instrument).isPositive();

    // The recorded end-of-day run that the paper job's plan reads (a fixture, not fresh data).
    jdbc.sql(
            """
            INSERT INTO job_run (job_name, trigger_type, window_from, window_to, status, items_ok,
                items_failed, started_at, finished_at)
            VALUES ('eod-candles', 'SCHEDULE', :from, :to, 'SUCCEEDED', 1, 0, :now, :now)
            """)
        .param("from", days.get(start))
        .param("to", session)
        .param("now", Timestamp.from(Instant.parse("2026-12-18T12:00:00Z")))
        .update();
    repo.grantPaperTest(SCOPED, "integration-test", "OM-27 slice 1 jobs-on boot");
  }

  @Test
  void theScopedJobRunsThroughItsGatesAndProposesOnlyForTheScopedAccount() {
    var result = jobRunner.run(paperJob, JobRunRepository.Trigger.MANUAL);

    assertThat(result).isEqualTo(JobRunner.Result.RAN);
    assertThat(proposals(SCOPED))
        .as("the scoped account proposes on the breakout session")
        .isPositive();
    assertThat(proposals(OTHER)).as("the account outside the scope is never processed").isZero();
    assertThat(
            jdbc.sql("SELECT cash FROM paper_account WHERE id = :id")
                .param("id", OTHER)
                .query(BigDecimal.class)
                .single())
        .as("control account: cash unchanged")
        .isEqualByComparingTo(CASH);
  }

  private long proposals(long accountId) {
    return jdbc.sql(
            "SELECT count(*) FROM paper_order WHERE account_id = :id AND status = 'PROPOSED'")
        .param("id", accountId)
        .query(Long.class)
        .single();
  }

  private void insertAccount(long id) {
    jdbc.sql(
            """
            INSERT INTO paper_account (id, name, screen, initial_capital, cash, max_positions,
                risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                slippage_bps, go_live_criteria, started_on, created_at, status)
            VALUES (:id, 'jobs-on-' || :id, '52w-high-breakout', 1000000, 1000000, 10, 0.01, 0.2, 3, 120,
                false, 5, 'test only', '2020-01-01', now(), 'ACTIVE')
            ON CONFLICT (id) DO UPDATE SET status = 'ACTIVE', cash = 1000000
            """)
        .param("id", id)
        .update();
  }

  private long insertInstrument(String symbol, String tag) {
    long id =
        jdbc.sql(
                """
                INSERT INTO instrument (exchange, segment, trading_symbol, series, instrument_type,
                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
                VALUES ('NSE', 'EQ', :s, 'EQ', 'EQ', :s, :isin, 0.05, 1, '2020-01-02', '2020-01-02')
                RETURNING id
                """)
            .param("s", symbol)
            .param("isin", PaperLockedWritesIT.isin(tag))
            .query(Long.class)
            .single();
    // The screen universe is the live master on the newest last_seen_on for the exchange.
    jdbc.sql(
            """
            UPDATE instrument SET last_seen_on = (
                SELECT max(last_seen_on) FROM instrument_live WHERE exchange = 'NSE')
            WHERE id = :id
            """)
        .param("id", id)
        .update();
    jdbc.sql(
            """
            INSERT INTO instrument_provider_key (provider, provider_key, instrument_id,
                first_seen_on, last_seen_on)
            VALUES (:p, :k, :id, '2020-01-02', '2020-01-02')
            """)
        .param("p", provider.name())
        .param("k", provider.name() + "|" + symbol)
        .param("id", id)
        .update();
    return id;
  }

  /** The synthetic feed under the live provider's name; only the session's bars are served. */
  private CandleIngestionService ingestion(List<Candle> bars, String symbol) {
    var feed =
        new MarketDataProvider() {
          @Override
          public String name() {
            return provider.name();
          }

          @Override
          public Set<Interval> supportedIntervals() {
            return EnumSet.of(Interval.DAY);
          }

          @Override
          public List<Candle> candles(
              String providerKey, Interval interval, LocalDate from, LocalDate to) {
            return bars;
          }
        };
    return new CandleIngestionService(
        feed,
        candleRepository,
        new CandleValidator(calendar, QualityRules.defaults()),
        Clock.fixed(Instant.parse("2025-04-15T00:00:00Z"), MarketZones.IST));
  }

  private static Candle bar(LocalDate date, String o, String h, String l, String c, long v) {
    return Candle.daily(
        date, new BigDecimal(o), new BigDecimal(h), new BigDecimal(l), new BigDecimal(c), v);
  }
}
