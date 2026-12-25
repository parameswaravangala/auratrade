package com.auratrade.operations;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.operations.JobsDashboard.BackfillQueue;
import com.auratrade.operations.JobsDashboard.ExecutionJobView;
import com.auratrade.operations.JobsDashboard.JobStatus;
import com.auratrade.operations.JobsDashboard.Owed;
import com.auratrade.operations.JobsDashboard.Progress;
import com.auratrade.operations.JobsDashboard.RunView;
import com.auratrade.operations.JobsDashboard.Schedule;
import com.auratrade.operations.JobsDashboard.ScheduledJobView;
import com.auratrade.operations.OperationsOverview.Check;
import com.auratrade.operations.OperationsOverview.Level;
import com.auratrade.operations.OperationsOverview.Service;
import com.auratrade.operations.OperationsOverview.Status;
import com.auratrade.platform.jobs.JobRunRepository.JobRun;
import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OperationsCalculatorTest {

  static final ZoneId IST = ZoneId.of("Asia/Kolkata");
  static final Instant NOW = Instant.parse("2026-12-03T17:30:00Z"); // 23:00 IST
  static final Progress NONE = Progress.notMeasurable("not counted");

  static RunView run(String status, String start, String detail) {
    Instant s = Instant.parse(start);
    return new RunView(
        1,
        "SCHEDULE",
        LocalDate.of(2026, 12, 3),
        LocalDate.of(2026, 12, 3),
        status,
        10,
        0,
        detail,
        s,
        s.plusSeconds(8),
        8L);
  }

  static ScheduledJobView job(String name, JobStatus status, RunView last, Owed owed) {
    return new ScheduledJobView(
        name,
        name + " purpose",
        new Schedule("0 0 20 * * *", "daily at 20:00", null, true, NOW.plusSeconds(3600)),
        status,
        null,
        null,
        owed,
        LocalDate.of(2026, 12, 3),
        null,
        null,
        last,
        NONE,
        null,
        0,
        List.of(),
        last == null ? List.of() : List.of(last));
  }

  static final Owed NOTHING = new Owed(false, null, null, null, null);

  static JobRun jobRun(
      String job, com.auratrade.platform.jobs.JobRunRepository.Status s, String at, String detail) {
    Instant i = Instant.parse(at);
    return new JobRun(1, job, Trigger.SCHEDULE, null, null, s, 7, 0, detail, i, i.plusSeconds(5));
  }

  static OperationsCalculator.Inputs inputs(
      List<ScheduledJobView> jobs,
      List<ExecutionJobView> executions,
      List<JobRun> today,
      String calendarWarning) {
    JobsDashboard d =
        new JobsDashboard(
            NOW,
            true,
            jobs,
            executions,
            new BackfillQueue(Progress.notMeasurable("none open"), 0, List.of(), List.of()),
            List.of());
    return new OperationsCalculator.Inputs(
        NOW,
        IST,
        d,
        today,
        List.of(new Service("PostgreSQL", Level.OK, "reachable · 2 ms", null)),
        List.of(new Check("Database", Level.OK, "reachable · 2 ms")),
        List.of(),
        calendarWarning,
        "backfill",
        List.of());
  }

  @Test
  void allFineIsHealthyAndThePipelineFollowsTheChainOrder() {
    var r = run("SUCCEEDED", "2026-12-03T14:30:00Z", null);
    var o =
        OperationsCalculator.build(
            inputs(
                List.of(
                    job("paper-trading", JobStatus.SUCCEEDED, r, NOTHING),
                    job("eod-candles", JobStatus.SUCCEEDED, r, NOTHING),
                    job("backfill", JobStatus.SUCCEEDED, r, NOTHING)),
                List.of(),
                List.of(),
                null));

    assertThat(o.status()).isEqualTo(Status.HEALTHY);
    assertThat(o.headline()).isEqualTo("Healthy");
    assertThat(o.checksOk()).isEqualTo(o.checksTotal());
    assertThat(o.pipeline())
        .extracting(p -> p.job())
        .containsExactly("eod-candles", "paper-trading");
    assertThat(o.pipeline().getFirst().ranToday()).isTrue();
    assertThat(o.alerts()).isEmpty();
    assertThat(o.day()).isEqualTo(LocalDate.of(2026, 12, 3));
  }

  @Test
  void aFailedJobAndAnUncoveredYearAreCountedAndRaisedAsAlerts() {
    var failed = run("FAILED", "2026-12-03T14:00:00Z", "benchmark NIFTY has no candle");
    var o =
        OperationsCalculator.build(
            inputs(
                List.of(
                    job("eod-candles", JobStatus.FAILED, failed, NOTHING),
                    job(
                        "paper-trading",
                        JobStatus.SUCCEEDED,
                        run("SUCCEEDED", "2026-12-03T14:45:00Z", null),
                        new Owed(false, null, null, null, "calendar does not cover 2027"))),
                List.of(),
                List.of(
                    jobRun(
                        "eod-candles",
                        com.auratrade.platform.jobs.JobRunRepository.Status.FAILED,
                        "2026-12-03T14:00:00Z",
                        "benchmark NIFTY has no candle")),
                "does not cover 2027 yet"));

    assertThat(o.status()).isEqualTo(Status.FAILING);
    assertThat(o.headline()).isEqualTo("2 failing, 1 to look at");
    assertThat(o.counts().runsToday()).isEqualTo(1);
    assertThat(o.counts().failedToday()).isEqualTo(1);
    assertThat(o.alerts())
        .extracting(a -> a.title())
        .contains(
            "eod-candles failed", "paper-trading cannot plan its next run", "Trading calendar");
    assertThat(o.alerts().getFirst().level()).isEqualTo(Level.FAIL);
    assertThat(o.pipeline().getFirst().level()).isEqualTo(Level.FAIL);
    assertThat(o.timeline().getFirst().text())
        .isEqualTo("eod-candles failed in 5 s: benchmark NIFTY has no candle");
  }

  @Test
  void aJobThatFailedEarlierTodayButSucceededSinceIsInformation() {
    var o =
        OperationsCalculator.build(
            inputs(
                List.of(
                    job(
                        "eod-candles",
                        JobStatus.SUCCEEDED,
                        run("SUCCEEDED", "2026-12-03T14:10:00Z", null),
                        NOTHING)),
                List.of(),
                List.of(
                    jobRun(
                        "eod-candles",
                        com.auratrade.platform.jobs.JobRunRepository.Status.SUCCEEDED,
                        "2026-12-03T14:10:00Z",
                        null),
                    jobRun(
                        "eod-candles",
                        com.auratrade.platform.jobs.JobRunRepository.Status.FAILED,
                        "2026-12-03T14:00:00Z",
                        "boom")),
                null));

    assertThat(o.status()).isEqualTo(Status.HEALTHY);
    assertThat(o.alerts())
        .singleElement()
        .satisfies(a -> {
          assertThat(a.level()).isEqualTo(Level.INFO);
          assertThat(a.title()).isEqualTo("eod-candles failed earlier today, then succeeded");
        });
    assertThat(o.counts().completedToday()).isEqualTo(1);
    assertThat(o.counts().failedToday()).isEqualTo(1);
  }

  @Test
  void successfulBackfillBatchesAreOneTimelineLineAndRunningExecutionsAreActive() {
    var exec =
        new ExecutionJobView(
            UUID.fromString("6f1c6f1e-0000-4000-8000-000000000001"),
            "STRATEGY_VALIDATION",
            "Strategy validation · rs",
            "RUNNING",
            "Replay signals",
            2,
            5,
            NONE,
            null,
            null,
            Instant.parse("2026-12-03T17:00:00Z"),
            Instant.parse("2026-12-03T17:00:00Z"),
            null,
            1800L,
            true);
    var o =
        OperationsCalculator.build(
            inputs(
                List.of(job("backfill", JobStatus.SUCCEEDED, null, NOTHING)),
                List.of(exec),
                List.of(
                    jobRun(
                        "backfill",
                        com.auratrade.platform.jobs.JobRunRepository.Status.SUCCEEDED,
                        "2026-12-03T17:15:00Z",
                        null),
                    jobRun(
                        "backfill",
                        com.auratrade.platform.jobs.JobRunRepository.Status.SUCCEEDED,
                        "2026-12-03T17:00:00Z",
                        null)),
                null));

    assertThat(o.timeline())
        .extracting(e -> e.text())
        .contains("backfill: 2 batches today, 14 items", "Strategy validation · rs submitted");
    assertThat(o.active().getFirst().name()).isEqualTo("Strategy validation · rs");
    assertThat(o.active().getFirst().detail()).isEqualTo("stage 2 of 5: Replay signals");
    assertThat(o.counts().runningNow()).isEqualTo(1);
    assertThat(o.counts().executionsToday()).isEqualTo(1);
  }
}
