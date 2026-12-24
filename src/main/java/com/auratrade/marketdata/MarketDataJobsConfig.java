package com.auratrade.marketdata;

import com.auratrade.platform.jobs.JobRunRepository.Trigger;
import com.auratrade.platform.jobs.JobRunner;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Market data jobs (ADR 0017). The job beans always exist so they can be run by hand; schedules and
 * startup catch-up exist only with auratrade.jobs.enabled=true. Times are IST.
 */
@Configuration(proxyBeanMethods = false)
class MarketDataJobsConfig {

  @Bean
  InstrumentMasterJob instrumentMasterJob(
      InstrumentLoader loader, SymbolResolverService resolver, Clock clock) {
    return new InstrumentMasterJob(loader, resolver, clock);
  }

  /**
   * Defaults: today's candles are expected after 19:00 IST (not verified with Upstox; the run fails
   * and retries if most are missing), catch-up of at most 30 trading days, series EQ, all shares.
   */
  @Bean
  EodCandleJob eodCandleJob(
      CandleIngestionService ingestion,
      TradingCalendar calendar,
      Clock clock,
      @Value("${auratrade.jobs.eod-candles.cutoff:19:00}") LocalTime cutoff,
      @Value("${auratrade.jobs.eod-candles.max-catch-up-days:30}") int maxCatchUp,
      @Value("${auratrade.jobs.eod-candles.series:EQ}") List<String> series,
      @Value("${auratrade.jobs.eod-candles.max-instruments:0}") int maxInstruments,
      @Value("${auratrade.jobs.eod-candles.min-coverage:0.9}") double minCoverage,
      @Value("${auratrade.jobs.eod-candles.benchmarks:NIFTY}") List<String> benchmarks,
      @Value("${auratrade.jobs.eod-candles.correct-previous-session:true}") boolean correct,
      @Value("${auratrade.jobs.eod-candles.context-indices:}") List<String> contextIndices,
      @Value("${auratrade.jobs.eod-candles.context-history-from:2019-01-01}")
          LocalDate contextHistoryFrom,
      BackfillService backfills) {
    return new EodCandleJob(
        ingestion,
        calendar,
        clock,
        new EodCandleJob.Settings(
            cutoff,
            maxCatchUp,
            series,
            maxInstruments,
            minCoverage,
            benchmarks,
            contextIndices.stream().map(String::strip).filter(s -> !s.isEmpty()).toList(),
            contextHistoryFrom),
        correct ? backfillCorrections(backfills, series) : session -> "no correction (disabled)");
  }

  /**
   * Re-reads a session from history with a one-day backfill (ADR 0025), replacing the provisional
   * quote bars. Recent-session corrections can be queued ahead of older bulk backfills; duplicate
   * open corrections are refused and noted in the run detail.
   */
  static EodCandleJob.Corrections backfillCorrections(
      BackfillService backfills, List<String> series) {
    return session -> {
      try {
        return "correction backfill #"
            + backfills.createCorrection(session, series).id()
            + " for "
            + session;
      } catch (IllegalArgumentException e) {
        LoggerFactory.getLogger(EodCandleJob.class)
            .warn("No history correction for {}: {}", session, e.getMessage());
        return "no correction for " + session + ": " + e.getMessage();
      }
    };
  }

  @Bean
  BackfillRepository backfillRepository(
      org.springframework.jdbc.core.simple.JdbcClient jdbc,
      org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate batch) {
    return new BackfillRepository(jdbc, batch);
  }

  /** Coverage and owner-confirmed fills of missing candles (ADR 0090). */
  @Bean
  BackfillCoverage backfillCoverage(
      org.springframework.jdbc.core.simple.JdbcClient jdbc,
      BackfillRepository repository,
      BackfillService backfills,
      CandleIngestionService ingestion,
      TradingCalendar calendar,
      com.auratrade.platform.externalfetch.ExternalFetchGate gate,
      com.auratrade.platform.audit.AuditLog audit,
      Clock clock,
      @Value("${auratrade.jobs.enabled:false}") boolean jobsEnabled,
      @Value("${auratrade.marketdata.upstox.bulk-capacity-percent:50}") int bulkPercent,
      @Value("${auratrade.jobs.backfill.bulk-max-items:100}") int itemsPerRun) {
    return new BackfillCoverage(
        jdbc,
        repository,
        backfills,
        ingestion,
        calendar,
        gate,
        audit,
        clock,
        jobsEnabled,
        bulkPercent,
        itemsPerRun);
  }

  @Bean
  BackfillService backfillService(
      BackfillRepository repository,
      CandleIngestionService ingestion,
      TradingCalendar calendar,
      Clock clock,
      @Value("${auratrade.jobs.backfill.max-attempts:3}") int maxAttempts,
      @Value("${auratrade.jobs.backfill.bulk-max-items:100}") int maxBulkItems,
      @Value("${auratrade.jobs.backfill.batch-budget-seconds:300}") long budgetSeconds) {
    return new BackfillService(
        repository,
        ingestion,
        calendar,
        clock,
        maxAttempts,
        java.time.Duration.ofSeconds(budgetSeconds),
        maxBulkItems,
        System::nanoTime);
  }

  /**
   * Default requested batch: 800 items. Bulk work is subject to a separate cap and cooperative time
   * budget in BackfillService.
   */
  @Bean
  BackfillJob backfillJob(
      BackfillService backfills, @Value("${auratrade.jobs.backfill.batch-size:800}") int batch) {
    return new BackfillJob(backfills, batch);
  }

