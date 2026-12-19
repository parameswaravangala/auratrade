package com.auratrade.watchlist;

import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.LiveQuoteCache;
import com.auratrade.marketdata.StartupCatchUpCompleted;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.paperbroker.PaperRepository;
import com.auratrade.paperbroker.PaperTestMarkers;
import com.auratrade.platform.autonomy.AutonomySwitches;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.screener.ScreenerService;
import com.auratrade.selection.DiscoveryRankingRepository;
import com.auratrade.selection.DiscoveryRankingService;
import com.auratrade.selection.OpportunityDiscoveryService;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
class WatchlistConfig {

  @Bean
  WatchlistRepository watchlistRepository(JdbcClient jdbc) {
    return new WatchlistRepository(jdbc);
  }

  @Bean
  WatchlistService watchlistService(
      WatchlistRepository repo,
      PaperRepository accounts,
      CandleSeriesReader reader,
      ScreenerService screener,
      OpportunityDiscoveryService discovery,
      DiscoveryRankingService rankings,
      LiveQuoteCache quotes,
      Clock clock,
      PaperTestMarkers markers) {
    return new WatchlistService(
        repo, accounts, reader, screener, discovery, rankings, quotes, clock, markers);
  }

  @Bean
  WatchlistAutoUpdate watchlistAutoUpdate(
      WatchlistService watchlists,
      WatchlistRepository repo,
      PaperRepository accounts,
      AutonomySwitches autonomy,
      DiscoveryRankingRepository rankings,
      OpportunityDiscoveryService discovery,
      TradingCalendar calendar,
      Clock clock) {
    return new WatchlistAutoUpdate(
        watchlists, repo, accounts, autonomy, rankings, discovery, calendar, clock);
  }

  @Bean
  WatchlistAutoUpdateJob watchlistAutoUpdateJob(
      WatchlistAutoUpdate updates,
      TradingCalendar calendar,
      JobRunRepository runs,
      com.auratrade.paperbroker.PaperScopeGuard scopeGuard) {
    return new WatchlistAutoUpdateJob(updates, calendar, runs, scopeGuard);
  }

  /**
   * Triggers, only when jobs are enabled: at 20:20 IST (after the discovery ranking at 20:10), then
   * every 30 minutes until 23:50 so a late ranking is still picked up; and after startup.
   */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnProperty(name = "auratrade.jobs.enabled", havingValue = "true")
  static class Trigger_ {
    private final JobRunner runner;
    private final WatchlistAutoUpdateJob job;

    Trigger_(JobRunner runner, WatchlistAutoUpdateJob job) {
      this.runner = runner;
      this.job = job;
    }

    @Scheduled(cron = WatchlistAutoUpdateJob.CRON, zone = "Asia/Kolkata")
    void update() {
      runner.run(job, Trigger.SCHEDULE);
    }

    @EventListener
    void afterStartupCatchUp(StartupCatchUpCompleted ignored) {
      runner.run(job, Trigger.STARTUP);
    }
  }
}
