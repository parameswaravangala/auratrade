package com.auratrade.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class StrategyRunPersistenceIT extends PostgresIntegrationTest {
  private static final String HASH = "0".repeat(64);

  @Autowired JdbcClient jdbc;
  @Autowired StrategyRunRepository repository;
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
