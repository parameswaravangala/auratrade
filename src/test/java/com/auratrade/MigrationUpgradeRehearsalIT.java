package com.auratrade;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * OM-27 review P0: the V84 to V90 upgrade, rehearsed on a fresh, disposable database. It never
 * touches the master. The rehearsal migrates to V84, writes a row that exists at that version,
 * upgrades to the latest migration, and checks that the row survives and the paper-test tables
 * arrive. Flyway is forward-only; a rollback is a restore from the pre-upgrade copy, not a down
 * migration, which this rehearsal does not test.
 *
 * <p>Uses its own container, not the shared one, so the other suites' schema is never affected.
 */
class MigrationUpgradeRehearsalIT {

  @Test
  void theV84DatabaseUpgradesToTheLatestMigrationAndKeepsItsRows() throws Exception {
    try (var pg =
        new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:pg17")
                .asCompatibleSubstituteFor("postgres"))) {
      pg.start();

      migrateTo(pg, "84");
      try (Connection c = connection(pg)) {
        assertThat(scalar(c, "select to_regclass('public.paper_test_eligibility') is null"))
            .as("the V87 table is absent at V84")
            .isEqualTo("t");
        insertAccountAtV84(c);
      }

      Flyway.configure()
          .dataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword())
          .load()
          .migrate();

      try (Connection c = connection(pg)) {
        // version is text, so the newest migration is the last one installed, not max(version).
        assertThat(
                scalar(
                    c,
                    "select version from flyway_schema_history where success"
                        + " order by installed_rank desc limit 1"))
            .as("the latest migration is applied")
            .isEqualTo("102");
        assertThat(
                scalar(
                    c,
                    "select settings->>'enabled' from workspace_config_revision"
                        + " where scope = 'live-prices'"))
            .as("live prices stay on after the upgrade")
            .isEqualTo("true");
        assertThat(scalar(c, "select to_regclass('public.omega_self_review') is not null"))
            .isEqualTo("t");
        assertThat(scalar(c, "select to_regclass('public.paper_stop_alert') is not null"))
            .isEqualTo("t");
        assertThat(scalar(c, "select to_regclass('public.paper_test_eligibility') is not null"))
            .isEqualTo("t");
        assertThat(
                scalar(
                    c,
                    "select to_regclass('public.paper_test_eligibility_revocation') is not null"))
            .isEqualTo("t");
        assertThat(scalar(c, "select name from paper_account where id = 9001"))
            .as("the row written at V84 survives the upgrade")
            .isEqualTo("rehearsal");
      }
    }
  }

  /** The same classpath migrations the application runs, stopping at {@code target}. */
  private static void migrateTo(PostgreSQLContainer pg, String target) {
    Flyway.configure()
        .dataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword())
        .target(MigrationVersion.fromVersion(target))
        .load()
        .migrate();
  }

  private static Connection connection(PostgreSQLContainer pg) throws Exception {
    return DriverManager.getConnection(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
  }

  private static String scalar(Connection c, String sql) throws Exception {
    try (Statement s = c.createStatement();
        ResultSet rs = s.executeQuery(sql)) {
      assertThat(rs.next()).as(sql).isTrue();
      return rs.getString(1);
    }
  }

  private static void insertAccountAtV84(Connection c) throws Exception {
    try (Statement s = c.createStatement()) {
      s.executeUpdate(
          """
          INSERT INTO paper_account (id, name, screen, initial_capital, cash, max_positions,
              risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
              slippage_bps, go_live_criteria, started_on, created_at, status)
          VALUES (9001, 'rehearsal', '52w-high-breakout', 1000000, 1000000, 10, 0.01, 0.2, 3, 120,
              false, 5, 'rehearsal only', '2020-01-01', now(), 'ACTIVE')
          """);
    }
  }
}
