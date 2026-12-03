package com.auratrade.shadow;

import com.auratrade.backtest.GateRunService;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.strategy.StrategyRegistry;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
class ShadowConfig {

  @Bean
  ShadowRepository shadowRepository(JdbcClient jdbc) {
    return new ShadowRepository(jdbc);
  }

  @Bean
  ShadowAccountService shadowAccountService(
      ShadowRepository repo,
      GateRunService gate,
      StrategyRegistry registry,
      TradingCalendar calendar,
      PlatformTransactionManager transactions,
      Clock clock) {
    return new ShadowAccountService(
        repo, gate, registry, calendar, new TransactionTemplate(transactions), clock);
  }

  @Bean
  ShadowPaperJob shadowPaperJob(ShadowAccountService shadows, JobRunRepository runs) {
    return new ShadowPaperJob(shadows, runs);
  }

  /**
   * 20:30 IST, after the paper job's first run, then hourly until 23:30 so a late EOD run is still
   * replayed that evening. Each replay scans the whole share universe, so it takes minutes.
   */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnProperty(name = "auratrade.jobs.enabled", havingValue = "true")
  static class Trigger_ {
    private final JobRunner runner;
    private final ShadowPaperJob job;

    Trigger_(JobRunner runner, ShadowPaperJob job) {
      this.runner = runner;
      this.job = job;
    }

    @Scheduled(cron = "${auratrade.jobs.shadow-paper.cron:0 30 20-23 * * *}", zone = "Asia/Kolkata")
    void shadowPaper() {
      runner.run(job, Trigger.SCHEDULE);
    }
  }
}
