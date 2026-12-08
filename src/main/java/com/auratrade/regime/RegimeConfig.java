package com.auratrade.regime;

import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.jobs.ExecutionJobService;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.JobRunner;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

/** Slice 2 regime methodology and persistence wiring. */
@Configuration(proxyBeanMethods = false)
class RegimeConfig {
  @Bean
  RegimeMethodologies regimeMethodologies() {
    return new RegimeMethodologies(
        List.of(new NiftyTrendMethodology(), new NiftyAboveSma200Methodology()));
  }

  @Bean
  RegimeSnapshotRepository regimeSnapshotRepository(JdbcClient jdbc) {
    return new RegimeSnapshotRepository(jdbc);
  }

  @Bean(destroyMethod = "close")
  RegimeSnapshotService regimeSnapshotService(
      JdbcClient jdbc,
      CandleSeriesReader candles,
      MarketDataProvider provider,
      TradingCalendar calendar,
      RegimeMethodologies methodologies,
      RegimeSnapshotRepository repository,
      JobRunRepository runs,
      JobRunner runner,
      ExecutionJobService executions,
      AuditLog audit,
      Clock clock,
      PlatformTransactionManager transactions,
      @Value("${auratrade.jobs.lease:PT10M}") Duration lease) {
    return new RegimeSnapshotService(
        jdbc,
        candles,
        provider,
        calendar,
        methodologies,
        repository,
        runs,
        runner,
        executions,
        audit,
        clock,
        transactions,
        lease);
  }

  @Bean
  RegimeCurrentJob regimeCurrentJob(
      RegimeSnapshotService service, JobRunRepository runs, JobRunner runner) {
    return new RegimeCurrentJob(service, runs, runner);
  }

  @Bean
  RegimeSnapshotJob regimeSnapshotJob(
      RegimeSnapshotService service,
      TradingCalendar calendar,
      JobRunRepository runs,
      JobRunner runner) {
    return new RegimeSnapshotJob(service, calendar, runs, runner);
  }
}
