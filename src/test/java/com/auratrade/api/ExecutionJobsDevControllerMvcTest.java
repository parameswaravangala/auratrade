package com.auratrade.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.same;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.auratrade.backtest.GateRunService;
import com.auratrade.backtest.PortfolioSimulationService;
import com.auratrade.platform.jobs.ExecutionJobService;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ExecutionJobsDevControllerMvcTest {

  private ExecutionJobService jobs;
  private PortfolioSimulationService portfolio;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    jobs = mock(ExecutionJobService.class);
    portfolio = mock(PortfolioSimulationService.class);
    mvc =
        MockMvcBuilders.standaloneSetup(
                new ExecutionJobsDevController(jobs, mock(GateRunService.class), portfolio))
            .build();
  }

  @Test
  void acceptsPortfolioBacktestAsBackgroundJobAndKeepsItsSimulationSettings() throws Exception {
    mvc.perform(
            post("/dev/backtest/portfolio/jobs")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {
                      "screen": "relative-strength-leaders",
                      "from": "2021-01-01",
                      "to": "2026-11-27",
                      "initialCapital": 1000000,
                      "maxPositions": 3,
                      "riskPct": 0.5,
                      "maxPositionPct": 20,
                      "atrMultiple": 2,
                      "maxHold": 15,
                      "slippageBps": 5,
                      "costs": true,
                      "regime": false
                    }
                    """))
        .andExpect(status().isAccepted());

    ArgumentCaptor<ExecutionJobService.Task> task =
        ArgumentCaptor.forClass(ExecutionJobService.Task.class);
    verify(jobs)
        .submit(
            eq("PORTFOLIO_BACKTEST"),
            eq("Portfolio backtest · relative-strength-leaders"),
            anyList(),
            task.capture());

    ExecutionJobService.Reporter reporter = mock(ExecutionJobService.Reporter.class);
    task.getValue().run(reporter);

    ArgumentCaptor<PortfolioSimulationService.Request> request =
        ArgumentCaptor.forClass(PortfolioSimulationService.Request.class);
    verify(portfolio).run(request.capture(), same(reporter));
    assertThat(request.getValue().screen()).isEqualTo("relative-strength-leaders");
    assertThat(request.getValue().initialCapital()).isEqualByComparingTo(new BigDecimal("1000000"));
    assertThat(request.getValue().maxPositions()).isEqualTo(3);
    assertThat(request.getValue().riskPerTradePct()).isEqualByComparingTo(new BigDecimal("0.5"));
    assertThat(request.getValue().maxPositionPct()).isEqualByComparingTo(new BigDecimal("20"));
    assertThat(request.getValue().atrMultiple()).isEqualByComparingTo(new BigDecimal("2"));
    assertThat(request.getValue().maxHoldSessions()).isEqualTo(15);
    assertThat(request.getValue().slippageBps()).isEqualTo(5);
    assertThat(request.getValue().costs()).isTrue();
    assertThat(request.getValue().regimeFilter()).isFalse();
    assertThat(request.getValue().from()).isEqualTo(LocalDate.of(2021, 1, 1));
    assertThat(request.getValue().to()).isEqualTo(LocalDate.of(2026, 11, 27));
  }
}
