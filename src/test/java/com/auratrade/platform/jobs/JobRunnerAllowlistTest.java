package com.auratrade.platform.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import com.auratrade.platform.jobs.JobRunner.Result;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * OM-27: with a job allowlist, only the named jobs run. Every other job is refused before any
 * lease, plan or work, and a scoped job shares the ordinary job's lease key.
 */
class JobRunnerAllowlistTest {

  private final Clock clock = Clock.fixed(Instant.parse("2026-12-18T12:00:00Z"), ZoneOffset.UTC);

  private static ScheduledJob job(String name, String lockKey) {
    return new ScheduledJob() {
      @Override
      public String name() {
        return name;
      }

      @Override
      public String lockKey() {
        return lockKey;
      }

      @Override
      public Optional<JobWindow> plan(Optional<LocalDate> lastSucceeded) {
        return Optional.of(new JobWindow(LocalDate.of(2026, 12, 17), LocalDate.of(2026, 12, 17)));
      }

      @Override
      public JobOutcome execute(JobWindow window) {
        return new JobOutcome(1, 0, null);
      }
    };
  }

  @Test
  void aJobNotOnTheAllowlistIsRefusedBeforeAnyLeaseOrPlan() {
    JobRunRepository runs = mock(JobRunRepository.class);
    try (JobRunner runner =
        new JobRunner(runs, clock, Duration.ofMinutes(10), true, Set.of("paper-trading-test"))) {
      for (String other : new String[] {"eod-candles", "paper-trading", "backfill"}) {
        assertThat(runner.run(job(other, other), Trigger.SCHEDULE)).isEqualTo(Result.DISABLED);
      }
      verifyNoInteractions(runs);
    }
  }

  @Test
  void theAllowlistedJobRunsUnderItsOwnLeaseKey() {
    JobRunRepository runs = mock(JobRunRepository.class);
    when(runs.tryLock(
            anyString(),
            anyString(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()))
        .thenReturn(false);
    try (JobRunner runner =
        new JobRunner(runs, clock, Duration.ofMinutes(10), true, Set.of("paper-trading-test"))) {
      // The scoped job takes the ordinary job's lease key, so it excludes the ordinary run.
      runner.run(job("paper-trading-test", "paper-trading"), Trigger.SCHEDULE);
      verify(runs)
          .tryLock(
              org.mockito.ArgumentMatchers.eq("paper-trading"),
              anyString(),
              org.mockito.ArgumentMatchers.any(),
              org.mockito.ArgumentMatchers.any());
      verify(runs, never())
          .tryLock(
              org.mockito.ArgumentMatchers.eq("paper-trading-test"),
              anyString(),
              org.mockito.ArgumentMatchers.any(),
              org.mockito.ArgumentMatchers.any());
    }
  }

  @Test
  void anEmptyAllowlistKeepsTheOldBehaviour() {
    JobRunRepository runs = mock(JobRunRepository.class);
    try (JobRunner runner = new JobRunner(runs, clock, Duration.ofMinutes(10), true)) {
      // No allowlist: the job is not refused by the allowlist (it reaches the lease).
      runner.run(job("eod-candles", "eod-candles"), Trigger.SCHEDULE);
      verify(runs)
          .tryLock(
              org.mockito.ArgumentMatchers.eq("eod-candles"),
              anyString(),
              org.mockito.ArgumentMatchers.any(),
              org.mockito.ArgumentMatchers.any());
    }
  }

  @Test
  void aRefusalIsReturnedBeforeAnyLeaseIsTaken() {
    JobRunRepository runs = mock(JobRunRepository.class);
    ScheduledJob refused =
        new ScheduledJob() {
          @Override
          public String name() {
            return "paper-trading-test";
          }

          @Override
          public Optional<JobWindow> plan(Optional<LocalDate> lastSucceeded) {
            throw new AssertionError("no plan once refused");
          }

          @Override
          public JobOutcome execute(JobWindow window) {
            throw new AssertionError("no work once refused");
          }

          @Override
          public Optional<String> refusal(Instant now) {
            return Optional.of("window ended");
          }
        };
    try (JobRunner runner =
        new JobRunner(runs, clock, Duration.ofMinutes(10), true, Set.of("paper-trading-test"))) {
      assertThat(runner.run(refused, Trigger.SCHEDULE)).isEqualTo(Result.DISABLED);
      verifyNoInteractions(runs);
    }
  }
}
