package com.auratrade.operations;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.operations.JobsDashboard.JobStatus;
import com.auratrade.operations.JobsDashboard.ScheduledJobView;
import com.auratrade.platform.jobs.ExecutionJobService;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The dashboard over a real database: run history, a lease held by another process, a backfill with
 * recent progress, an execution job in a stage, and every registered job with its schedule.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    classes = {com.auratrade.AuraTradeApplication.class, JobsDashboardServiceIT.FixedClock.class})
class JobsDashboardServiceIT extends PostgresIntegrationTest {

  static final Instant NOW = Instant.parse("2026-12-03T14:00:00Z"); // 19:30 IST

  @TestConfiguration
  static class FixedClock {
    @Bean
    @Primary
    Clock fixedClock() {
      return Clock.fixed(NOW, ZoneOffset.UTC);
    }
  }

  @Autowired JobsDashboardService service;
  @Autowired ExecutionJobService executions;
  @Autowired JdbcClient jdbc;

  @BeforeEach
  void clean() {
    jdbc.sql("truncate job_run, job_lock, backfill_item, backfill_request restart identity")
        .update();
  }

  private void run(String job, String status, Instant start, Instant end, String detail) {
    jdbc.sql(
            """
            insert into job_run (job_name, trigger_type, window_from, window_to, status,
                                 items_ok, items_failed, detail, started_at, finished_at)
            values (:job, 'SCHEDULE', '2026-12-02', '2026-12-02', :status, 5, 0, :detail,
                    :start, :end)
            """)
        .param("job", job)
        .param("status", status)
        .param("detail", detail)
        .param("start", Timestamp.from(start))
        .param("end", end == null ? null : Timestamp.from(end))
        .update();
  }

