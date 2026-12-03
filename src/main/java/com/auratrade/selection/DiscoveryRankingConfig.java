package com.auratrade.selection;

import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import com.auratrade.platform.jobs.JobRunner;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Stored discovery ranking (ADR 0071): repository, service, and the job with its triggers. */
@Configuration(proxyBeanMethods = false)
class DiscoveryRankingConfig {

  @Bean
  DiscoveryRankingRepository discoveryRankingRepository(
      JdbcClient jdbc, NamedParameterJdbcTemplate batch) {
    return new DiscoveryRankingRepository(jdbc, batch);
  }

  @Bean
  DiscoveryRankingService discoveryRankingService(
      OpportunityDiscoveryService discovery,
      DiscoveryRankingRepository repository,
      TradingCalendar calendar,
      PlatformTransactionManager transactions,
      Clock clock) {
    return new DiscoveryRankingService(
        discovery, repository, calendar, new TransactionTemplate(transactions), clock);
  }

  /** Default catch-up of 2 sessions, so "yesterday" exists after the first run. */
  @Bean
  DiscoveryRankingJob discoveryRankingJob(
      DiscoveryRankingService rankings,
      TradingCalendar calendar,
      JobRunRepository runs,
      @Value("${auratrade.jobs.discovery-ranking.max-catch-up-sessions:2}") int maxCatchUp) {
    return new DiscoveryRankingJob(rankings, calendar, runs, maxCatchUp);
  }

  /** 20:10 IST and after startup. Exists only when jobs are enabled. */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnProperty(name = "auratrade.jobs.enabled", havingValue = "true")
  static class Triggers {
    private final JobRunner runner;
    private final DiscoveryRankingJob job;

    Triggers(JobRunner runner, DiscoveryRankingJob job) {
      this.runner = runner;
      this.job = job;
    }

    /** After price adjustments (20:00) and before paper trading (20:15). */
    @Scheduled(
        cron = "${auratrade.jobs.discovery-ranking.cron:0 10 20 * * *}",
        zone = "Asia/Kolkata")
    void discoveryRanking() {
      runner.run(job, Trigger.SCHEDULE);
    }

    /**
     * Ranks what is owed from sessions the EOD job had already completed. A session the startup EOD
     * catch-up completes is ranked at the next 20:10 run (or by hand).
     */
    @EventListener(ApplicationReadyEvent.class)
    void catchUpAfterStartup() {
      Thread.ofVirtual()
          .name("discovery-ranking-startup")
          .start(() -> runner.run(job, Trigger.STARTUP));
    }
  }
}
