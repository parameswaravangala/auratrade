package com.auratrade.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.LiveCandleUpdate;
import com.auratrade.marketdata.SimulationRuntime;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ReplaySignalLedgerIT extends PostgresIntegrationTest {
  private static final LocalDate SESSION = LocalDate.of(2026, 1, 5);
  private static final Instant OPEN = Instant.parse("2026-01-05T03:45:00Z");
  private static final Instant EXPIRY = OPEN.plusSeconds(240);

  @Autowired JdbcClient jdbc;

  @Test
  @Transactional
  void pinsPublicationBeforeUsingOnlySubsequentCompleteBars() {
    var fixture = fixture();
    long instrument = fixture.instrument();
    long run = fixture.run();
    long recommendation = fixture.recommendation();
    var outcomes = new ReplayPlanOutcomes(jdbc);

    outcomes.assess(window(instrument, 0, 101, 103, true), false);
    assertThat(
            jdbc.sql("select publication_revision from replay_signal where recommendation_id=:id")
                .param("id", recommendation)
                .query(Integer.class)
                .single())
        .isEqualTo(1);
    assertThat(stages(recommendation)).isEmpty();

    outcomes.assess(window(instrument, 1, 101, 103, false), false);
    assertThat(
            jdbc.sql("select reason from replay_signal_coverage where recommendation_id=:id")
                .param("id", recommendation)
                .query(String.class)
                .list())
        .containsExactly("MISSING_OR_INCOMPLETE_BAR");
    assertThat(stages(recommendation)).isEmpty();

    outcomes.assess(window(instrument, 1, 101, 103, true), false);
    outcomes.assess(window(instrument, 1, 101, 103, true), false);
    assertThat(stages(recommendation)).containsExactly("1:ENTRY:ENTRY_CLOSE");

    publishRevision(recommendation, run, instrument, 2, "EXPIRED", "EXPIRED", EXPIRY);
    outcomes.assess(window(instrument, 5, 105, 111, true), false);
    assertThat(stages(recommendation)).containsExactly("1:ENTRY:ENTRY_CLOSE", "1:EXIT:TARGET");

    var reader = new ReplaySignalReader(jdbc);
    assertThat(reader.at(SESSION, OPEN)).isEmpty();
    assertThat(reader.at(SESSION, OPEN.plusSeconds(60)))
        .singleElement()
        .satisfies(signal -> {
          assertThat(signal.entry()).isNull();
          assertThat(signal.exit()).isNull();
          assertThat(signal.coverageGap()).isFalse();
        });
    assertThat(reader.at(SESSION, OPEN.plusSeconds(360)))
        .singleElement()
        .satisfies(signal -> {
          assertThat(signal.id()).isEqualTo(recommendation);
          assertThat(signal.coverageGap()).isTrue();
          assertThat(signal.unknownLineage()).isFalse();
          assertThat(signal.entry().price()).isEqualByComparingTo("101");
          assertThat(signal.exit().price()).isEqualByComparingTo("110");
          assertThat(signal.event(signal.entry(), true).tradedVolume()).isEqualTo(1000);
        });
    assertThat(
            jdbc.sql("select count(*) from replay_signal where recommendation_id=:id")
                .param("id", recommendation)
                .query(Long.class)
                .single())
        .isEqualTo(1);
    var runtime = mock(SimulationRuntime.class);
    var status = mock(SimulationRuntime.Status.class);
    when(runtime.status()).thenReturn(status);
    when(status.fullMarket()).thenReturn(true);
    when(status.replayDate()).thenReturn(SESSION);
    when(status.marketTime()).thenReturn(OPEN.plusSeconds(360));
    var independent =
        new ReplayPerformanceController(reader, runtime).performance(10, 5, 0, BigDecimal.ONE);
    var constrained =
        new ReplayCapitalController(jdbc, runtime, reader)
            .portfolio(
                BigDecimal.valueOf(10_000),
                BigDecimal.ONE,
                BigDecimal.valueOf(20),
                5,
                10,
                5,
                0,
                BigDecimal.ONE);
    assertThat(independent.executionPolicy()).isEqualTo(constrained.executionPolicy());
    assertThat(independent.strategies())
        .singleElement()
        .satisfies(strategy -> {
          assertThat(strategy.published()).isEqualTo(constrained.eligibleSignals());
          assertThat(strategy.netModeled()).isEqualTo(1);
          assertThat(strategy.signalsWithCoverageGaps()).isEqualTo(1);
          assertThat(strategy.averageNetReturnPct()).isPositive();
        });
    assertThat(constrained.result().closed()).isEqualTo(1);
    assertThat(
            jdbc.sql("select count(*) from paper_order where instrument_id=:id")
                .param("id", instrument)
                .query(Long.class)
                .single())
        .isZero();
  }

  @Test
  @Transactional
  void missedMinuteAfterEntryWithholdsTheTargetAndAnyCertifiedResult() {
    var fixture = fixture();
    var outcomes = new ReplayPlanOutcomes(jdbc);
    outcomes.assess(window(fixture.instrument(), 0, 101, 103, true), false);
    outcomes.assess(window(fixture.instrument(), 1, 101, 103, true), false);
    outcomes.assess(window(fixture.instrument(), 2, 101, 103, false), false);
    // Bar 3 would reach the target, but the path through the missing minute is unknown.
    outcomes.assess(window(fixture.instrument(), 3, 105, 111, true), false);
    assertThat(stages(fixture.recommendation())).containsExactly("1:ENTRY:ENTRY_CLOSE");

    var reader = new ReplaySignalReader(jdbc);
    assertThat(reader.at(SESSION, OPEN.plusSeconds(240)))
        .singleElement()
        .satisfies(signal -> {
          assertThat(signal.entry()).isNotNull();
          assertThat(signal.exit()).isNull();
          assertThat(signal.postEntryGap()).isTrue();
          assertThat(signal.unknownLineage()).isFalse();
        });
    var runtime = runtimeAt(OPEN.plusSeconds(240));
    var independent =
        new ReplayPerformanceController(reader, runtime).performance(0, 0, 0, BigDecimal.ONE);
    assertThat(independent.strategies())
        .singleElement()
        .satisfies(strategy -> {
          assertThat(strategy.resolved()).isZero();
          assertThat(strategy.wins()).isZero();
          assertThat(strategy.netModeled()).isZero();
          assertThat(strategy.exitsWithheldAfterGap()).isEqualTo(1);
        });
    var constrained =
        new ReplayCapitalController(jdbc, runtime, reader)
            .portfolio(
                BigDecimal.valueOf(10_000),
                BigDecimal.ONE,
                BigDecimal.valueOf(20),
                5,
                0,
                0,
                0,
                BigDecimal.ONE);
    assertThat(constrained.exitsWithheldAfterGap()).isEqualTo(1);
    assertThat(constrained.result().closed()).isZero();
    assertThat(constrained.result().realizedNetPnl()).isZero();
    // The held position is uncertain: no certified book or market equity, and no new admissions.
    assertThat(constrained.result().open()).isZero();
    assertThat(constrained.result().ambiguous()).isEqualTo(1);
    assertThat(constrained.result().bookEquity()).isNull();
    assertThat(constrained.result().marketEquity()).isNull();
    // No cash is released: capital stays fully reserved, with zero costs and slippage.
    assertThat(constrained.result().cash().add(constrained.result().reservedEntryValue()))
        .isEqualByComparingTo("10000");
  }

  @Test
  @Transactional
  void skippedReplayMinuteIsRecordedAsGapAndWithholdsTheTarget() {
    var fixture = fixture();
    var outcomes = new ReplayPlanOutcomes(jdbc);
    outcomes.assess(window(fixture.instrument(), 0, 101, 103, true), false);
    outcomes.assess(window(fixture.instrument(), 1, 101, 103, true), false);
    // The driver jumps from minute 1 to minute 3; minute 2 is recorded as an omitted frame.
    outcomes.recordOmittedFrame(SESSION, OPEN.plusSeconds(120));
    outcomes.assess(window(fixture.instrument(), 3, 105, 111, true), false);
    assertThat(stages(fixture.recommendation())).containsExactly("1:ENTRY:ENTRY_CLOSE");
    assertThat(new ReplaySignalReader(jdbc).at(SESSION, OPEN.plusSeconds(240)))
        .singleElement()
        .satisfies(signal -> {
          assertThat(signal.postEntryGap()).isTrue();
          assertThat(signal.firstPostEntryGap()).isEqualTo(OPEN.plusSeconds(180));
          assertThat(signal.exit()).isNull();
        });
  }

  @Test
  @Transactional
  void missedMinuteBeforeEntryMakesEntryConditionalAndOutOfCleanMetrics() {
    var fixture = fixture();
    var outcomes = new ReplayPlanOutcomes(jdbc);
    outcomes.assess(window(fixture.instrument(), 0, 101, 103, true), false);
    outcomes.assess(window(fixture.instrument(), 1, 101, 103, false), false);
    outcomes.assess(window(fixture.instrument(), 2, 101, 103, true), false);
    outcomes.assess(window(fixture.instrument(), 3, 105, 111, true), false);
    assertThat(stages(fixture.recommendation()))
        .containsExactly("1:ENTRY:ENTRY_CLOSE", "1:EXIT:TARGET");

    var reader = new ReplaySignalReader(jdbc);
    assertThat(reader.at(SESSION, OPEN.plusSeconds(240)))
        .singleElement()
        .satisfies(signal -> {
          assertThat(signal.conditionalEntry()).isTrue();
          assertThat(signal.postEntryGap()).isFalse();
        });
    var runtime = runtimeAt(OPEN.plusSeconds(240));
    var independent =
        new ReplayPerformanceController(reader, runtime).performance(0, 0, 0, BigDecimal.ONE);
    assertThat(independent.strategies())
        .singleElement()
        .satisfies(strategy -> {
          assertThat(strategy.conditionalEntries()).isEqualTo(1);
          assertThat(strategy.entered()).isZero();
          assertThat(strategy.resolved()).isZero();
          assertThat(strategy.netModeled()).isZero();
        });
    var constrained =
        new ReplayCapitalController(jdbc, runtime, reader)
            .portfolio(
                BigDecimal.valueOf(10_000),
                BigDecimal.ONE,
                BigDecimal.valueOf(20),
                5,
                0,
                0,
                0,
                BigDecimal.ONE);
    assertThat(constrained.conditionalEntries()).isEqualTo(1);
    assertThat(constrained.result().admitted()).isZero();
    assertThat(constrained.result().closed()).isZero();
  }

  @Test
  @Transactional
  void contiguousCleanSignalIsCertifiedAsResolved() {
    var fixture = fixture();
    var outcomes = new ReplayPlanOutcomes(jdbc);
    outcomes.assess(window(fixture.instrument(), 0, 101, 103, true), false);
    outcomes.assess(window(fixture.instrument(), 1, 101, 103, true), false);
    outcomes.assess(window(fixture.instrument(), 2, 101, 103, true), false);
    outcomes.assess(window(fixture.instrument(), 3, 105, 111, true), false);
    var reader = new ReplaySignalReader(jdbc);
    var runtime = runtimeAt(OPEN.plusSeconds(240));
    var independent =
        new ReplayPerformanceController(reader, runtime).performance(0, 0, 0, BigDecimal.ONE);
    assertThat(independent.strategies())
        .singleElement()
        .satisfies(strategy -> {
          assertThat(strategy.resolved()).isEqualTo(1);
          assertThat(strategy.wins()).isEqualTo(1);
          assertThat(strategy.netModeled()).isEqualTo(1);
          assertThat(strategy.conditionalEntries()).isZero();
          assertThat(strategy.exitsWithheldAfterGap()).isZero();
        });
  }

  @Test
  @Transactional
  void legacyExitBehindMatchedEntryIsExcludedNotOpenedAsPosition() {
    var fixture = fixture();
    new ReplayPlanOutcomes(jdbc).assess(window(fixture.instrument(), 0, 101, 103, true), false);
    publishRevision(
        fixture.recommendation(),
        fixture.run(),
        fixture.instrument(),
        2,
        "EXPIRED",
        "EXPIRED",
        EXPIRY);
    insertOutcome(fixture.recommendation(), 1, "ENTRY", "ENTRY_CLOSE", 101, 1);
    insertOutcome(fixture.recommendation(), 2, "EXIT", "TARGET", 110, 5);
    assertLineageExcluded();
  }

  @Test
  @Transactional
  void matchedExitBehindLegacyEntryIsExcludedNotClassifiedAsResolved() {
    var fixture = fixture();
    new ReplayPlanOutcomes(jdbc).assess(window(fixture.instrument(), 0, 101, 103, true), false);
    publishRevision(
        fixture.recommendation(),
        fixture.run(),
        fixture.instrument(),
        2,
        "EXPIRED",
        "EXPIRED",
        EXPIRY);
    insertOutcome(fixture.recommendation(), 2, "ENTRY", "ENTRY_CLOSE", 101, 1);
    insertOutcome(fixture.recommendation(), 1, "EXIT", "TARGET", 110, 5);
    assertLineageExcluded();
  }

  private void assertLineageExcluded() {
    var reader = new ReplaySignalReader(jdbc);
    assertThat(reader.at(SESSION, OPEN.plusSeconds(360)))
        .singleElement()
        .satisfies(signal -> {
          assertThat(signal.unknownLineage()).isTrue();
          assertThat(signal.entry()).isNull();
          assertThat(signal.exit()).isNull();
        });
    var runtime = runtimeAt(OPEN.plusSeconds(360));
    var independent =
        new ReplayPerformanceController(reader, runtime).performance(0, 0, 0, BigDecimal.ONE);
    assertThat(independent.strategies())
        .singleElement()
        .satisfies(strategy -> {
          assertThat(strategy.unknownLineage()).isEqualTo(1);
          assertThat(strategy.entered()).isZero();
          assertThat(strategy.resolved()).isZero();
        });
    var constrained =
        new ReplayCapitalController(jdbc, runtime, reader)
            .portfolio(
                BigDecimal.valueOf(10_000),
                BigDecimal.ONE,
                BigDecimal.valueOf(20),
                5,
                0,
                0,
                0,
                BigDecimal.ONE);
    assertThat(constrained.excludedUnknownLineage()).isEqualTo(1);
    assertThat(constrained.result().admitted()).isZero();
    assertThat(constrained.result().open()).isZero();
  }

  private record Fixture(long instrument, long run, long recommendation) {}

  private Fixture fixture() {
    long instrument =
        jdbc.sql(
                """
                insert into instrument
                  (exchange,trading_symbol,isin,series,segment,instrument_type,tick_size,
                   lot_size,first_seen_on,last_seen_on)
                values ('NSE','REPLAYFIX','INE00000A014','EQ','EQ','EQ',0.05,1,:date,:date)
                returning id
                """)
            .param("date", SESSION)
            .query(Long.class)
            .single();
    long run = completedRun(instrument);
    long recommendation =
        jdbc.sql(
                """
                insert into recommendation
                  (strategy_id,strategy_version,instrument_id,style,signal_session,signal_type,
                   setup_key,first_published_at)
                values ('fixture-replay','1.0.0',:instrument,'INTRADAY',:date,'BREAKOUT',
                        'BREAKOUT:' || cast(:date as text),:published)
                returning id
                """)
            .param("instrument", instrument)
            .param("date", SESSION)
            .param("published", Timestamp.from(OPEN.plusSeconds(60)))
            .query(Long.class)
            .single();
    publishRevision(recommendation, run, instrument, 1, "PUBLISHED", "NEW", OPEN.plusSeconds(60));
    return new Fixture(instrument, run, recommendation);
  }

  private void insertOutcome(
      long recommendation,
      int evaluatedRevision,
      String stage,
      String outcome,
      int price,
      int minute) {
    Instant candle = OPEN.plusSeconds(minute * 60L);
    jdbc.sql(
            """
            insert into replay_plan_outcome
              (recommendation_id,evaluated_revision,stage,outcome,candle_time,market_time,price,
               open,high,low,close,volume,policy)
            values (:id,:revision,:stage,:outcome,:candle,:market,:price,
                    100,111,98,105,1000,'CLOSE_ENTRY_OHLC_V1')
            """)
        .param("id", recommendation)
        .param("revision", evaluatedRevision)
        .param("stage", stage)
        .param("outcome", outcome)
        .param("candle", Timestamp.from(candle))
        .param("market", Timestamp.from(candle.plusSeconds(60)))
        .param("price", BigDecimal.valueOf(price))
        .update();
  }

  private static SimulationRuntime runtimeAt(Instant marketTime) {
    var runtime = mock(SimulationRuntime.class);
    var status = mock(SimulationRuntime.Status.class);
    when(runtime.status()).thenReturn(status);
    when(status.fullMarket()).thenReturn(true);
    when(status.replayDate()).thenReturn(SESSION);
    when(status.marketTime()).thenReturn(marketTime);
    return runtime;
  }

  private List<String> stages(long recommendation) {
    return jdbc.sql(
            """
            select concat(evaluated_revision,':',stage,':',outcome)
            from replay_plan_outcome where recommendation_id=:id order by market_time
            """)
        .param("id", recommendation)
        .query(String.class)
        .list();
  }

  private long completedRun(long instrument) {
    jdbc.sql(
            """
            insert into strategy_version(strategy_id,version,name,description,descriptor,parameters,registered_at)
            values ('fixture-replay','1.0.0','Replay fixture','Research','{}','{}',:at)
            """)
        .param("at", Timestamp.from(OPEN))
        .update();
    long run =
        jdbc.sql(
                """
                insert into strategy_run
                  (strategy_id,strategy_version,session_date,status,provider,universe_scope,universe_count,
                   universe_hash,data_as_of,regime_read_seq,canonical_inputs,input_hash,idempotency_key,
                   evaluation_count,covered_count,passed_count,partial_count,failed_count,
                   not_evaluated_count,skipped_count,error_count,coverage_pct,app_version,started_at,completed_at)
                values ('fixture-replay','1.0.0',:date,'COMPLETED','UPSTOX','NIFTY500',500,repeat('a',64),
                   :date,0,'{}',repeat('b',64),repeat('c',64),500,500,1,0,0,499,0,0,100,'fixture',:start,:end)
                returning id
                """)
            .param("date", SESSION)
            .param("start", Timestamp.from(OPEN))
            .param("end", Timestamp.from(OPEN.plusSeconds(60)))
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into strategy_evaluation(run_id,instrument_id,symbol,evaluation_status,score,explanation,trade_plan)
            values (:run,:instrument,'REPLAYFIX','PASSED',80,'fixture',
              jsonb_build_object('signalType','BREAKOUT','entry',100,'maxEntry',103,'stop',95,
                'target',110,'invalidation',94,'validUntil',cast(:expiry as text)))
            """)
        .param("run", run)
        .param("instrument", instrument)
        .param("expiry", EXPIRY.toString())
        .update();
    jdbc.sql(
            """
            insert into intraday_run_window (run_id,window_start,window_end,membership_date,candle_source)
            values (:run,:start,:end,:date,'UPSTOX')
            """)
        .param("run", run)
        .param("start", Timestamp.from(OPEN))
        .param("end", Timestamp.from(OPEN.plusSeconds(60)))
        .param("date", SESSION)
        .update();
    jdbc.sql(
            """
            insert into intraday_evaluation_evidence (run_id,instrument_id,candle_time,observed_at,
                   open,high,low,close,volume,volume_complete,evidence)
            values (:run,:instrument,:start,:end,99,103,98,101,1000,true,'{}')
            """)
        .param("run", run)
        .param("instrument", instrument)
        .param("start", Timestamp.from(OPEN))
        .param("end", Timestamp.from(OPEN.plusSeconds(60)))
        .update();
    return run;
  }

  private void publishRevision(
      long recommendation,
      long run,
      long instrument,
      int revision,
      String state,
      String reason,
      Instant at) {
    jdbc.sql(
            """
            insert into recommendation_revision (recommendation_id,revision,run_id,instrument_id,state,
              session_date,candle_time,observed_at,published_at,valid_until,change_reason,event_key,rank_in_run)
            values (:id,:revision,:run,:instrument,:state,:date,:candle,:at,:at,:expiry,:reason,:key,1)
            """)
        .param("id", recommendation)
        .param("revision", revision)
        .param("run", run)
        .param("instrument", instrument)
        .param("state", state)
        .param("date", SESSION)
        .param("candle", Timestamp.from(OPEN))
        .param("at", Timestamp.from(at))
        .param("expiry", Timestamp.from(EXPIRY))
        .param("reason", reason)
        .param("key", Integer.toString(revision).repeat(64))
        .update();
  }

  private static IntradayWindowReader.Window window(
      long instrument, int minute, int close, int high, boolean complete) {
    Instant start = OPEN.plusSeconds(minute * 60L);
    var candle =
        new Candle(
            start,
            BigDecimal.valueOf(100),
            BigDecimal.valueOf(high),
            BigDecimal.valueOf(98),
            BigDecimal.valueOf(close),
            1000);
    var update =
        new LiveCandleUpdate(
            instrument, Interval.MINUTE_1, candle, true, complete, LiveCandleUpdate.Origin.REPLAY);
    return new IntradayWindowReader.Window(
        SESSION,
        start,
        "UPSTOX",
        List.of(
            new IntradayWindowReader.Member(
                "INE00000A014", "REPLAYFIX", instrument, List.of(update))));
  }
}
