package com.auratrade.operations;

import com.auratrade.llmgateway.LlmGateway;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.marketdata.UpstoxMarketDataFeedClient;
import com.auratrade.platform.jobs.ExecutionJobService;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.jobs.ScheduledJob;
import com.auratrade.regime.RegimeSnapshotService;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Jobs dashboard (ADR 0080), Operations Center and its copilot (ADR 0082) wiring. */
@Configuration(proxyBeanMethods = false)
class OperationsConfig {

  /** The backfill job reports its progress as the backfill queue's. */
  static final String BACKFILL_JOB = "backfill";

  @Bean
  JobsDashboardService jobsDashboardService(
      JdbcClient jdbc,
      List<ScheduledJob> jobs,
      JobRunner runner,
      ExecutionJobService executions,
      Environment environment,
      Clock clock) {
    return new JobsDashboardService(
        new JobsDashboardRepository(jdbc),
        jobs,
        runner,
        executions,
        environment,
        clock,
        BACKFILL_JOB);
  }

  @Bean(destroyMethod = "close")
  ResourceSampler resourceSampler(MeterRegistry registry) {
    return new ResourceSampler(registry, true);
  }

  @Bean
  OperationsService operationsService(
      JobsDashboardService jobsDashboardService,
      JdbcClient jdbc,
      TradingCalendar calendar,
      RegimeSnapshotService regimes,
      UpstoxMarketDataFeedClient liveFeed,
      ResourceSampler sampler,
      Environment environment,
      Clock clock) {
    return new OperationsService(
        jobsDashboardService,
        new JobsDashboardRepository(jdbc),
        jdbc,
        calendar,
        regimes,
        liveFeed,
        sampler,
        environment.getProperty("spring.ai.ollama.base-url", "http://localhost:11434"),
        clock,
        BACKFILL_JOB);
  }

  @Bean
  OpsCopilot opsCopilot(
      LlmGateway gateway,
      OperationsService operationsService,
      JobsDashboardService jobsDashboardService,
      Clock clock) {
    return new OpsCopilot(gateway, operationsService, jobsDashboardService, clock);
  }
}