  @Bean
  HistoricalGapJob historicalGapJob(
      BackfillService backfills,
      Clock clock,
      @Value("${auratrade.jobs.historical-gap.from:2014-01-01}") LocalDate from,
      @Value("${auratrade.jobs.historical-gap.to:2014-12-31}") LocalDate to,
      @Value("${auratrade.jobs.historical-gap.series:EQ}") List<String> series,
      @Value("${auratrade.jobs.historical-gap.instrument-limit:100}") int limit,
      @Value("${auratrade.jobs.historical-gap.enabled:false}") boolean enabled,
      @Value("${auratrade.jobs.historical-gap.max-items:100}") int maxItems) {
    return new HistoricalGapJob(backfills, clock, from, to, series, limit, enabled, maxItems);
  }

  @Bean
  PriceAdjustmentJob priceAdjustmentJob(PriceAdjustmentService service, Clock clock) {
    return new PriceAdjustmentJob(service, clock);
  }

  /** Triggers: cron schedules and a catch-up right after startup. */
  @Configuration(proxyBeanMethods = false)
  @EnableScheduling
  @ConditionalOnProperty(name = "auratrade.jobs.enabled", havingValue = "true")
  static class Triggers {

    private static final Logger log = LoggerFactory.getLogger(Triggers.class);

    private final JobRunner runner;
    private final InstrumentMasterJob instruments;
    private final Nifty500SubscriptionManager nifty500;
    private final NseListingRefresh listings;
    private final EodCandleJob eod;
    private final BackfillJob backfill;
    private final BackfillService backfills;
    private final boolean minuteHistory;
    private final List<String> minuteSeries;
    private final HistoricalGapJob historicalGap;
    private final PriceAdjustmentJob adjustments;
    private final TradingCalendar calendar;
    private final Clock clock;
    private final org.springframework.context.ApplicationEventPublisher events;

    Triggers(
        JobRunner runner,
        InstrumentMasterJob instruments,
        Nifty500SubscriptionManager nifty500,
        NseListingRefresh listings,
        EodCandleJob eod,
        BackfillJob backfill,
        BackfillService backfills,
        @Value("${auratrade.jobs.minute-history.enabled:false}") boolean minuteHistory,
        @Value("${auratrade.jobs.minute-history.series:EQ}") List<String> minuteSeries,
        HistoricalGapJob historicalGap,
        PriceAdjustmentJob adjustments,
        TradingCalendar calendar,
        Clock clock,
        org.springframework.context.ApplicationEventPublisher events) {
      this.backfills = backfills;
      this.minuteHistory = minuteHistory;
      this.minuteSeries = minuteSeries;
      this.runner = runner;
      this.events = events;
      this.adjustments = adjustments;
      this.calendar = calendar;
      this.clock = clock;
      this.instruments = instruments;
      this.nifty500 = nifty500;
      this.listings = listings;
      this.eod = eod;
      this.backfill = backfill;
      this.historicalGap = historicalGap;
    }

    /** Detect approaching calendar expiry even when the application runs without restarting. */
    @Scheduled(cron = "0 0 8 * * *", zone = "Asia/Kolkata")
    void calendarCoverage() {
      var today = LocalDate.now(clock.withZone(com.auratrade.platform.time.MarketZones.IST));
      var calendarAlerts = LoggerFactory.getLogger("com.auratrade.marketdata.CalendarAlerts");
      CalendarCoverageCheck.alerts(calendar, today).forEach(calendarAlerts::warn);
    }

    /**
     * Takes the next batch of any open backfill; does nothing when none is open. With {@code
     * auratrade.jobs.minute-history.enabled} it first queues the one-minute history of new
     * sessions.
     */
    @Scheduled(cron = BackfillJob.CRON, zone = "Asia/Kolkata")
    void backfill() {
      if (minuteHistory) {
        try {
          backfills.queueNewMinuteSessions(minuteSeries);
        } catch (RuntimeException e) {
          log.warn("New one-minute history was not queued: {}", e.getMessage());
        }
      }
      runner.run(backfill, Trigger.SCHEDULE);
    }

    @Scheduled(cron = HistoricalGapJob.CRON, zone = "Asia/Kolkata")
    void historicalGap() {
      runner.run(historicalGap, Trigger.SCHEDULE);
    }

    @Scheduled(cron = InstrumentMasterJob.CRON, zone = "Asia/Kolkata")
    void instrumentMaster() {
      runner.run(instruments, Trigger.SCHEDULE);
      nifty500.refresh();
      listings.refresh();
    }

    @Scheduled(cron = EodCandleJob.CRON, zone = "Asia/Kolkata")
    void eodCandles() {
      runner.run(eod, Trigger.SCHEDULE);
    }

    /** After the EOD candles (19:30) and before the paper-trading job (20:15). */
    @Scheduled(cron = PriceAdjustmentJob.CRON, zone = "Asia/Kolkata")
    void priceAdjustments() {
      runner.run(adjustments, Trigger.SCHEDULE);
    }

    /** Heals anything missed while the app was down, without delaying startup. */
    @EventListener(ApplicationReadyEvent.class)
    void catchUpAfterStartup() {
      Thread.ofVirtual()
          .name("job-startup-catch-up")
          .start(() -> {
            log.info("Startup catch-up: checking what is owed");
            try {
              runner.run(instruments, Trigger.STARTUP);
              nifty500.refresh();
              listings.refresh();
              runner.run(eod, Trigger.STARTUP);
              runner.run(adjustments, Trigger.STARTUP);
              events.publishEvent(new RegimeSnapshotRequested(Trigger.STARTUP));
            } finally {
              // Paper trading catches up next, even if a step above failed: it processes only
              // sessions whose EOD run completed, so it never acts on missing data.
              events.publishEvent(new StartupCatchUpCompleted());
            }
            runner.run(backfill, Trigger.STARTUP);
          });
    }
  }
}
