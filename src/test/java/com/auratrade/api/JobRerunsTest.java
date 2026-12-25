package com.auratrade.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.auratrade.marketdata.BackfillCoverage;
import com.auratrade.marketdata.BackfillService;
import com.auratrade.marketdata.Interval;
import com.auratrade.paperbroker.PaperScopeGuard;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.jobs.ScheduledJob;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class JobRerunsTest {

  private static final LocalDate FROM = LocalDate.parse("2026-11-30");
  private static final LocalDate TO = LocalDate.parse("2026-12-01");

  private final JobRunner runner = mock(JobRunner.class);
  private final JobRunRepository runs = mock(JobRunRepository.class);
  private final BackfillService backfills = mock(BackfillService.class);
  private final BackfillCoverage coverage = mock(BackfillCoverage.class);
  private final AuditLog audit = mock(AuditLog.class);
  private JobReruns reruns;

  @BeforeEach
  void setUp() {
    when(runner.executionEnabled()).thenReturn(true);
    List<ScheduledJob> jobs =
        Stream.of(
                "eod-candles",
                "backfill",
                "regime-snapshot",
                "eod-strategy-runs",
                "discovery-ranking",
                "paper-trading",
                "shadow-paper",
                "watchlist-auto",
                "price-adjustments")
            .map(JobRerunsTest::job)
            .toList();
    reruns =
        new JobReruns(
            jobs,
            runner,
            runs,
            backfills,
            coverage,
            mock(PaperScopeGuard.class),
            audit,
            Clock.fixed(Instant.parse("2026-12-03T14:00:00Z"), ZoneOffset.UTC));
  }

  private static ScheduledJob job(String name) {
    ScheduledJob j = mock(ScheduledJob.class);
    when(j.name()).thenReturn(name);
    when(j.lockKey()).thenReturn(name);
    return j;
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "eod-strategy-runs",
        "discovery-ranking",
        "paper-trading",
        "shadow-paper",
        "watchlist-auto",
        "price-adjustments",
        "nope"
      })
  void workThatDecidesSomethingIsNeverRepeatedForAPastDate(String job) {
    assertThatThrownBy(() -> reruns.start(job, FROM, TO, "owner"))
        .isInstanceOf(IllegalArgumentException.class);
    verify(runner, never()).run(any(), any());
    verifyNoInteractions(backfills, coverage, audit);
  }

  @Test
  void aPeriodMustBePastInOrderAndShort() {
    var today = LocalDate.parse("2026-12-03");
    assertThatThrownBy(() -> reruns.start("backfill", TO, FROM, "o")).hasMessageContaining("ends");
    assertThatThrownBy(() -> reruns.start("backfill", FROM, today, "o"))
        .hasMessageContaining("before today");
    assertThatThrownBy(() -> reruns.start("backfill", TO.minusDays(31), TO, "o"))
        .hasMessageContaining("31 days");
    verifyNoInteractions(backfills, audit);
  }

  @Test
  void oneMinuteLoadingIsQueuedAndAuditedUnlessOneIsOpen() {
    var status = mock(BackfillService.Status.class);
    when(status.interval()).thenReturn(Interval.MINUTE_1);
    when(status.status()).thenReturn("PENDING");
    when(status.pending()).thenReturn(3L);
    when(backfills.recent(anyInt())).thenReturn(List.of());
    when(backfills.createIntraday(Interval.MINUTE_1, FROM, TO, List.of("EQ")))
        .thenReturn(List.of(status));
    assertThat(reruns.start("backfill", FROM, TO, "owner")).contains("3 shares");
    verify(audit)
        .record(eq("owner"), eq("JOB_RERUN_REQUESTED"), eq("JOB"), eq("backfill"), any(), any());

    when(backfills.recent(anyInt())).thenReturn(List.of(status));
    assertThatThrownBy(() -> reruns.start("backfill", FROM, TO, "owner"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("still waiting or running");
  }

  @Test
  void theRegimeJobRepeatsOnlyDatesItHasReached() {
    when(runs.lastCompletedWindowEnd("regime-snapshot")).thenReturn(Optional.of(FROM));
    assertThatThrownBy(() -> reruns.start("regime-snapshot", FROM, TO, "owner"))
        .hasMessageContaining("only reached 2026-11-30");

    when(runs.lastCompletedWindowEnd("regime-snapshot")).thenReturn(Optional.of(TO));
    reruns.start("regime-snapshot", FROM, TO, "owner");
    var started = ArgumentCaptor.forClass(ScheduledJob.class);
    verify(runner, timeout(5000)).run(started.capture(), eq(Trigger.MANUAL));
    assertThat(started.getValue().name()).isEqualTo("regime-snapshot");
    assertThat(started.getValue().plan(Optional.empty()))
        .contains(new ScheduledJob.JobWindow(FROM, TO));
  }
}
