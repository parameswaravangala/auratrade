package com.auratrade.operations;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.operations.OperationsOverview.Level;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The Operations Center over a real database (ADR 0082). */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    classes = {com.auratrade.AuraTradeApplication.class, OperationsServiceIT.FixedClock.class})
class OperationsServiceIT extends PostgresIntegrationTest {

  static final Instant NOW = Instant.parse("2026-12-03T17:30:00Z"); // 23:00 IST

  @TestConfiguration
  static class FixedClock {
    @Bean
    @Primary
    Clock fixedClock() {
      return Clock.fixed(NOW, ZoneOffset.UTC);
    }
  }

  @Autowired OperationsService service;
  @Autowired ResourceSampler sampler;
  @Autowired JdbcClient jdbc;

  @BeforeEach
  void clean() {
    jdbc.sql("truncate job_run, job_lock, backfill_item, backfill_request restart identity")
        .update();
  }

  private void run(String job, String status, String start, String detail) {
    Instant s = Instant.parse(start);
    jdbc.sql(
            """
            insert into job_run (job_name, trigger_type, window_from, window_to, status,
                                 items_ok, items_failed, detail, started_at, finished_at)
            values (:job, 'SCHEDULE', '2026-12-03', '2026-12-03', :status, 5, 0, :detail,
                    :start, :end)
            """)
        .param("job", job)
        .param("status", status)
        .param("detail", detail)
        .param("start", Timestamp.from(s))
        .param("end", Timestamp.from(s.plusSeconds(8)))
        .update();
  }

  @Test
  @org.springframework.transaction.annotation.Transactional
  void historicalCoverageCountsExactDatesAndSeparatesConfirmationFromEligibility() {
    jdbc.sql("delete from candle where bar_interval = 'DAY' and ts < '2020-01-01 00:00:00+05:30'")
        .update();
    long id =
        jdbc.sql(
                """
                insert into instrument
                  (exchange, trading_symbol, series, segment, instrument_type, tick_size,
                   lot_size, first_seen_on, last_seen_on)
                values ('NSE', 'COVERAGE_FIXTURE', 'EQ', 'NSE_EQ', 'EQ', 0.05, 1,
                        '2026-12-03', '2026-12-03')
                returning id
                """)
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into candle
              (instrument_id, bar_interval, ts, open, high, low, close, volume, source,
               ingested_at, history_confirmed_at)
            values (:id, 'DAY', '2018-01-01 00:00:00+05:30', 100, 101, 99, 100, 10,
                    'UPSTOX', :now, :now),
                   (:id, 'DAY', '2018-01-06 00:00:00+05:30', 100, 101, 99, 100, 10,
                    'UPSTOX', :now, null),
                   (:id, 'DAY', '2018-01-02 00:00:00+05:30', 100, 101, 99, 100, 10,
                    'SYNTHETIC', :now, null)
            """)
        .param("id", id)
        .param("now", Timestamp.from(NOW))
        .update();

    var coverage = service.countCoverage();
    assertThat(coverage.years()).hasSize(6);
    assertThat(coverage.years().getFirst().year()).isEqualTo(2014);
    assertThat(coverage.years().getFirst().observedSessions()).isZero();
    var y = coverage.years().get(4);
    assertThat(y.year()).isEqualTo(2018);
    assertThat(y.observedSessions()).isEqualTo(1);
    assertThat(y.missingSessions()).isEqualTo(y.expectedSessions() - 1);
    assertThat(y.unexpectedDates()).isEqualTo(1);
    assertThat(y.candleRows()).isEqualTo(2);
    assertThat(y.confirmedRows()).isEqualTo(1);
    assertThat(y.instruments()).isEqualTo(1);
    assertThat(y.status()).isEqualTo("HISTORICAL_ELIGIBILITY_UNVERIFIED");
  }

  private void feed(String id, String outcome, String attempt, String success) {
    jdbc.sql(
            """
            update intelligence_feed_monitor
            set enabled = true, interval_minutes = 30, last_outcome = :outcome,
                last_attempt = now() - cast(:attempt as interval),
                last_success = now() - cast(:success as interval)
            where feed_id = :id
            """)
        .param("id", id)
        .param("outcome", outcome)
        .param("attempt", attempt)
        .param("success", success)
        .update();
  }

  @Test
  @org.springframework.transaction.annotation.Transactional
  void homeNamesSourcesThatStoppedAnsweringButNotOneMissedAnswer() {
    feed("GDELT", "RATE_LIMITED", "5 minutes", null);
    feed("SEBI", "FAILED", "5 minutes", "2 hours");
    feed("RBI", "FAILED", "5 minutes", "35 minutes"); // the first miss
    feed("PIB", "OK", "5 minutes", "5 minutes");
    feed("WORLD_BANK", "FAILED", "5 minutes", null);
    jdbc.sql("update intelligence_feed_monitor set enabled = false where feed_id = 'WORLD_BANK'")
        .update();

    OperationsOverview o = service.overview();

    assertThat(o.alerts())
        .filteredOn(a -> a.source().equals("sources"))
        .extracting(OperationsOverview.Alert::title)
        .containsExactlyInAnyOrder(
            "GDELT DOC is not answering",
            "Securities and Exchange Board of India is not answering");
    assertThat(o.checks())
        .filteredOn(c -> c.name().equals("News and data sources"))
        .singleElement()
        .satisfies(c -> assertThat(c.level()).isEqualTo(Level.WARN));
  }

  @Test
  void countsTodaysRunsInIstAndReportsTheChainServicesAndResources() {
    run("eod-candles", "SUCCEEDED", "2026-12-02T14:00:00Z", null); // yesterday in IST
    run("eod-candles", "FAILED", "2026-12-03T14:00:00Z", "benchmark NIFTY has no candle");
    run("eod-candles", "SUCCEEDED", "2026-12-03T14:06:00Z", null);
    run("discovery-ranking", "SUCCEEDED", "2026-12-03T14:40:00Z", null);
    sampler.sample();

    OperationsOverview o = service.overview();

    assertThat(o.day()).hasToString("2026-12-03");
    assertThat(o.counts().runsToday()).isEqualTo(3);
    assertThat(o.counts().failedToday()).isEqualTo(1);
    assertThat(o.counts().completedToday()).isEqualTo(2);
    assertThat(o.pipeline())
        .extracting(OperationsOverview.PipelineStep::job)
        .startsWith(
            "instrument-master",
            "eod-candles",
            "price-adjustments",
            "regime-current",
            "discovery-ranking");
    assertThat(o.alerts())
        .extracting(OperationsOverview.Alert::title)
        .contains("eod-candles failed earlier today, then succeeded");
    // The calendar ships through 2026, so in December it warns about 2027.
    assertThat(o.checks())
        .filteredOn(c -> c.name().equals("Trading calendar"))
        .singleElement()
        .satisfies(c -> assertThat(c.level()).isEqualTo(Level.WARN));
    assertThat(o.services())
        .extracting(OperationsOverview.Service::name)
        .contains("PostgreSQL", "Job scheduler", "Upstox live feed", "Ollama (local LLM)");
    assertThat(o.services().getFirst().level()).isEqualTo(Level.OK);
    assertThat(o.resources())
        .filteredOn(r -> r.name().equals("JVM heap used"))
        .singleElement()
        .satisfies(r -> {
          assertThat(r.value()).isPositive();
          assertThat(r.series()).isNotEmpty();
        });
    assertThat(o.checksTotal()).isGreaterThanOrEqualTo(o.checksOk());
  }
}
