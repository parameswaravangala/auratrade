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
                    "truncate paper_position, paper_strategy_exit, paper_strategy_authorization, user_notification, strategy_evaluation, recommendation_revision, recommendation_market_evidence, recommendation_outbox, intraday_evaluation_evidence")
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
            values ('test-run','1.0.0',:session,:status,'upstox','ALL_EQ',0,:hash,:session,0,'[]'::jsonb,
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
