package com.auratrade.paperbroker;

import com.auratrade.backtest.CostModel;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.StartupCatchUpCompleted;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.autonomy.AutonomySwitches;
import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.notifications.Notifications;
import com.auratrade.screener.ScreenerService;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
class PaperTradingConfig {

  @Bean
  PaperRepository paperRepository(JdbcClient jdbc) {
    return new PaperRepository(jdbc);
  }

  /** Who may act on which account (ADR 0079). */
  @Bean
  AccountAccess accountAccess(JdbcClient jdbc) {
    return new AccountAccess(jdbc);
  }

  /** Clone with changes (ADR 0079 slice 6). */
  @Bean
  AccountCloning accountCloning(
      PaperRepository repo, PaperTradingService paper, AuditLog audit, JdbcClient jdbc) {
    return new AccountCloning(repo, paper, audit, jdbc);
  }

  /** Versioned trading settings (ADR 0079 slice 5). */
  @Bean
  AccountSettingsService accountSettingsService(
      PaperRepository repo,
      ScreenerService screener,
      TradingCalendar calendar,
      AuditLog audit,
      PlatformTransactionManager transactions,
      Clock clock) {
    return new AccountSettingsService(
        repo, screener, calendar, audit, new TransactionTemplate(transactions), clock);
  }

  /** Pause, resume and close (ADR 0079 slice 4). */
  @Bean
  AccountLifecycle accountLifecycle(
      PaperRepository repo,
      AccountAccess access,
      AutonomySwitches switches,
      Notifications notifications,
      AuditLog audit,
      PlatformTransactionManager transactions,
      Clock clock) {
    return new AccountLifecycle(
        repo, access, switches, notifications, audit, new TransactionTemplate(transactions), clock);
  }

  @Bean
  AutonomyReactions autonomyReactions(
      JdbcClient jdbc, Notifications notifications, AuditLog audit) {
    return new AutonomyReactions(jdbc, notifications, audit);
  }

  /** Costs: Zerodha's published equity-delivery charges (see CostModel). */
  @Bean
  PaperTradingService paperTradingService(
      PaperRepository repo,
      CandleSeriesReader reader,
      MarketDataProvider candleProvider,
      ScreenerService screener,
      TradingCalendar calendar,
      PlatformTransactionManager transactions,
      JdbcClient jdbc,
      Clock clock,
      AuditLog audit) {
    return new PaperTradingService(
        repo,
        reader,
        candleProvider,
        screener,
        calendar,
        new TransactionTemplate(transactions),
        jdbc,
        clock,
        CostModel.zerodhaDelivery(),
        audit);
  }

  /** Performance against Nifty 50 and go-live progress (B-046). */
  @Bean
  PaperPerformanceService paperPerformanceService(
      PaperRepository repo,
      CandleSeriesReader reader,
      MarketDataProvider candleProvider,
      ScreenerService screener,
      Clock clock) {
    return new PaperPerformanceService(repo, reader, candleProvider, screener, clock);
  }

  /** The morning decision brief (B-045, B-052), with the same costs as the fills. */
  @Bean
  DecisionBriefService decisionBriefService(
      PaperRepository repo, CandleSeriesReader reader, MarketDataProvider candleProvider) {
    return new DecisionBriefService(repo, reader, candleProvider, CostModel.zerodhaDelivery());
  }

  @Bean
  PaperTradingJob paperTradingJob(
      PaperTradingService paper,
      TradingCalendar calendar,
      com.auratrade.platform.jobs.JobRunRepository runs,
      com.auratrade.platform.autonomy.AutonomySwitches autonomy) {
    return new PaperTradingJob(paper, calendar, runs, autonomy);
  }

  /**
   * Triggers, only when jobs are enabled. First at 20:15 IST (after EOD candles at 19:30 and price
   * adjustments at 20:00), then every 30 minutes until 23:45, so an EOD run that finished late is
   * still processed the same evening; once a session is done these runs find nothing due. After
   * startup it runs once the market-data catch-up has finished, so a restart heals missed sessions.
   */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnProperty(name = "auratrade.jobs.enabled", havingValue = "true")
  static class Trigger_ {
    private final JobRunner runner;
    private final PaperTradingJob job;

    Trigger_(JobRunner runner, PaperTradingJob job) {
      this.runner = runner;
      this.job = job;
    }

    @Scheduled(cron = PaperTradingJob.CRON, zone = "Asia/Kolkata")
    void paperTrading() {
      runner.run(job, Trigger.SCHEDULE);
    }

    @EventListener
    void afterStartupCatchUp(StartupCatchUpCompleted ignored) {
      runner.run(job, Trigger.STARTUP);
    }
  }
}
