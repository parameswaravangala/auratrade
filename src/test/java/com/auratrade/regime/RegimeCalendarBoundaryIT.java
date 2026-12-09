package com.auratrade.regime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.jobs.ExecutionJobService;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.JobRunner;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class RegimeCalendarBoundaryIT extends PostgresIntegrationTest {
  private static final String SOURCE = "REGIME_CALENDAR_FIXTURE";
  private static final LocalDate SESSION = LocalDate.of(2019, 1, 1);

  @Autowired JdbcClient jdbc;
  @Autowired CandleSeriesReader candles;
  @Autowired RegimeSnapshotRepository repository;
  @Autowired JobRunRepository runs;
  @Autowired JobRunner runner;
  @Autowired ExecutionJobService executions;
  @Autowired AuditLog audit;
  @Autowired Clock clock;
  @Autowired PlatformTransactionManager transactions;

  @Test
  void olderUncoveredHistoryPersistsUnknownWithoutBlockingShortMethodology() {
    // Synthetic weekday calendar, not an assertion about actual NSE holidays.
    var calendar = new TradingCalendar(Set.of(), Set.of(), Set.of(2018, 2019));
    var provider = mock(MarketDataProvider.class);
    when(provider.name()).thenReturn(SOURCE);
    jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
              name, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE','INDEX','NIFTY','INDEX','INDEX','NIFTY',0.05,1,'2017-01-01','2019-01-01')
            on conflict do nothing
            """)
        .update();
    long id =
        jdbc.sql(
                "select id from instrument where exchange='NSE' and segment='INDEX' and trading_symbol='NIFTY'")
            .query(Long.class)
            .single();
    jdbc.sql("delete from candle where source=:source").param("source", SOURCE).update();
    try (var service =
        new RegimeSnapshotService(
            jdbc,
            candles,
            provider,
            calendar,
            new RegimeMethodologies(
                List.of(new NiftyTrendMethodology(), new NiftyAboveSma200Methodology())),
            repository,
            runs,
            runner,
            executions,
            audit,
            clock,
            transactions,
            Duration.ofMinutes(10))) {
      jdbc.sql(
              """
              insert into candle (instrument_id, bar_interval, source, ts, open, high, low, close,
                volume, ingested_at)
              select :id,'DAY',:source,d::timestamp at time zone 'Asia/Kolkata',
                100,101,99,100,1000,now()
              from generate_series(date '2018-01-01',date '2019-01-01',interval '1 day') d
              where extract(isodow from d) <= 5
              """)
          .param("id", id)
          .param("source", SOURCE)
          .update();
      assertThat(service.executeCurrentSession(SESSION)).isZero();
      var complete =
          service
              .current(NiftyTrendMethodology.ID, NiftyTrendMethodology.VERSION, SESSION, SOURCE)
              .snapshot();
      assertThat(complete.complete()).isTrue();

      jdbc.sql(
              """
              insert into candle (instrument_id,bar_interval,source,ts,open,high,low,close,volume,ingested_at)
              values (:id,'DAY',:source,timestamp '2017-12-29' at time zone 'Asia/Kolkata',
                100,101,99,100,1000,now())
              """)
          .param("id", id)
          .param("source", SOURCE)
          .update();
      assertThat(service.executeCurrentSession(SESSION)).isEqualTo(1);
      var blocked =
          service
              .current(NiftyTrendMethodology.ID, NiftyTrendMethodology.VERSION, SESSION, SOURCE)
              .snapshot();
      assertThat(blocked.state()).isEqualTo("UNKNOWN");
      assertThat(blocked.complete()).isFalse();
      assertThat(blocked.unknownReason()).contains("2017");
      assertThat(blocked.missingSessions()).isEmpty();
      assertThat(blocked.inputHash()).isNotEqualTo(complete.inputHash());
      assertThat(blocked.supersedesId()).isEqualTo(complete.id());
      assertThat(
              service
                  .current(
                      NiftyAboveSma200Methodology.ID,
                      NiftyAboveSma200Methodology.VERSION,
                      SESSION,
                      SOURCE)
                  .status())
          .isEqualTo("EVALUATED");
      assertThat(service.executeCurrentSession(SESSION)).isEqualTo(1);
      assertThat(
              service
                  .current(NiftyTrendMethodology.ID, NiftyTrendMethodology.VERSION, SESSION, SOURCE)
                  .snapshot()
                  .id())
          .isEqualTo(blocked.id());
    } finally {
      jdbc.sql("delete from candle where source=:source").param("source", SOURCE).update();
    }
  }
}
