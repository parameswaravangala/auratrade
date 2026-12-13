package com.auratrade;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** Shared real Postgres (with pgvector) for integration tests. Started once per JVM. */
public abstract class PostgresIntegrationTest {

  @Autowired private JdbcClient jdbc;

  static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer(
          DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"));

  static {
    POSTGRES.start();
  }

  @DynamicPropertySource
  static void datasource(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", POSTGRES::getUsername);
    registry.add("spring.datasource.password", POSTGRES::getPassword);
  }

  /**
   * Legacy integration fixtures truncate the instrument table. Temporarily isolate append-only
   * regime and strategy history from those resets; tests that verify append-only behavior
   * explicitly re-enable the relevant triggers.
   */
  @BeforeEach
  protected void clearAppendOnlyFixturesBeforeLegacyInstrumentReset() {
    clearCoverageFixtures();
    jdbc.sql("ALTER TABLE regime_snapshot DISABLE TRIGGER regime_snapshot_no_truncate").update();
    jdbc.sql("ALTER TABLE regime_fill_preview DISABLE TRIGGER regime_fill_preview_no_truncate")
        .update();
    jdbc.sql("ALTER TABLE regime_snapshot DROP CONSTRAINT regime_snapshot_index_instrument_id_fkey")
        .update();
    jdbc.sql(
            "ALTER TABLE recommendation_market_evidence DISABLE TRIGGER recommendation_market_evidence_no_truncate")
        .update();
    jdbc.sql("ALTER TABLE recommendation DISABLE TRIGGER recommendation_no_truncate").update();
    jdbc.sql(
            "ALTER TABLE recommendation_revision DISABLE TRIGGER recommendation_revision_no_truncate")
        .update();
    jdbc.sql("ALTER TABLE strategy_version DISABLE TRIGGER strategy_version_no_truncate").update();
    jdbc.sql("ALTER TABLE strategy_run DISABLE TRIGGER strategy_run_no_truncate").update();
    jdbc.sql("ALTER TABLE intraday_run_window DISABLE TRIGGER intraday_window_no_truncate")
        .update();
    jdbc.sql(
            "ALTER TABLE intraday_evaluation_evidence DISABLE TRIGGER intraday_evidence_no_truncate")
        .update();
    jdbc.sql("ALTER TABLE strategy_evaluation DISABLE TRIGGER strategy_evaluation_no_truncate")
        .update();
    jdbc.sql(
            "ALTER TABLE strategy_evaluation DROP CONSTRAINT strategy_evaluation_instrument_id_fkey")
        .update();
    jdbc.sql("ALTER TABLE recommendation DROP CONSTRAINT recommendation_instrument_id_fkey")
        .update();
    jdbc.sql("TRUNCATE regime_snapshot, regime_fill_preview RESTART IDENTITY").update();
    jdbc.sql(
            "ALTER TABLE replay_signal_coverage DISABLE TRIGGER replay_signal_coverage_no_truncate")
        .update();
    jdbc.sql("ALTER TABLE swing_shadow_replay DISABLE TRIGGER swing_shadow_replay_no_truncate")
        .update();
    jdbc.sql("ALTER TABLE replay_signal DISABLE TRIGGER replay_signal_no_truncate").update();
    jdbc.sql("ALTER TABLE replay_plan_outcome DISABLE TRIGGER replay_plan_outcome_no_truncate")
        .update();
    jdbc.sql(
            "TRUNCATE paper_position, paper_strategy_exit, paper_strategy_authorization, user_notification, swing_shadow_replay, replay_signal_coverage, replay_signal, replay_plan_outcome, recommendation_outbox, recommendation_market_evidence, recommendation_revision, recommendation, intraday_evaluation_evidence, intraday_run_window, strategy_evaluation, strategy_run, strategy_version RESTART IDENTITY")
        .update();
  }

  @AfterEach
  protected void restoreRegimeFixtureConstraints() {
    clearCoverageFixtures();
    jdbc.sql(
            "ALTER TABLE market_intelligence_duplicate_delivery ENABLE TRIGGER market_intelligence_duplicate_delivery_no_truncate")
        .update();
    jdbc.sql(
            "ALTER TABLE official_source_expected_event ENABLE TRIGGER official_source_expected_event_no_truncate")
        .update();
    jdbc.sql("ALTER TABLE regime_snapshot DISABLE TRIGGER regime_snapshot_no_truncate").update();
    jdbc.sql("ALTER TABLE regime_fill_preview DISABLE TRIGGER regime_fill_preview_no_truncate")
        .update();
    jdbc.sql("TRUNCATE regime_snapshot, regime_fill_preview RESTART IDENTITY").update();
    jdbc.sql(
            "ALTER TABLE recommendation_market_evidence DISABLE TRIGGER recommendation_market_evidence_no_truncate")
        .update();
    jdbc.sql("ALTER TABLE recommendation DISABLE TRIGGER recommendation_no_truncate").update();
    jdbc.sql(
            "ALTER TABLE recommendation_revision DISABLE TRIGGER recommendation_revision_no_truncate")
        .update();
    jdbc.sql("ALTER TABLE strategy_version DISABLE TRIGGER strategy_version_no_truncate").update();
    jdbc.sql("ALTER TABLE strategy_run DISABLE TRIGGER strategy_run_no_truncate").update();
    jdbc.sql("ALTER TABLE intraday_run_window DISABLE TRIGGER intraday_window_no_truncate")
        .update();
    jdbc.sql(
            "ALTER TABLE intraday_evaluation_evidence DISABLE TRIGGER intraday_evidence_no_truncate")
        .update();
    jdbc.sql("ALTER TABLE strategy_evaluation DISABLE TRIGGER strategy_evaluation_no_truncate")
        .update();
    jdbc.sql(
            "ALTER TABLE replay_signal_coverage DISABLE TRIGGER replay_signal_coverage_no_truncate")
        .update();
    jdbc.sql("ALTER TABLE swing_shadow_replay DISABLE TRIGGER swing_shadow_replay_no_truncate")
        .update();
    jdbc.sql("ALTER TABLE replay_signal DISABLE TRIGGER replay_signal_no_truncate").update();
    jdbc.sql("ALTER TABLE replay_plan_outcome DISABLE TRIGGER replay_plan_outcome_no_truncate")
        .update();
    jdbc.sql(
            "TRUNCATE paper_position, paper_strategy_exit, paper_strategy_authorization, user_notification, swing_shadow_replay, replay_signal_coverage, replay_signal, replay_plan_outcome, recommendation_outbox, recommendation_market_evidence, recommendation_revision, recommendation, intraday_evaluation_evidence, intraday_run_window, strategy_evaluation, strategy_run, strategy_version RESTART IDENTITY")
        .update();
    jdbc.sql(
            "ALTER TABLE strategy_evaluation ADD CONSTRAINT strategy_evaluation_instrument_id_fkey "
                + "FOREIGN KEY (instrument_id) REFERENCES instrument(id) ON DELETE RESTRICT")
        .update();
    jdbc.sql(
            "ALTER TABLE regime_snapshot ADD CONSTRAINT regime_snapshot_index_instrument_id_fkey "
                + "FOREIGN KEY (index_instrument_id) REFERENCES instrument(id) ON DELETE RESTRICT")
        .update();
    jdbc.sql(
            "ALTER TABLE recommendation ADD CONSTRAINT recommendation_instrument_id_fkey "
                + "FOREIGN KEY (instrument_id) REFERENCES instrument(id) ON DELETE RESTRICT")
        .update();
    jdbc.sql(
            "ALTER TABLE recommendation_market_evidence ENABLE TRIGGER recommendation_market_evidence_no_truncate")
        .update();
    jdbc.sql("ALTER TABLE recommendation ENABLE TRIGGER recommendation_no_truncate").update();
    jdbc.sql("ALTER TABLE replay_signal_coverage ENABLE TRIGGER replay_signal_coverage_no_truncate")
        .update();
    jdbc.sql("ALTER TABLE swing_shadow_replay ENABLE TRIGGER swing_shadow_replay_no_truncate")
        .update();
    jdbc.sql("ALTER TABLE replay_signal ENABLE TRIGGER replay_signal_no_truncate").update();
    jdbc.sql("ALTER TABLE replay_plan_outcome ENABLE TRIGGER replay_plan_outcome_no_truncate")
        .update();
    jdbc.sql(
            "ALTER TABLE recommendation_revision ENABLE TRIGGER recommendation_revision_no_truncate")
        .update();
    jdbc.sql("ALTER TABLE regime_snapshot ENABLE TRIGGER regime_snapshot_no_truncate").update();
    jdbc.sql("ALTER TABLE regime_fill_preview ENABLE TRIGGER regime_fill_preview_no_truncate")
        .update();
    jdbc.sql("ALTER TABLE strategy_version ENABLE TRIGGER strategy_version_no_truncate").update();
    jdbc.sql("ALTER TABLE strategy_run ENABLE TRIGGER strategy_run_no_truncate").update();
    jdbc.sql("ALTER TABLE intraday_run_window ENABLE TRIGGER intraday_window_no_truncate").update();
    jdbc.sql(
            "ALTER TABLE intraday_evaluation_evidence ENABLE TRIGGER intraday_evidence_no_truncate")
        .update();
    jdbc.sql("ALTER TABLE strategy_evaluation ENABLE TRIGGER strategy_evaluation_no_truncate")
        .update();
  }

  private void clearCoverageFixtures() {
    jdbc.sql(
            "ALTER TABLE market_intelligence_duplicate_delivery DISABLE TRIGGER market_intelligence_duplicate_delivery_no_truncate")
        .update();
    jdbc.sql(
            "ALTER TABLE official_source_expected_event DISABLE TRIGGER official_source_expected_event_no_truncate")
        .update();
    jdbc.sql(
            "TRUNCATE market_intelligence_duplicate_delivery, official_source_expected_event RESTART IDENTITY")
        .update();
  }
}
