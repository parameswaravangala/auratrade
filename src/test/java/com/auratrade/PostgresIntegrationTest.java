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
   * Most legacy integration fixtures truncate the instrument table. Keep regime facts append-only
   * in production while isolating those fixtures from this independent, append-only snapshot data.
   */
  @BeforeEach
  protected void clearRegimeFixturesBeforeLegacyInstrumentReset() {
    jdbc.sql("ALTER TABLE regime_snapshot DISABLE TRIGGER regime_snapshot_no_truncate").update();
    jdbc.sql("ALTER TABLE regime_fill_preview DISABLE TRIGGER regime_fill_preview_no_truncate")
        .update();
    jdbc.sql("ALTER TABLE regime_snapshot DROP CONSTRAINT regime_snapshot_index_instrument_id_fkey")
        .update();
    jdbc.sql("TRUNCATE regime_snapshot, regime_fill_preview RESTART IDENTITY").update();
  }

  @AfterEach
  protected void restoreRegimeFixtureConstraints() {
    jdbc.sql("ALTER TABLE regime_snapshot DISABLE TRIGGER regime_snapshot_no_truncate").update();
    jdbc.sql("ALTER TABLE regime_fill_preview DISABLE TRIGGER regime_fill_preview_no_truncate")
        .update();
    jdbc.sql("TRUNCATE regime_snapshot, regime_fill_preview RESTART IDENTITY").update();
    jdbc.sql(
            "ALTER TABLE regime_snapshot ADD CONSTRAINT regime_snapshot_index_instrument_id_fkey "
                + "FOREIGN KEY (index_instrument_id) REFERENCES instrument(id) ON DELETE RESTRICT")
        .update();
    jdbc.sql("ALTER TABLE regime_snapshot ENABLE TRIGGER regime_snapshot_no_truncate").update();
    jdbc.sql("ALTER TABLE regime_fill_preview ENABLE TRIGGER regime_fill_preview_no_truncate")
        .update();
  }
}
