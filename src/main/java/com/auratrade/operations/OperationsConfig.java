package com.auratrade.operations;

import com.auratrade.platform.jobs.ExecutionJobService;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.jobs.ScheduledJob;
import java.time.Clock;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Jobs dashboard wiring (ADR 0080). */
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
}
