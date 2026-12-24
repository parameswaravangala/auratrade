package com.auratrade.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.auratrade.marketdata.BackfillService;
import com.auratrade.operations.JobsDashboardService;
import com.auratrade.platform.jobs.ExecutionJobService;
import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.jobs.ScheduledJob;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class JobsDashboardControllerMvcTest {

  private JobRunner runner;
  private BackfillService backfills;
  private ExecutionJobService executions;
  private MockMvc mvc;

  static final ScheduledJob JOB =
      new ScheduledJob() {
        @Override
        public String name() {
          return "eod-candles";
        }

        @Override
        public Optional<JobWindow> plan(Optional<LocalDate> last) {
          return Optional.empty();
        }

        @Override
        public JobOutcome execute(JobWindow window) {
          return new JobOutcome(0, 0, null);
        }
      };

  @BeforeEach
  void setUp() {
    runner = mock(JobRunner.class);
    when(runner.executionEnabled()).thenReturn(true);
    backfills = mock(BackfillService.class);
    executions = mock(ExecutionJobService.class);
    mvc =
        MockMvcBuilders.standaloneSetup(
                new JobsDashboardController(
                    mock(JobsDashboardService.class),
                    runner,
                    List.of(JOB),
                    backfills,
                    executions,
                    mock(com.auratrade.platform.audit.AuditLog.class),
                    mock(JobReruns.class)))
            .build();
  }

  @Test
  void runNowStartsInTheBackgroundAndAnswersAtOnce() throws Exception {
    mvc.perform(post("/api/v1/jobs/eod-candles/run"))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.result").value("STARTED"));
    verify(runner, timeout(5000)).run(eq(JOB), eq(Trigger.MANUAL));
  }

  @Test
  void runNowRefusesAJobAlreadyRunningHere() throws Exception {
    when(runner.isRunningHere("eod-candles")).thenReturn(true);
    mvc.perform(post("/api/v1/jobs/eod-candles/run")).andExpect(status().isConflict());
    verify(runner, never()).run(any(), any());
  }

  @Test
  void runNowRefusesWhenJobExecutionIsDisabledAndStartsNothing() throws Exception {
    when(runner.executionEnabled()).thenReturn(false);
    mvc.perform(post("/api/v1/jobs/eod-candles/run"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.detail").isString());
    verify(runner, never()).run(any(), any());
    verify(runner, never()).isRunningHere(any());
  }

  @Test
  void theDisabledRefusalComesBeforeTheJobLookup() throws Exception {
    when(runner.executionEnabled()).thenReturn(false);
    mvc.perform(post("/api/v1/jobs/nope/run")).andExpect(status().isConflict());
  }

  @Test
  void anUnknownJobIsABadRequest() throws Exception {
    mvc.perform(post("/api/v1/jobs/nope/run")).andExpect(status().isBadRequest());
  }

  @Test
  void cancelsAnOpenBackfillAndRefusesAClosedOne() throws Exception {
    mvc.perform(post("/api/v1/jobs/backfills/7/cancel")).andExpect(status().isNoContent());
    verify(backfills).cancel(7);

    doThrow(new IllegalArgumentException("backfill #8 is not open")).when(backfills).cancel(8);
    mvc.perform(post("/api/v1/jobs/backfills/8/cancel")).andExpect(status().isBadRequest());
  }

  @Test
  void requestsCancellationOfAnExecutionJob() throws Exception {
    UUID id = UUID.randomUUID();
    when(executions.cancel(id)).thenReturn(true);
    mvc.perform(post("/api/v1/jobs/executions/" + id + "/cancel"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.requested").value(true));
  }
}
