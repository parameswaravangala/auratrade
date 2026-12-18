package com.auratrade.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.jobs.ScheduledJob;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class JobsDevControllerMvcTest {

  private JobRunner runner;
  private ScheduledJob job;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    runner = mock(JobRunner.class);
    job =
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
    mvc = MockMvcBuilders.standaloneSetup(new JobsDevController(runner, List.of(job))).build();
  }

  @Test
  void disabledExecutionRefusesWithConflictAndRunsNothing() throws Exception {
    when(runner.executionEnabled()).thenReturn(false);
    mvc.perform(post("/dev/jobs/eod-candles/run"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.detail").isString());
    verify(runner, never()).run(any(), any());
  }

  @Test
  void enabledExecutionRunsTheJobByHand() throws Exception {
    when(runner.executionEnabled()).thenReturn(true);
    when(runner.run(any(), any())).thenReturn(JobRunner.Result.NOTHING_DUE);
    mvc.perform(post("/dev/jobs/eod-candles/run"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.result").value("NOTHING_DUE"));
    verify(runner).run(job, Trigger.MANUAL);
  }
}
