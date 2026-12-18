package com.auratrade.platform.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import com.auratrade.platform.jobs.JobRunner.Result;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Job execution disabled (auratrade.jobs.enabled=false): every trigger is refused up front. */
class JobRunnerGateTest {

  private final Clock clock = Clock.fixed(Instant.parse("2026-12-18T12:00:00Z"), ZoneOffset.UTC);

  private static final class CountingJob implements ScheduledJob {
    final AtomicInteger plans = new AtomicInteger();
    final AtomicInteger executions = new AtomicInteger();

    @Override
    public String name() {
      return "eod-candles";
    }

    @Override
    public Optional<JobWindow> plan(Optional<LocalDate> lastSucceeded) {
      plans.incrementAndGet();
      return Optional.of(new JobWindow(LocalDate.of(2026, 12, 17), LocalDate.of(2026, 12, 17)));
    }

    @Override
    public JobOutcome execute(JobWindow window) {
      executions.incrementAndGet();
      return new JobOutcome(1, 0, null);
    }
  }

  @Test
  void disabledRefusesEveryTriggerBeforeAnyLeasePlanOrWrite() {
    JobRunRepository runs = mock(JobRunRepository.class);
    CountingJob job = new CountingJob();
    try (JobRunner runner = new JobRunner(runs, clock, Duration.ofMinutes(10), false)) {
      for (Trigger trigger : Trigger.values()) {
        assertThat(runner.run(job, trigger)).isEqualTo(Result.DISABLED);
      }
      assertThat(job.plans.get()).isZero();
      assertThat(job.executions.get()).isZero();
      verifyNoInteractions(runs);
      assertThat(runner.isRunningHere("eod-candles")).isFalse();
      assertThat(runner.lastTriggers().get("eod-candles").result()).isEqualTo(Result.DISABLED);
      assertThat(runner.executionEnabled()).isFalse();
    }
  }
}
