package com.auratrade.intelligence;

import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.StartupCatchUpCompleted;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.strategy.StrategyRegistry;
import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods = false)
class IntelligenceConfig {

  @Bean
  StrategyUniverseRepository strategyUniverseRepository(JdbcClient jdbc) {
    return new StrategyUniverseRepository(jdbc);
  }

  @Bean
  StrategyRunRepository strategyRunRepository(JdbcClient jdbc, NamedParameterJdbcTemplate batch) {
    return new StrategyRunRepository(jdbc, batch);
  }

  @Bean
  StrategyRunService strategyRunService(
      StrategyRegistry registry,
      CandleSeriesReader candles,
      MarketDataProvider provider,
      StrategyUniverseRepository universes,
      StrategyRunRepository runs,
      JdbcClient jdbc,
      TradingCalendar calendar,
      JobRunRepository jobRuns,
      JobRunner jobRunner,
      PlatformTransactionManager transactions,
      ObjectMapper json,
      Clock clock,
      @Value("${auratrade.jobs.eod-candles.series:EQ}") List<String> series,
      @Value("${auratrade.selection.benchmark:NIFTY}") String benchmark,
      @Value("${auratrade.app.version:dev}") String appVersion) {
    TransactionTemplate snapshot = new TransactionTemplate(transactions);
    snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    snapshot.setReadOnly(false);
    return new StrategyRunService(
        registry,
        candles,
        provider,
        universes,
        runs,
        jdbc,
        calendar,
        jobRuns,
        jobRunner,
        snapshot,
        json,
        clock,
        series,
        benchmark,
        appVersion);
  }

  @Bean
  StoredStrategyRunJob storedStrategyRunJob(
      StrategyRunService service, JobRunRepository runs, TradingCalendar calendar) {
    return new StoredStrategyRunJob(service, runs, calendar);
  }

  @Configuration(proxyBeanMethods = false)
  @EnableScheduling
  @ConditionalOnProperty(name = "auratrade.jobs.enabled", havingValue = "true")
  static class Triggers {
    private static final Logger log = LoggerFactory.getLogger(Triggers.class);
    private final JobRunner runner;
    private final StoredStrategyRunJob job;

    Triggers(JobRunner runner, StoredStrategyRunJob job) {
      this.runner = runner;
      this.job = job;
    }

    @Scheduled(cron = StoredStrategyRunJob.CRON, zone = "Asia/Kolkata")
    void scheduled() {
      runner.run(job, Trigger.SCHEDULE);
    }

    @EventListener(StartupCatchUpCompleted.class)
    void afterStartupCatchUp() {
      Thread.ofVirtual()
          .name("strategy-run-startup-catch-up")
          .start(() -> {
            log.info("Startup catch-up: checking whether stored strategy runs are due");
            runner.run(job, Trigger.STARTUP);
          });
    }
  }
}