  private long instrument(String symbol, String isin) {
    jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'EQ', :symbol, 'EQ', 'EQ', :symbol, :isin, 0.05, 1,
                    '2026-02-01', '2026-02-01')
            on conflict do nothing
            """)
        .param("symbol", symbol)
        .param("isin", isin)
        .update();
    return jdbc.sql("select id from instrument where isin = :isin")
        .param("isin", isin)
        .query(Long.class)
        .single();
  }

  private void item(long request, long instrument, String status, Instant updated, String error) {
    jdbc.sql(
            """
            insert into backfill_item (request_id, instrument_id, trading_symbol, provider_key,
                                       status, attempts, candles_stored, last_error, updated_at)
            values (:req, :inst, 'X', 'K', :status, 1, 100, :error, :updated)
            """)
        .param("req", request)
        .param("inst", instrument)
        .param("status", status)
        .param("error", error)
        .param("updated", Timestamp.from(updated))
        .update();
  }

  private long request(String interval, String status) {
    return jdbc.sql(
            """
            insert into backfill_request (source, bar_interval, date_from, date_to, series,
                                          status, created_at)
            values ('upstox', :interval, '2026-11-01', '2026-11-30', 'EQ', :status, :now)
            returning id
            """)
        .param("interval", interval)
        .param("status", status)
        .param("now", Timestamp.from(NOW.minusSeconds(7200)))
        .query(Long.class)
        .single();
  }

  private static ScheduledJobView job(JobsDashboard d, String name) {
    return d.jobs().stream().filter(j -> j.name().equals(name)).findFirst().orElseThrow();
  }

  @Test
  void everyRegisteredJobIsListedWithPurposeAndSchedule() {
    JobsDashboard d = service.dashboard();

    assertThat(d.jobs())
        .extracting(ScheduledJobView::name)
        .contains(
            "backfill",
            "historical-gap",
            "discovery-ranking",
            "eod-candles",
            "instrument-master",
            "paper-trading",
            "price-adjustments",
            "regime-snapshot",
            "shadow-paper",
            "watchlist-auto");
    assertThat(d.jobs()).allSatisfy(j -> assertThat(j.purpose()).isNotBlank());
    assertThat(job(d, "eod-candles").schedule().words()).isEqualTo("daily at 19:30");
    assertThat(job(d, "backfill").schedule().words()).isEqualTo("every 15 minutes");
    // Tests run without auratrade.jobs.enabled: schedules are off and say so.
    assertThat(d.schedulesEnabled()).isFalse();
    assertThat(job(d, "eod-candles").status()).isEqualTo(JobStatus.DISABLED);
    assertThat(job(d, "eod-candles").schedule().nextRun()).isNull();
  }

  @Test
  void historicalGapIsDisabledAndCorrectionIsFirstInDashboardQueue() {
    long bulk = request("DAY", "PENDING");
    long correction = request("DAY", "PENDING");
    jdbc.sql("update backfill_request set date_from = date_to where id = :id")
        .param("id", correction)
        .update();
    long intraday = request("MINUTE_1", "PENDING");

    JobsDashboard d = service.dashboard();
    assertThat(job(d, "historical-gap").status()).isEqualTo(JobStatus.DISABLED);
    assertThat(job(d, "historical-gap").schedule().nextRun()).isNull();
    assertThat(d.backfills().open())
        .extracting(JobsDashboard.BackfillView::id)
        .containsExactly(correction, bulk, intraday);
  }

  @Test
  void historyLeaseAndCatchUpComeFromTheDatabase() {
    run("eod-candles", "SUCCEEDED", NOW.minusSeconds(86_400), NOW.minusSeconds(86_000), "ok");
    run("eod-candles", "RUNNING", NOW.minusSeconds(60), null, null);
    jdbc.sql(
            "insert into job_lock (job_name, locked_until, locked_by) values ('eod-candles', :u,"
                + " 'auratrade-elsewhere')")
        .param("u", Timestamp.from(NOW.plusSeconds(300)))
        .update();

    ScheduledJobView eod = job(service.dashboard(), "eod-candles");

    assertThat(eod.status()).isEqualTo(JobStatus.RUNNING);
    assertThat(eod.running().seconds()).isEqualTo(60);
    assertThat(eod.lastRun().status()).isEqualTo("SUCCEEDED");
    assertThat(eod.lastRun().seconds()).isEqualTo(400);
    assertThat(eod.lock().holder()).isEqualTo("auratrade-elsewhere");
    assertThat(eod.lock().thisProcess()).isFalse();
    assertThat(eod.lock().held()).isTrue();
    assertThat(eod.coveredThrough()).hasToString("2026-12-02");
    assertThat(eod.typicalSeconds()).isEqualTo(400);
    assertThat(eod.history()).hasSize(2);
    // The EOD plan at 19:30 IST, cutoff 19:00, with 2026-12-02 done: today's session is owed.
    assertThat(eod.owed().error()).isNull();
    assertThat(eod.owed().due()).isTrue();
    assertThat(eod.owed().to()).hasToString("2026-12-03");
  }

  @Test
  void backfillProgressAndPaceComeFromItems() {
    long open = request("DAY", "PENDING");
    long done = request("MINUTE_1", "CANCELLED");
    long a = instrument("DASHA", "INE999Z01011");
    long b = instrument("DASHB", "INE999Z01029");
    long c = instrument("DASHC", "INE999Z01037");
    item(open, a, "DONE", NOW.minusSeconds(600), null);
    item(open, b, "FAILED", NOW.minusSeconds(7200), "HTTP 500 for K");
    item(open, c, "PENDING", NOW.minusSeconds(600), null);
    item(done, a, "DONE", NOW.minusSeconds(900), null);

    JobsDashboard d = service.dashboard();

    var queue = d.backfills();
    assertThat(queue.itemsPerHour()).isEqualTo(2); // a in both requests; the failure is older
    assertThat(queue.open())
        .singleElement()
        .satisfies(v -> {
          assertThat(v.id()).isEqualTo(open);
          assertThat(v.done()).isEqualTo(1);
          assertThat(v.failed()).isEqualTo(1);
          assertThat(v.pending()).isEqualTo(1);
          assertThat(v.percent()).isEqualTo(66.7);
          assertThat(v.finishedLastHour()).isEqualTo(1);
          assertThat(v.lastError()).isEqualTo("HTTP 500 for K");
          assertThat(v.queuePosition()).isEqualTo(1);
          assertThat(v.estimatedFinish()).isEqualTo(NOW.plusSeconds(1800)); // 1 left at 2 an hour
        });
    assertThat(queue.recent())
        .extracting(JobsDashboard.BackfillView::status)
        .containsExactly("CANCELLED");
    assertThat(job(d, "backfill").progress().percent()).isEqualTo(66.7);
  }

  @Test
  void aRunningExecutionJobShowsItsStage() throws Exception {
    CountDownLatch inStage = new CountDownLatch(1), release = new CountDownLatch(1);
    var submitted =
        executions.submit(
            "TEST_JOB",
            "Dashboard test",
            List.of(
                new ExecutionJobService.StageDefinition("one", "Stage one", 1),
                new ExecutionJobService.StageDefinition("two", "Stage two", 2)),
            reporter -> {
              reporter.stage("one", "Stage one", 1, 1);
              reporter.stage("two", "Stage two", 2, 4);
              reporter.progress(1, 4, "one of four");
              inStage.countDown();
              release.await(10, TimeUnit.SECONDS);
              return "done";
            });
    try {
      assertThat(inStage.await(10, TimeUnit.SECONDS)).isTrue();
      var view =
          service.dashboard().executions().stream()
              .filter(e -> e.id().equals(submitted.id()))
              .findFirst()
              .orElseThrow();
      assertThat(view.status()).isEqualTo("RUNNING");
      assertThat(view.stageNumber()).isEqualTo(2);
      assertThat(view.stageCount()).isEqualTo(2);
      assertThat(view.stageName()).isEqualTo("Stage two");
      assertThat(view.stageProgress().percent()).isEqualTo(25.0);
      assertThat(view.cancellable()).isTrue();
    } finally {
      release.countDown();
    }
  }

  @Test
  void historyCoversWholeIstDaysAndCountsEveryRunWhateverIsListed() {
    // 1 December IST starts at 18:30 UTC on 30 November.
    run("eod-candles", "FAILED", at("2026-11-30T18:29:59Z"), at("2026-11-30T18:30:10Z"), "before");
    run("eod-candles", "SUCCEEDED", at("2026-11-30T18:30:00Z"), at("2026-11-30T18:30:10Z"), "a");
    run("eod-candles", "FAILED", at("2026-12-01T10:00:00Z"), at("2026-12-01T10:00:30Z"), "b");
    run("eod-candles", "PARTIAL", at("2026-12-02T18:29:59Z"), at("2026-12-02T18:31:59Z"), "c");
    run(
        "eod-candles",
        "SUCCEEDED",
        at("2026-12-02T18:30:00Z"),
        at("2026-12-02T18:31:00Z"),
        "after");
    run("backfill", "FAILED", at("2026-12-01T10:00:00Z"), at("2026-12-01T10:00:30Z"), "other job");
    var from = java.time.LocalDate.parse("2026-12-01");
    var to = java.time.LocalDate.parse("2026-12-02");

    var all = service.history("eod-candles", from, to, null, 2);
    assertThat(all.matching()).isEqualTo(3);
    assertThat(all.runs()).extracting(JobsDashboard.RunView::detail).containsExactly("c", "b");
    assertThat(all.summary()).isEqualTo(new JobHistory.Summary(3, 1, 1, 1, 0, 15, 0, 30L, 120L));
    assertThat(all.days())
        .containsExactly(new JobHistory.Day(from, 1, 0, 1, 0), new JobHistory.Day(to, 0, 1, 0, 0));

    var failed = service.history("eod-candles", from, to, "FAILED", 100);
    assertThat(failed.matching()).isEqualTo(1);
    assertThat(failed.runs()).extracting(JobsDashboard.RunView::detail).containsExactly("b");
    assertThat(failed.summary().runs()).isEqualTo(3);

    var quiet = service.history("price-adjustments", from, to, null, 100);
    assertThat(quiet.runs()).isEmpty();
    assertThat(quiet.summary().typicalSeconds()).isNull();
  }

  @Test
  void historyRefusesWhatItCannotAnswer() {
    var day = java.time.LocalDate.parse("2026-12-01");
    for (org.assertj.core.api.ThrowableAssert.ThrowingCallable bad :
        List.<org.assertj.core.api.ThrowableAssert.ThrowingCallable>of(
            () -> service.history("nope", day, day, null, 100),
            () -> service.history("eod-candles", day, day.minusDays(1), null, 100),
            () -> service.history("eod-candles", day, day.plusDays(366), null, 100),
            () -> service.history("eod-candles", day, day, "SKIPPED", 100),
            () -> service.history("eod-candles", day, day, null, 1001))) {
      org.assertj.core.api.Assertions.assertThatThrownBy(bad)
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  private static Instant at(String text) {
    return Instant.parse(text);
  }
}
