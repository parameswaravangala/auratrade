package com.auratrade.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.news.MarketIntelligenceTraceService;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class StrategyRunPersistenceIT extends PostgresIntegrationTest {
  private static final String HASH = "0".repeat(64);

  @Autowired JdbcClient jdbc;
  @Autowired StrategyRunRepository repository;
  @Autowired MarketIntelligenceTraceService traces;
  @Autowired com.auratrade.platform.jobs.JobRunRepository jobRuns;
  @Autowired PlatformTransactionManager transactions;
  @Autowired StrategyRunService service;
  @Autowired com.auratrade.platform.jobs.JobRunner jobRunner;
  @Autowired com.auratrade.marketdata.TradingCalendar calendar;
  @Autowired com.auratrade.marketdata.MarketDataProvider provider;

  @Test
  void exactIdempotencyKeyCannotCreateDuplicateRun() {
    insertVersion();
    insertRun(HASH);

    assertThatThrownBy(() -> insertRun(HASH)).isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void runRowsRejectMutation() {
    insertVersion();
    long runId = insertRun(HASH);

    assertThatThrownBy(() ->
            jdbc.sql("update strategy_run set status='PARTIAL' where id=:id")
                .param("id", runId)
                .update())
        .rootCause()
        .hasMessageContaining("strategy_run is append-only");
  }

  @Test
  void versionRowsRejectDeletion() {
    insertVersion();
    assertThatThrownBy(
            () -> jdbc.sql("delete from strategy_version where strategy_id='test-run'").update())
        .rootCause()
        .hasMessageContaining("strategy_version is append-only");
  }

  @Test
  void evaluationsRejectTruncate() {
    jdbc.sql("ALTER TABLE strategy_evaluation ENABLE TRIGGER strategy_evaluation_no_truncate")
        .update();
    assertThatThrownBy(() ->
            jdbc.sql(
                    "truncate paper_position, paper_strategy_exit, paper_strategy_authorization, user_notification, strategy_evaluation, replay_plan_outcome, recommendation_revision, recommendation_market_evidence, recommendation_outbox, intraday_evaluation_evidence")
                .update())
        .rootCause()
        .hasMessageContaining("strategy_evaluation is append-only");
  }

  @Test
  void leaseFenceRejectsAnExpiredOwner() {
    Instant now = Instant.now();
    String owner = "slice3-fence-test";
    assertThat(jobRuns.tryLock(StoredStrategyRunJob.NAME, owner, now, Duration.ofMinutes(1)))
        .isTrue();
    try {
      TransactionTemplate tx = new TransactionTemplate(transactions);
      assertThatThrownBy(() ->
              tx.execute(status -> {
                jobRuns.fence(StoredStrategyRunJob.NAME, owner, now.plus(Duration.ofMinutes(2)));
                return null;
              }))
          .hasMessageContaining("job lease is no longer held");
    } finally {
      jobRuns.unlock(StoredStrategyRunJob.NAME, owner, now);
    }
  }

  @Test
  void latestRunCompletionTracksNewestStatusForExactSessionAndVersion() {
    insertVersion();
    LocalDate session = LocalDate.of(2026, 1, 5);

    assertThat(repository.latestRunCompleted("test-run", "1.0.0", session)).isFalse();
    insertRun(HASH, "PARTIAL");
    assertThat(repository.latestRunCompleted("test-run", "1.0.0", session)).isFalse();
    insertRun("1".repeat(64), "COMPLETED");
    assertThat(repository.latestRunCompleted("test-run", "1.0.0", session)).isTrue();
    assertThat(repository.latestRunCompleted("test-run", "1.0.0", session.plusDays(1))).isFalse();
    assertThat(repository.latestRunCompleted("test-run", "2.0.0", session)).isFalse();
    insertRun("2".repeat(64), "FAILED_CLOSED");
    assertThat(repository.latestRunCompleted("test-run", "1.0.0", session)).isFalse();
    insertRun("3".repeat(64), "COMPLETED");
    assertThat(repository.latestRunCompleted("test-run", "1.0.0", session)).isTrue();
  }

  @Test
  @Transactional
  void aSessionIsNotRetriedOnceANewerListOfSharesReplacedItsOwn() {
    LocalDate session = LocalDate.of(2099, 1, 5);
    long instrument =
        jdbc.sql(
                """
                insert into instrument
                  (exchange, trading_symbol, isin, series, segment, instrument_type, tick_size,
                   lot_size, first_seen_on, last_seen_on)
                values ('NSE', 'RETRYFIXTURE', 'INE00000A022', 'EQ', 'EQ', 'EQ', 0.05,
                        1, '2099-01-05', '2099-01-05')
                returning id
                """)
            .query(Long.class)
            .single();
    assertThat(service.hasMissingStrategyRuns(session)).as("the same evening").isTrue();

    jdbc.sql("update instrument set last_seen_on = '2099-01-06' where id = :id")
        .param("id", instrument)
        .update();
    assertThat(service.hasMissingStrategyRuns(session)).as("the next morning").isFalse();
    assertThat(service.hasMissingStrategyRuns(session.plusDays(1))).as("the new session").isTrue();
  }

  @Test
  @Transactional
  void sharesTooNewToNseDoNotCountAgainstCoverageButRealGapsDo() {
    LocalDate session = LocalDate.of(2026, 12, 16);
    LocalDate listed = LocalDate.of(2026, 12, 10);
    List<LocalDate> days = DailyInputWindow.expectedSessions(calendar, session, 210);
    List<LocalDate> sinceListing = days.stream().filter(d -> !d.isBefore(listed)).toList();
    jdbc.sql("update instrument set last_seen_on = '2026-01-01', first_seen_on = '2026-01-01'")
        .update();
    for (int i = 0; i < 9; i++) share("FULL" + i, i, session, LocalDate.of(2010, 1, 4), days);
    share("NEW1", 10, session, listed, sinceListing);
    share("NEW2", 11, session, listed, sinceListing);
    share("GAP", 12, session, LocalDate.of(2010, 1, 4), days.subList(200, 210));
    var now = Instant.now();
    assertThat(
            jobRuns.tryLock(
                StoredStrategyRunJob.NAME, jobRunner.owner(), now, Duration.ofMinutes(5)))
        .isTrue();

    // 9 of the 10 shares that are old enough: 90%. Over all 12 it would have been 75%.
    assertThat(service.run(session).detail())
        .contains("pullback-20ema=COMPLETED (9/12, 90.00%; 2 too new to NSE)");
    assertThat(explanation("NEW1")).startsWith("Too new to NSE: listed on 2026-12-10");
    assertThat(explanation("GAP")).startsWith("Missing expected daily sessions");

    // Listed after the check's first day, but a day since then is missing as well: a real gap.
    share("NEWGAP", 13, session, listed, sinceListing.subList(1, sinceListing.size()));
    assertThat(service.run(session).detail())
        .contains("pullback-20ema=PARTIAL (9/13, 81.82%; 2 too new to NSE)");
    assertThat(explanation("NEWGAP")).startsWith("Missing expected daily sessions");
  }

  private String explanation(String symbol) {
    return jdbc.sql(
            """
            select e.explanation from strategy_evaluation e join strategy_run r on r.id = e.run_id
            where e.symbol = :symbol and r.strategy_id = 'pullback-20ema' order by r.id desc limit 1
            """)
        .param("symbol", symbol)
        .query(String.class)
        .single();
  }

  private void share(
      String symbol, int number, LocalDate seen, LocalDate listedOn, List<LocalDate> days) {
    String isin = "INE%05dZ01%d".formatted(number, number % 10);
    long id =
        jdbc.sql(
                """
                insert into instrument
                  (exchange, trading_symbol, isin, series, segment, instrument_type, tick_size,
                   lot_size, first_seen_on, last_seen_on)
                values ('NSE', :symbol, :isin, 'EQ', 'EQ', 'EQ', 0.05, 1, :seen, :seen)
                returning id
                """)
            .param("symbol", symbol)
            .param("isin", isin)
            .param("seen", seen)
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into nse_listing (isin, symbol, listed_on, loaded_at, source_url)
            values (:isin, :symbol, :listed, now(), 'fixture')
            """)
        .param("isin", isin)
        .param("symbol", symbol)
        .param("listed", listedOn)
        .update();
    for (LocalDate day : days) {
      jdbc.sql(
              """
              insert into candle
                (instrument_id, bar_interval, ts, open, high, low, close, volume, source, ingested_at)
              values (:id, 'DAY', :ts, 100, 101, 99, 100, 1000, :source, now())
              """)
          .param("id", id)
          .param(
              "ts",
              Timestamp.from(
                  day.atStartOfDay(com.auratrade.platform.time.MarketZones.IST).toInstant()))
          .param("source", provider.name())
          .update();
    }
  }

  @Test
  @Transactional
  void evaluationFreezesExactValidatedEventsAlreadyReleasedAtItsCutoff() {
    insertVersion();
    long instrument =
        jdbc.sql(
                """
                insert into instrument
                  (exchange, trading_symbol, isin, series, segment, instrument_type, tick_size,
                   lot_size, first_seen_on, last_seen_on)
                values ('NSE', 'EVENTFIXTURE', 'INE00000A014', 'EQ', 'EQ', 'EQ', 0.05,
                        1, '2026-01-05', '2026-01-05')
                returning id
                """)
            .query(Long.class)
            .single();
    var cutoff = Instant.parse("2026-01-05T11:00:00Z");
    String eligible = releasedEvent(instrument, cutoff.minusSeconds(60));
    String late = releasedEvent(instrument, cutoff.plusSeconds(1));
    long runId = insertRun("a".repeat(64));
    repository.insertEvaluations(
        runId,
        List.of(
            new StrategyRunRepository.EvaluationInsert(
                instrument,
                "EVENTFIXTURE",
                "PASSED",
                BigDecimal.valueOf(80),
                "fixture",
                "[]",
                "{}",
                null)),
        cutoff);

    var pinned =
        jdbc.sql("select validated_events::text from strategy_evaluation where run_id = :run")
            .param("run", runId)
            .query(String.class)
            .single();
    assertThat(pinned).contains(eligible, "event-qualification").doesNotContain(late);
    assertThat(traces.find(java.util.UUID.fromString(eligible)).orElseThrow().evaluationUses())
        .singleElement()
        .satisfies(use -> {
          assertThat(use.runId()).isEqualTo(runId);
          assertThat(use.evaluationAsOf()).isEqualTo(cutoff);
          assertThat(use.recommendationPublishedAt()).isNull();
        });
    long recommendationId =
        jdbc.sql(
                """
                with header as (
                  insert into recommendation
                    (strategy_id, strategy_version, instrument_id, style, signal_session, setup_key, first_published_at)
                  select strategy_id, strategy_version, :instrument, 'SWING', session_date, session_date::text, now()
                  from strategy_run where id = :run
                  returning id, signal_session, first_published_at
                )
                insert into recommendation_revision
                  (recommendation_id, revision, run_id, instrument_id, state, session_date,
                   observed_at, published_at, valid_until, change_reason, event_key)
                select id, 1, :run, :instrument, 'PUBLISHED', signal_session, first_published_at,
                       first_published_at, first_published_at + interval '1 day', 'NEW', repeat('f',64)
                from header returning recommendation_id
                """)
            .param("instrument", instrument)
            .param("run", runId)
            .query(Long.class)
            .single();
    assertThat(traces.find(java.util.UUID.fromString(eligible)).orElseThrow().evaluationUses())
        .singleElement()
        .satisfies(use -> {
          assertThat(use.recommendationId()).isEqualTo(recommendationId);
          assertThat(use.revision()).isEqualTo(1);
          assertThat(use.recommendationPublishedAt()).isAfter(use.evaluationAsOf());
        });
    assertThat(
            new RecommendationActivityController(jdbc).trace(recommendationId, 1).evaluationJson())
        .contains(eligible)
        .doesNotContain(late);

    long failedRunId = insertRun("b".repeat(64));
    repository.insertEvaluations(
        failedRunId,
        List.of(
            new StrategyRunRepository.EvaluationInsert(
                instrument,
                "EVENTFIXTURE",
                "FAILED",
                BigDecimal.ZERO,
                "Entry condition failed",
                "[]",
                null,
                null)),
        cutoff);

    var report = new EodIntelligenceReport(jdbc);
    var reportTime = Instant.now().plusSeconds(1);
    assertThat(traces.find(java.util.UUID.fromString(eligible)).orElseThrow().reports()).isEmpty();
    report.record(LocalDate.of(2026, 1, 5), reportTime);
    report.record(LocalDate.of(2026, 1, 5), reportTime.plusSeconds(60));
    assertThat(traces.find(java.util.UUID.fromString(eligible)).orElseThrow().reports())
        .singleElement()
        .satisfies(use ->
            assertThat(use.recordedAt())
                .isCloseTo(
                    reportTime,
                    org.assertj.core.api.Assertions.within(
                        1, java.time.temporal.ChronoUnit.MICROS)));
    var session = LocalDate.of(2026, 1, 5);

    jdbc.sql(
            """
            insert into market_intelligence_duplicate_delivery (event_id, received_at)
            select id, :receivedAt
            from market_intelligence_event where trace_id = :traceId
            """)
        .param("receivedAt", java.sql.Timestamp.from(cutoff))
        .param("traceId", java.util.UUID.fromString(eligible))
        .update();
    assertThat(new EodEventCoverage(jdbc, () -> cutoff).forSession(session).sources())
        .filteredOn(source -> source.source().equals("EVENT_FIXTURE"))
        .singleElement()
        .satisfies(source -> {
          assertThat(source.documentRevisions()).isEqualTo(2);
          assertThat(source.classifiedEvents()).isEqualTo(2);
          assertThat(source.recordedDuplicates()).isEqualTo(1);
          assertThat(source.highMaterialityEvents()).isEqualTo(2);
          assertThat(source.releasedEvents()).isEqualTo(1);
          assertThat(source.linkedEvents()).isZero();
        });
    var metrics = new EodReportLatency(jdbc, () -> reportTime.plusSeconds(120));
    assertThat(traces.find(java.util.UUID.fromString(eligible)).orElseThrow().evaluationUses())
        .filteredOn(use -> use.runId() == failedRunId)
        .singleElement()
        .satisfies(use -> {
          assertThat(use.evaluationStatus()).isEqualTo("FAILED");
          assertThat(use.evaluationReason()).isEqualTo("Entry condition failed");
          assertThat(use.recommendationId()).isNull();
        });
    long reportId = metrics.latestReportId(session).orElseThrow();
    var execution = new EodExecutionEvidence(jdbc, () -> reportTime.plusSeconds(120));
    assertThat(execution.find(reportId))
        .singleElement()
        .satisfies(plan -> {
          assertThat(plan.runId()).isEqualTo(runId);
          assertThat(plan.orderId()).isNull();
          assertThat(plan.shadowEntry()).isNull();
        });
    jdbc.sql(
            """
            with account as (
              insert into paper_account (name, screen, initial_capital, cash, max_positions,
                  risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                  slippage_bps, go_live_criteria, started_on, created_at)
              values ('EOD fixture', 'relative-strength-leaders', 100000, 90000, 10,
                  .01, .20, 3, 20, true, 5, 'fixture', '2026-01-05', now())
              returning id
            ), placed as (
              insert into paper_order
                  (account_id, instrument_id, symbol, side, quantity, reason, signal_date,
                   fill_date, status, fill_price, filled_at, created_at)
              select id, :instrument, 'EVENTFIXTURE', 'BUY', 10, 'ENTRY', '2026-01-05',
                  '2026-01-06', 'FILLED', 100, now(), now() from account returning id
            )
            insert into paper_strategy_authorization
                (entry_order_id, run_id, instrument_id, first_session, last_session)
            select id, :run, :instrument, '2026-01-06', '2026-01-06' from placed
            """)
        .param("run", runId)
        .param("instrument", instrument)
        .update();
    jdbc.sql(
            """
            insert into replay_plan_outcome
                (recommendation_id, evaluated_revision, stage, outcome, candle_time, market_time,
                 price, open, high, low, close, volume, policy)
            values (:rec, 1, 'ENTRY', 'ENTRY_CLOSE', now(), now() + interval '1 minute',
                    101, 100, 102, 99, 101, 10, 'CLOSE_ENTRY_OHLC_V1'),
                   (:rec, null, 'EXIT', 'TARGET', now(), now() + interval '1 minute',
                    105, 101, 106, 100, 105, 10, 'CLOSE_ENTRY_OHLC_V1')
            """)
        .param("rec", recommendationId)
        .update();
    assertThat(execution.find(reportId))
        .singleElement()
        .satisfies(plan -> {
          assertThat(plan.orderId()).isNotNull();
          assertThat(plan.orderStatus()).isEqualTo("FILLED");
          assertThat(plan.fillPrice()).isEqualByComparingTo("100");
          assertThat(plan.linkedRealizedPnl()).isNull();
          assertThat(plan.shadowEntry()).isEqualTo("ENTRY_CLOSE");
          assertThat(plan.shadowExit()).isNull();
        });
    jdbc.sql(
            """
            insert into paper_position
                (account_id, instrument_id, symbol, quantity, entry_price, entry_date,
                 entry_costs, stop_price, sessions_held, strategy_entry_order_id, strategy_entry_quantity)
            select o.account_id, o.instrument_id, o.symbol, 10, 100, '2026-01-06',
                   5, 90, 1, o.id, 10
            from paper_order o join paper_strategy_authorization a on a.entry_order_id = o.id
            where a.run_id = :run
            """)
        .param("run", runId)
        .update();
    jdbc.sql(
            """
            insert into candle
                (instrument_id, bar_interval, ts, open, high, low, close, volume,
                 source, ingested_at, history_confirmed_at)
            values (:instrument,'DAY','2026-01-06T00:00:00+05:30',100,108,99,107,1000,'UPSTOX',now(),now()),
                   (:instrument,'DAY','2026-01-07T00:00:00+05:30',107,111,106,110,1000,'UPSTOX',now(),null)
            """)
        .param("instrument", instrument)
        .update();
    assertThat(execution.find(reportId))
        .singleElement()
        .satisfies(plan -> {
          assertThat(plan.openShares()).isEqualTo(10);
          assertThat(plan.markSession()).isEqualTo(LocalDate.of(2026, 1, 6));
          assertThat(plan.markPrice()).isEqualByComparingTo("107");
          assertThat(plan.openMarkedPnl()).isEqualByComparingTo("65");
          assertThat(plan.linkedRealizedPnl()).isNull();
        });
    jdbc.sql(
            """
            with entry as (
              select o.* from paper_order o
              join paper_strategy_authorization a on a.entry_order_id = o.id where a.run_id = :run
            ), sell as (
              insert into paper_order (account_id,instrument_id,symbol,side,quantity,reason,
                  signal_date,fill_date,status,fill_price,filled_at,created_at)
              select account_id,instrument_id,symbol,'SELL',4,'TARGET','2026-01-06','2026-01-06',
                     'FILLED',105,now(),now() from entry returning id
            ), closed as (
              insert into paper_trade (account_id,instrument_id,symbol,quantity,entry_date,entry_price,
                  exit_date,exit_price,exit_reason,sessions_held,costs,net_pnl)
              select account_id,instrument_id,symbol,4,'2026-01-06',100,'2026-01-06',105,'TARGET',1,2,18
              from entry returning id
            ), remaining as (
              update paper_position p set quantity = 6, entry_costs = 3
              from entry where p.strategy_entry_order_id = entry.id
            )
            insert into paper_strategy_exit (entry_order_id, rule_key, exit_order_id, paper_trade_id,
                provider_key, trigger_at, observed_price, condition_price)
            select entry.id,'TARGET_1',sell.id,closed.id,'fixture',now(),105,105
            from entry cross join sell cross join closed
            """)
        .param("run", runId)
        .update();
    assertThat(execution.find(reportId))
        .singleElement()
        .satisfies(plan -> {
          assertThat(plan.linkedExitShares()).isEqualTo(4);
          assertThat(plan.linkedRealizedPnl()).isEqualByComparingTo("18");
          assertThat(plan.openShares()).isEqualTo(6);
          assertThat(plan.openMarkedPnl()).isEqualByComparingTo("39");
        });
    assertThat(metrics.latest(session).orElseThrow().strategies())
        .containsExactly(
            new EodReportLatency.Strategy("test-run", "1.0.0", "FAILED", 0, 1),
            new EodReportLatency.Strategy("test-run", "1.0.0", "PASSED", 1, 0));
    jdbc.sql(
            """
            with legacy_user as (
              insert into app_user(username, display_name, password_hash, role, status, created_at, created_by)
              values ('fixture-legacy-inbox','Fixture legacy','fixture','ACCOUNT_USER','DISABLED',now(),'fixture')
              returning id
            )
            insert into user_notification(user_id,kind,message,created_at,recommendation_event_id)
            select u.id,'RECOMMENDATION_REVISED','Legacy receipt without a delivery time',now(),o.id
              from legacy_user u cross join recommendation_outbox o
             where o.recommendation_id = :rec and o.revision = 1
            """)
        .param("rec", recommendationId)
        .update();
    assertThat(metrics.latest(session).orElseThrow().stages())
        .anySatisfy(stage -> {
          assertThat(stage.name()).isEqualTo("EVENT_RELEASE_TO_RECOMMENDATION");
          assertThat(stage.samples()).isEqualTo(1);
          assertThat(stage.p50Ms()).isPositive();
        })
        .anySatisfy(stage -> {
          assertThat(stage.name()).isEqualTo("RECOMMENDATION_TO_INBOX");
          assertThat(stage.samples()).isZero();
          assertThat(stage.missing()).isEqualTo(1);
          assertThat(stage.p95Ms()).isNull();
        });
    jdbc.sql(
            """
            insert into app_user(username,display_name,password_hash,role,status,created_at,created_by)
            values ('fixture-actual-inbox','Fixture actual','fixture','OWNER','ACTIVE',now(),'fixture')
            """)
        .update();
    var sink = new RecommendationInboxSink(jdbc);
    sink.publish(recommendationId, 1);
    sink.publish(recommendationId, 1);
    assertThat(metrics.latest(session).orElseThrow().stages())
        .anySatisfy(stage -> {
          assertThat(stage.name()).isEqualTo("RECOMMENDATION_TO_INBOX");
          assertThat(stage.samples()).isEqualTo(1);
          assertThat(stage.missing()).isZero();
          assertThat(stage.invalid()).isZero();
          assertThat(stage.p99Ms()).isPositive();
        });

    assertThat(traces.find(java.util.UUID.fromString(late)).orElseThrow().reports()).isEmpty();

    assertThat(traces.find(java.util.UUID.fromString(late)).orElseThrow().evaluationUses())
        .isEmpty();
  }

  private String releasedEvent(long instrument, Instant releasedAt) {
    return jdbc.sql(
            """
            with source as (
              insert into market_intelligence_source_document
                (source_name, external_id, canonical_url, title, source_seen_at, source_available_at,
                 licence_name, content_hash, raw_payload, ingestion_status, ingested_at)
              values ('EVENT_FIXTURE', gen_random_uuid()::text, 'https://example.test/original',
                      'Synthetic release', :observed, :observed, 'fixture', repeat('a',64),
                      '{}', 'NORMALIZED', :observed)
              returning id
            ), event as (
              insert into market_intelligence_event
                (source_document_id, event_type, materiality, subject_name, resolution_status,
                 instrument_id, source_available_at, interpretation_status, created_at)
              select id, 'CORPORATE', 'HIGH', 'Fixture', 'RESOLVED', :instrument,
                     :observed, 'PUBLISHED', :observed from source
              returning id, trace_id
            ), verification as (
              insert into specialist_independent_verification
                (event_id, draft_version, verdict, reason, verified_at, independent_url, qualification_version)
              select id, gen_random_uuid(), 'VERIFIED', 'QUALIFIED_REFERENCE_MATCH', :released,
                     'https://example.test/independent','event-qualification' from event
              returning event_id, draft_version, independent_url, qualification_version
            ), release as (
              insert into specialist_validated_release
                (event_id, draft_version, released_at, release_mode, released_by, summary,
                 independent_url, qualification_version)
              select event_id, draft_version, :released, 'STRICT', 'fixture-owner',
                     'Validated fixture [E1].', independent_url, qualification_version from verification
              returning event_id
            )
            select trace_id::text from event join release on event.id = release.event_id
            """)
        .param("released", Timestamp.from(releasedAt))
        .param("observed", Timestamp.from(releasedAt.minusSeconds(120)))
        .param("instrument", instrument)
        .query(String.class)
        .single();
  }

  private void insertVersion() {
    jdbc.sql(
            """
            insert into strategy_version(strategy_id,version,name,description,descriptor,parameters,registered_at)
            values ('test-run','1.0.0','Test','Test fixture','{}'::jsonb,'{}'::jsonb,now())
            """)
        .update();
  }

  private long insertRun(String key) {
    return insertRun(key, "COMPLETED");
  }

  private long insertRun(String key, String status) {
    return jdbc.sql(
            """
            insert into strategy_run(strategy_id,strategy_version,session_date,status,provider,universe_scope,
              universe_count,universe_hash,data_as_of,regime_read_seq,regime_snapshot_ids,canonical_inputs,
              input_hash,idempotency_key,evaluation_count,covered_count,passed_count,partial_count,failed_count,
              not_evaluated_count,skipped_count,error_count,coverage_pct,failure_code,app_version,started_at,completed_at)
            values ('test-run','1.0.0',:session,:status,'UPSTOX','ALL_EQ',0,:hash,:session,0,'[]'::jsonb,
              '{}'::jsonb,:hash,:key,0,0,0,0,0,0,0,0,0,case when :status = 'FAILED_CLOSED' then 'TEST_FAILURE' else null end,'test',now(),now())
            returning id
            """)
        .param("session", LocalDate.of(2026, 1, 5))
        .param("hash", HASH)
        .param("status", status)
        .param("key", key)
        .query(Long.class)
        .single();
  }
}
