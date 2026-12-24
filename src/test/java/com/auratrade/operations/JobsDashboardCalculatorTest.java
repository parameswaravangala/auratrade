package com.auratrade.operations;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.operations.JobsDashboard.JobStatus;
import com.auratrade.operations.JobsDashboard.Owed;
import com.auratrade.operations.JobsDashboardCalculator.BackfillRow;
import com.auratrade.operations.JobsDashboardCalculator.JobInput;
import com.auratrade.operations.JobsDashboardCalculator.LockRow;
import com.auratrade.platform.jobs.ExecutionJobService;
import com.auratrade.platform.jobs.JobRunRepository.JobRun;
import com.auratrade.platform.jobs.JobRunRepository.Status;
import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import com.auratrade.platform.jobs.JobRunner.LastTrigger;
import com.auratrade.platform.jobs.JobRunner.Result;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JobsDashboardCalculatorTest {

  static final Instant NOW = Instant.parse("2026-12-03T14:00:00Z"); // 19:30 IST
  static final ZoneId IST = ZoneId.of("Asia/Kolkata");
  static final String ME = "auratrade-me";
  static final LocalDate DAY = LocalDate.parse("2026-12-03");
  static final Owed NOTHING = new Owed(false, null, null, null, null);

  static JobRun run(long id, Status status, Instant start, Instant end) {
    return new JobRun(
        id, "eod-candles", Trigger.SCHEDULE, DAY, DAY, status, 10, 0, null, start, end);
  }

  static JobInput input(List<JobRun> runs, LockRow lock, LastTrigger trigger) {
    return new JobInput(
        "eod-candles",
        "Loads daily bars.",
        "0 30 19 * * *",
        "and after startup",
        runs,
        DAY,
        lock,
        trigger,
        NOTHING,
        false);
  }

  static JobsDashboard.ScheduledJobView view(boolean enabled, JobInput in) {
    return dashboard(enabled, List.of(in)).jobs().getFirst();
  }

  static JobsDashboard dashboard(boolean enabled, List<JobInput> jobs) {
    return JobsDashboardCalculator.build(
        NOW, IST, enabled, ME, jobs, List.of(), List.of(), List.of(), 0);
  }

  @Test
  void aRunningRowWithALiveLeaseIsRunning() {
    var in =
        input(
            List.of(run(2, Status.RUNNING, NOW.minusSeconds(120), null)),
            new LockRow(ME, NOW.plusSeconds(300)),
            null);
    var v = view(true, in);
    assertThat(v.status()).isEqualTo(JobStatus.RUNNING);
    assertThat(v.running().seconds()).isEqualTo(120);
    assertThat(v.lock().thisProcess()).isTrue();
    assertThat(v.lock().held()).isTrue();
    assertThat(v.progress().measurable()).isFalse();
  }

  @Test
  void aRunningRowWithoutALiveLeaseIsStale() {
    var in =
        input(
            List.of(run(2, Status.RUNNING, NOW.minusSeconds(3600), null)),
            new LockRow("auratrade-other", NOW.minusSeconds(60)),
            null);
    var v = view(true, in);
    assertThat(v.status()).isEqualTo(JobStatus.STALE);
    assertThat(v.lock().held()).isFalse();
    assertThat(v.lock().thisProcess()).isFalse();
  }

  @Test
  void aTriggerAfterTheLastRunDecidesTheStatus() {
    JobRun done = run(1, Status.SUCCEEDED, NOW.minusSeconds(7200), NOW.minusSeconds(7000));
    var skipped =
        input(
            List.of(done),
            null,
            new LastTrigger(
                Trigger.SCHEDULE, Result.NOTHING_DUE, NOW.minusSeconds(60), "nothing due"));
    assertThat(view(true, skipped).status()).isEqualTo(JobStatus.SUCCEEDED);
    assertThat(view(true, skipped).statusDetail()).isEqualTo("Last check found nothing to do.");
    var failedBefore =
        input(
            List.of(run(1, Status.FAILED, NOW.minusSeconds(7200), NOW.minusSeconds(7000))),
            null,
            new LastTrigger(
                Trigger.SCHEDULE, Result.NOTHING_DUE, NOW.minusSeconds(60), "nothing due"));
    assertThat(view(true, failedBefore).status()).isEqualTo(JobStatus.FAILED);
    var paused =
        input(
            List.of(done),
            null,
            new LastTrigger(Trigger.SCHEDULE, Result.PAUSED, NOW.minusSeconds(60), "Maintenance"));
    assertThat(view(true, paused).status()).isEqualTo(JobStatus.SKIPPED);

    var locked =
        input(
            List.of(done),
            null,
            new LastTrigger(
                Trigger.SCHEDULE,
                Result.LOCKED,
                NOW.minusSeconds(60),
                "lease held by another process"));
    var v = view(true, locked);
    assertThat(v.status()).isEqualTo(JobStatus.WAITING_ON_LOCK);
    assertThat(v.statusDetail()).contains("lease held by another process");

    var planFailed =
        input(
            List.of(done),
            null,
            new LastTrigger(
                Trigger.STARTUP, Result.FAILED, NOW.minusSeconds(60), "could not work out what"));
    assertThat(view(true, planFailed).status()).isEqualTo(JobStatus.FAILED);

    var older =
        input(
            List.of(done),
            null,
            new LastTrigger(Trigger.SCHEDULE, Result.NOTHING_DUE, NOW.minusSeconds(9000), null));
    assertThat(view(true, older).status()).isEqualTo(JobStatus.SUCCEEDED);
  }

  @Test
  void schedulesOffMeansDisabledWithNoNextRun() {
    var in =
        input(
            List.of(run(1, Status.FAILED, NOW.minusSeconds(7200), NOW.minusSeconds(7000))),
            null,
            null);
    var v = view(false, in);
    assertThat(v.status()).isEqualTo(JobStatus.DISABLED);
    assertThat(v.schedule().active()).isFalse();
    assertThat(v.schedule().nextRun()).isNull();
    assertThat(v.lastRun().status()).isEqualTo("FAILED");
    assertThat(dashboard(false, List.of(in)).notes())
        .anyMatch(n -> n.contains("Schedules are off"));
  }

  @Test
  void individuallyDisabledJobHasNoScheduleEvenWhenGlobalSchedulesAreOn() {
    var in =
        new JobInput(
            "historical-gap",
            "Historical repair",
            "0 5,35 0-5 * * *",
            null,
            List.of(),
            null,
            null,
            null,
            NOTHING,
            false,
            false);
    var v = view(true, in);
    assertThat(v.status()).isEqualTo(JobStatus.DISABLED);
    assertThat(v.statusDetail()).contains("individually disabled");
    assertThat(v.schedule().active()).isFalse();
    assertThat(v.schedule().nextRun()).isNull();
  }

  @Test
  void theNextRunIsComputedInIst() {
    var v = view(true, input(List.of(), null, null));
    // 14:00Z is 19:30 IST exactly; the next 19:30 IST is tomorrow's.
    assertThat(v.schedule().nextRun()).isEqualTo(Instant.parse("2026-12-04T14:00:00Z"));
    assertThat(v.schedule().words()).isEqualTo("daily at 19:30");
    assertThat(v.status()).isEqualTo(JobStatus.NEVER_RAN);
  }

  @Test
  void typicalDurationIsTheMedianOfCompletedRunsAndDurationsAreOldestFirst() {
    List<JobRun> runs = new ArrayList<>();
    long[] seconds = {100, 300, 200, 50};
    for (int i = 0; i < seconds.length; i++) {
      Instant start = NOW.minusSeconds(86_400L * (i + 1));
      runs.add(run(10 - i, Status.SUCCEEDED, start, start.plusSeconds(seconds[i])));
    }
    Instant failedStart = NOW.minusSeconds(86_400L * 6);
    runs.add(run(1, Status.FAILED, failedStart, failedStart.plusSeconds(5)));
    var v = view(true, input(runs, null, null));
    assertThat(v.typicalSeconds()).isEqualTo(150); // median of 50, 100, 200, 300
    assertThat(v.typicalSample()).isEqualTo(4);
    assertThat(v.durations())
        .extracting(JobsDashboard.DurationPoint::seconds)
        .containsExactly(5L, 50L, 200L, 300L, 100L);
    assertThat(v.history()).hasSize(5);
  }

  static BackfillRow backfill(long id, String interval, long pending, long done, long recent) {
    return new BackfillRow(
        id,
        "upstox",
        interval,
        DAY,
        DAY,
        "EQ",
        "PENDING",
        pending,
        done,
        0,
        done * 10,
        recent,
        null,
        NOW.minusSeconds(3600),
        null);
  }

  @Test
  void backfillEstimatesFollowTheRecentPaceInWorkOrder() {
    var queue =
        JobsDashboardCalculator.backfills(
            NOW,
            List.of(backfill(1, "DAY", 400, 600, 400), backfill(2, "MINUTE_1", 800, 0, 0)),
            List.of(),
            400);
    assertThat(queue.itemsPerHour()).isEqualTo(400);
    assertThat(queue.overall().percent()).isEqualTo(33.3); // 600 of 1800
    assertThat(queue.overall().estimatedFinish()).isEqualTo(NOW.plusSeconds(3 * 3600));
    assertThat(queue.open().get(0).estimatedFinish()).isEqualTo(NOW.plusSeconds(3600));
    assertThat(queue.open().get(1).queuePosition()).isEqualTo(2);
    assertThat(queue.open().get(1).estimatedFinish()).isEqualTo(NOW.plusSeconds(3 * 3600));
  }

  @Test
  void noRecentPaceMeansNoEstimate() {
    var queue =
        JobsDashboardCalculator.backfills(
            NOW, List.of(backfill(1, "DAY", 400, 600, 0)), List.of(), 0);
    assertThat(queue.overall().measurable()).isTrue();
    assertThat(queue.overall().estimatedFinish()).isNull();
    assertThat(queue.overall().basis()).contains("no estimate");
    assertThat(queue.open().getFirst().estimatedFinish()).isNull();
  }

  @Test
  void noOpenBackfillIsNotMeasurable() {
    var queue = JobsDashboardCalculator.backfills(NOW, List.of(), List.of(), 0);
    assertThat(queue.overall().measurable()).isFalse();
    assertThat(queue.overall().percent()).isNull();
  }

  @Test
  void theBackfillJobReportsTheQueueProgress() {
    var in =
        new JobInput(
            "backfill", null, "0 */15 * * * *", null, List.of(), null, null, null, NOTHING, true);
    var d =
        JobsDashboardCalculator.build(
            NOW,
            IST,
            true,
            ME,
            List.of(in),
            List.of(),
            List.of(backfill(1, "DAY", 1, 3, 3)),
            List.of(),
            3);
    assertThat(d.jobs().getFirst().progress().percent()).isEqualTo(75.0);
    assertThat(d.jobs().getFirst().schedule().nextRun())
        .isEqualTo(Instant.parse("2026-12-03T14:15:00Z"));
  }

  static ExecutionJobService.Snapshot execution(
      ExecutionJobService.Status status, List<ExecutionJobService.Stage> stages, String current) {
    return new ExecutionJobService.Snapshot(
        UUID.randomUUID(),
        "STRATEGY_VALIDATION",
        "Strategy validation · rs",
        status,
        stages,
        current,
        0,
        0,
        "working",
        null,
        null,
        NOW.minusSeconds(600),
        NOW.minusSeconds(600),
        null);
  }

  @Test
  void anExecutionJobEstimatesItsCurrentStageOnly() {
    var stages =
        List.of(
            new ExecutionJobService.Stage(
                "prepare",
                "Prepare",
                1,
                "completed",
                1,
                1,
                null,
                NOW.minusSeconds(600),
                NOW.minusSeconds(400)),
            new ExecutionJobService.Stage(
                "replay",
                "Replay signals",
                2,
                "running",
                25,
                100,
                null,
                NOW.minusSeconds(100),
                null),
            new ExecutionJobService.Stage(
                "simulate", "Simulate", 3, "pending", 0, 0, null, null, null));
    var v =
        JobsDashboardCalculator.execution(
            NOW, execution(ExecutionJobService.Status.RUNNING, stages, "replay"));
    assertThat(v.stageNumber()).isEqualTo(2);
    assertThat(v.stageCount()).isEqualTo(3);
    assertThat(v.stageName()).isEqualTo("Replay signals");
    assertThat(v.stageProgress().percent()).isEqualTo(25.0);
    // 25 in 100 s, so 75 more take 300 s.
    assertThat(v.stageProgress().estimatedFinish()).isEqualTo(NOW.plusSeconds(300));
    assertThat(v.stageProgress().basis()).contains("Current stage only");
    assertThat(v.cancellable()).isTrue();
    assertThat(v.seconds()).isEqualTo(600);
  }

  @Test
  void aStageWithoutCountsOrAFinishedJobIsNotMeasurable() {
    var noCounts =
        List.of(
            new ExecutionJobService.Stage(
                "prepare", "Prepare", 1, "running", 0, 0, null, NOW.minusSeconds(10), null));
    assertThat(
            JobsDashboardCalculator.execution(
                    NOW, execution(ExecutionJobService.Status.RUNNING, noCounts, "prepare"))
                .stageProgress()
                .measurable())
        .isFalse();
    var done =
        JobsDashboardCalculator.execution(
            NOW, execution(ExecutionJobService.Status.COMPLETED, noCounts, "prepare"));
    assertThat(done.stageProgress().measurable()).isFalse();
    assertThat(done.cancellable()).isFalse();
  }
}
