package com.auratrade.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.jobs.ScheduledJob;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.server.ResponseStatusException;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class JobMaintenanceIT extends PostgresIntegrationTest {
  @Autowired JdbcClient jdbc;
  @Autowired PlatformTransactionManager tx;
  @Autowired JobRunRepository runs;

  @Test
  void holdsPersistExpireAndRejectStaleWrites() {
    Clock now = Clock.fixed(Instant.parse("2026-11-26T10:00:00Z"), ZoneOffset.UTC);
    ScheduledJob job = JobsDashboardControllerMvcTest.JOB;
    AuditLog log = new AuditLog(jdbc, now);
    var controller = new JobMaintenance(jdbc, log, now, tx, List.of(job));
    jdbc.sql("delete from job_maintenance where job_name='eod-candles'").update();
    try (var runner = new JobRunner(runs, now, Duration.ofHours(1), true);
        var later =
            new JobRunner(
                runs, Clock.offset(now, Duration.ofMinutes(16)), Duration.ofHours(1), true);
        var muchLater =
            new JobRunner(
                runs, Clock.offset(now, Duration.ofDays(400)), Duration.ofHours(1), true)) {
      var change = new JobMaintenance.Change(0L, 15, "Vendor repair");
      var saved = controller.update(job.name(), change, () -> "operator-test");
      assertThat(saved.active()).isTrue();
      assertThat(controller.policies()).contains(saved);
      assertThatThrownBy(() -> controller.update(job.name(), change, () -> "operator-test"))
          .isInstanceOf(ResponseStatusException.class);
      assertThat(runner.run(job, JobRunRepository.Trigger.SCHEDULE))
          .isEqualTo(JobRunner.Result.PAUSED);
      assertThat(runner.run(job, JobRunRepository.Trigger.STARTUP))
          .isEqualTo(JobRunner.Result.PAUSED);
      assertThat(runner.run(job, JobRunRepository.Trigger.MANUAL))
          .isEqualTo(JobRunner.Result.NOTHING_DUE);

      assertThat(
              controller
                  .update(
                      job.name(),
                      new JobMaintenance.Change(1L, 0, "Vendor restored"),
                      () -> "operator-test")
                  .active())
          .isFalse();
      assertThat(runner.run(job, JobRunRepository.Trigger.SCHEDULE))
          .isEqualTo(JobRunner.Result.NOTHING_DUE);
      assertThat(log.recent(2, null, "operator-test"))
          .extracting(AuditLog.Entry::action)
          .containsExactly("JOB_RESUMED", "JOB_PAUSED");
      controller.update(
          job.name(), new JobMaintenance.Change(2L, 15, "Expiry check"), () -> "operator-test");
      assertThat(later.run(job, JobRunRepository.Trigger.SCHEDULE))
          .isEqualTo(JobRunner.Result.NOTHING_DUE);

      var off =
          controller.update(
              job.name(),
              new JobMaintenance.Change(3L, JobMaintenance.UNTIL_TURNED_ON, "Not needed"),
              () -> "operator-test");
      assertThat(off.active()).isTrue();
      assertThat(off.untilTurnedOn()).isTrue();
      assertThat(off.until()).isNull();
      assertThat(controller.policies()).contains(off);
      assertThat(muchLater.run(job, JobRunRepository.Trigger.SCHEDULE))
          .isEqualTo(JobRunner.Result.PAUSED);
      assertThat(muchLater.run(job, JobRunRepository.Trigger.MANUAL))
          .isEqualTo(JobRunner.Result.NOTHING_DUE);
      assertThat(log.recent(1, null, "operator-test"))
          .extracting(AuditLog.Entry::action)
          .containsExactly("JOB_TURNED_OFF");
      controller.update(
          job.name(), new JobMaintenance.Change(4L, 0, "Needed again"), () -> "operator-test");
      assertThat(muchLater.run(job, JobRunRepository.Trigger.SCHEDULE))
          .isEqualTo(JobRunner.Result.NOTHING_DUE);
    } finally {
      jdbc.sql("delete from job_maintenance where job_name='eod-candles'").update();
    }
  }
}
