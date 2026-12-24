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
import com.auratrade.selection.DiscoveryRankingRepository;
import com.auratrade.selection.OpportunityDiscoveryService;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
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
  PaperRepository paperRepository(JdbcClient jdbc, PaperTestScope scope) {
    return new PaperRepository(jdbc, scope);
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

  /** Owner-only portfolio reset with an archived record (ADR 0085). */
  @Bean
  AccountReset accountReset(
      JdbcClient jdbc,
      PaperRepository repo,
      com.auratrade.platform.jobs.JobRunRepository locks,
      TradingCalendar calendar,
      AccountAccess access,
      com.auratrade.platform.notifications.Notifications notifications,
      AuditLog audit,
      PlatformTransactionManager transactions,
      Clock clock) {
    return new AccountReset(
        jdbc,
        repo,
        locks,
        calendar,
        access,
        notifications,
        audit,
        new TransactionTemplate(transactions),
        clock);
  }

  /** Transaction reset as an owner operation with backup, hold and resume (ADR 0090). */
  @Bean
  PortfolioResets portfolioResets(
      JdbcClient jdbc,
      PaperRepository repo,
      AccountReset resets,
      com.auratrade.platform.jobs.JobRunRepository locks,
      TradingCalendar calendar,
      AutonomySwitches autonomy,
      PaperScopeGuard scopeGuard,
      AuditLog audit,
      PlatformTransactionManager transactions,
      Clock clock,
      @Value("${auratrade.paper.reset.backup-dir:./backups/paper-reset}") String backupDir,
      @Value("${auratrade.paper.reset.drain-timeout:10m}") java.time.Duration drainTimeout) {
    return new PortfolioResets(
        jdbc,
        repo,
        resets,
        locks,
        calendar,
        autonomy,
        scopeGuard,
        audit,
        new TransactionTemplate(transactions),
        clock,
        java.nio.file.Path.of(backupDir),
        drainTimeout,
        Thread::startVirtualThread);
  }

  /** Versioned trading settings (ADR 0079 slice 5). */
  @Bean
  AccountSettingsService accountSettingsService(
      PaperTestMarkers markers,
      PaperRepository repo,
      ScreenerService screener,
      TradingCalendar calendar,
      AuditLog audit,
      PlatformTransactionManager transactions,
      Clock clock) {
    return new AccountSettingsService(
        repo, screener, calendar, audit, new TransactionTemplate(transactions), clock, markers);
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
      Clock clock,
      PaperTestMarkers markers) {
    return new AccountLifecycle(
        repo,
        access,
        switches,
        notifications,
        audit,
        new TransactionTemplate(transactions),
        clock,
        markers);
  }

  @Bean
  StopAlerts stopAlerts(
      JdbcClient jdbc,
      PaperRepository repo,
      com.auratrade.marketdata.LiveQuoteCache quotes,
      CandleSeriesReader reader,
      MarketDataProvider candleProvider,
      TradingCalendar calendar,
      Notifications notifications,
      PlatformTransactionManager transactions,
      Clock clock) {
    return new StopAlerts(
        jdbc,
        repo,
        quotes,
        reader,
        candleProvider,
        calendar,
        notifications,
        new TransactionTemplate(transactions),
        clock);
  }

  /** What news, price and limits suggest for the shares an account holds (ADR 0090). */
  @Bean
  HoldingSuggestionService holdingSuggestionService(
      JdbcClient jdbc,
      PaperRepository repo,
      PaperLiveValuationService valuations,
      PaperTradingService trading,
      com.auratrade.marketdata.LiveQuoteCache quotes,
      CandleSeriesReader reader,
      MarketDataProvider candleProvider,
      TradingCalendar calendar,
      Notifications notifications,
      PlatformTransactionManager transactions,
      Clock clock) {
    return new HoldingSuggestionService(
        jdbc,
        repo,
        valuations,
        trading,
        quotes,
        reader,
        candleProvider,
        calendar,
        CostModel.zerodhaDelivery(),
        notifications,
        new TransactionTemplate(transactions),
        clock);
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
      AuditLog audit,
      DiscoveryRankingRepository rankings,
      PaperScopeGuard scopeGuard) {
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
        audit,
        radarEntries(rankings, candleProvider.name()),
        scopeGuard);
  }

  /**
   * OM-27: a read-only signal reference; built without the paper repository, so it cannot write.
   */
  @Bean
  SignalReference signalReference(
      ScreenerService screener,
      DiscoveryRankingRepository rankings,
      TradingCalendar calendar,
      MarketDataProvider candleProvider) {
    return new SignalReference(screener, rankings, calendar, candleProvider.name());
  }

  /** The stored discovery ranking (ADR 0071) as an entry source: only the session asked for. */
  static RadarEntries radarEntries(DiscoveryRankingRepository rankings, String source) {
    return (d, limit) -> {
      var run = rankings.run(d, source);
      if (run.isEmpty()) {
        return java.util.Optional.empty();
      }
      var qualified =
          rankings.qualified(d, source, OpportunityDiscoveryService.DEFAULT_MIN_SCORE, limit);
      var out = new java.util.ArrayList<RadarEntries.Candidate>();
      for (int i = 0; i < qualified.size(); i++) {
        var r = qualified.get(i);
        out.add(
            new RadarEntries.Candidate(
                r.instrumentId(), r.symbol(), i + 1, r.discoveryScore(), r.strategyPatterns()));
      }
      int totalQualified =
          rankings.countQualified(d, source, OpportunityDiscoveryService.DEFAULT_MIN_SCORE);
      return java.util.Optional.of(
          new RadarEntries.Ranking(
              run.get().evaluated(),
              totalQualified,
              run.get().skipped(),
              java.util.List.copyOf(out)));
    };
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

  /**
   * The opt-in paper-test scope (OM-27). Off unless enabled; an enabled but incomplete scope fails
   * startup rather than widening the job.
   */
  @Bean
  PaperTestScope paperTestScope(
      @Value("${auratrade.paper-test.enabled:false}") boolean enabled,
      @Value("${auratrade.paper-test.account-id:0}") long accountId,
      @Value("${auratrade.paper-test.from:}") String from,
      @Value("${auratrade.paper-test.to:}") String to,
      @Value("${auratrade.paper-test.starts-at:}") String startsAt,
      @Value("${auratrade.paper-test.ends-at:}") String endsAt) {
    return PaperTestScope.of(enabled, accountId, from, to, startsAt, endsAt);
  }

  /** The date-only form (whole IST days), as in the configuration tests. Not a bean. */
  PaperTestScope paperTestScope(boolean enabled, long accountId, String from, String to) {
    return PaperTestScope.of(enabled, accountId, from, to);
  }

  /** Refuses paper changes the scope does not allow (OM-27); a no-op while the scope is off. */
  @Bean
  PaperScopeGuard paperScopeGuard(PaperTestScope scope) {
    return new PaperScopeGuard(scope);
  }

  /**
   * Grants, revocations and the in-lock scope re-check for settings, status and watchlist (OM-27).
   */
  @Bean
  PaperTestMarkers paperTestMarkers(
      PaperRepository repo,
      PaperScopeGuard scopeGuard,
      PlatformTransactionManager transactions,
      AuditLog audit,
      Clock clock) {
    return new PaperTestMarkers(
        repo, scopeGuard, new TransactionTemplate(transactions), audit, clock);
  }

  @Bean
  PaperTradingJob paperTradingJob(
      PaperTradingService paper,
      TradingCalendar calendar,
      com.auratrade.platform.jobs.JobRunRepository runs,
      com.auratrade.platform.autonomy.AutonomySwitches autonomy,
      PaperTestScope scope) {
    return new PaperTradingJob(paper, calendar, runs, autonomy, scope);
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

    /**
     * A last run before the 09:15 decision deadline, so a session whose Radar ranking was stored
     * late (after 23:45) is still proposed, and approved for an autonomous account, in time.
     */
    @Scheduled(cron = PaperTradingJob.MORNING_CRON, zone = "Asia/Kolkata")
    void paperTradingMorning() {
      runner.run(job, Trigger.SCHEDULE);
    }

    @EventListener
    void afterStartupCatchUp(StartupCatchUpCompleted ignored) {
      runner.run(job, Trigger.STARTUP);
    }
  }
}
