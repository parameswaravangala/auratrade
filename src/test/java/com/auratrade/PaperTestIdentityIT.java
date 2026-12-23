package com.auratrade;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.paperbroker.PaperTestIdentity;
import com.auratrade.paperbroker.PaperTestIdentityGuard;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The paper-test identity marker against a real database (OM-27 review). The bootstrap SQL is the
 * file the operator runs, so the test proves that file: the row is read, a wrong marker, a missing
 * marker, a master name and a wrong user are refused, and the row cannot be changed.
 */
class PaperTestIdentityIT {

  private static final PostgreSQLContainer POSTGRES = PostgresIntegrationTest.POSTGRES;

  private String marker;

  @BeforeEach
  void installMarker() throws Exception {
    try (Connection c = connection();
        Statement s = c.createStatement()) {
      s.execute("DROP SCHEMA IF EXISTS paper_test_identity CASCADE");
      // The bootstrap grants to the disposable role, which exists in compose and is created here.
      s.execute(
          "DO $$ BEGIN IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'paper_test')"
              + " THEN CREATE ROLE paper_test; END IF; END $$");
      s.execute(Files.readString(Path.of("scripts/security/paper-test-identity.sql")));
    }
    marker = UUID.randomUUID().toString();
    try (Connection c = connection();
        PreparedStatement p =
            c.prepareStatement(
                "INSERT INTO paper_test_identity.marker (id, marker) VALUES (1, ?::uuid)")) {
      p.setString(1, marker);
      p.executeUpdate();
    }
  }

  @Test
  void theMatchingMarkerForTheExpectedDatabaseAndUserIsAccepted() throws Exception {
    try (Connection c = connection()) {
      assertThatCode(() ->
              PaperTestIdentity.verify(
                  c, marker, POSTGRES.getDatabaseName(), POSTGRES.getUsername()))
          .doesNotThrowAnyException();
    }
  }

  @Test
  void aWrongMarkerIsRefused() throws Exception {
    assertRefused(
        UUID.randomUUID().toString(),
        POSTGRES.getDatabaseName(),
        POSTGRES.getUsername(),
        "does not match");
  }

  @Test
  void aMalformedMarkerIsRefused() throws Exception {
    assertRefused("not-a-uuid", POSTGRES.getDatabaseName(), POSTGRES.getUsername(), "not a UUID");
  }

  @Test
  void aBlankMarkerIsRefusedAsNotSet() throws Exception {
    assertRefused("  ", POSTGRES.getDatabaseName(), POSTGRES.getUsername(), "is not set");
  }

  @Test
  void aDatabaseOtherThanTheExpectedOneIsRefused() throws Exception {
    assertRefused(marker, "some_other_database", POSTGRES.getUsername(), "not some_other_database");
  }

  @Test
  void aUserOtherThanTheExpectedOneIsRefused() throws Exception {
    assertRefused(marker, POSTGRES.getDatabaseName(), "some_other_user", "not some_other_user");
  }

  @Test
  void theMasterDatabaseNameIsRefusedEvenWhenItMatches() throws Exception {
    assertRefused(marker, "auratrade", POSTGRES.getUsername(), "master database");
  }

  @Test
  void aMissingMarkerSchemaIsRefusedNotIgnored() throws Exception {
    try (Connection c = connection();
        Statement s = c.createStatement()) {
      s.execute("DROP SCHEMA paper_test_identity CASCADE");
    }
    assertRefused(marker, POSTGRES.getDatabaseName(), POSTGRES.getUsername(), "cannot be read");
  }

  @Test
  void theMarkerRowCannotBeUpdated() throws Exception {
    try (Connection c = connection();
        Statement s = c.createStatement()) {
      assertThatThrownBy(() ->
              s.executeUpdate("UPDATE paper_test_identity.marker SET marker = gen_random_uuid()"))
          .hasMessageContaining("immutable");
    }
  }

  @Test
  void theMarkerRowCannotBeDeleted() throws Exception {
    try (Connection c = connection();
        Statement s = c.createStatement()) {
      assertThatThrownBy(() -> s.executeUpdate("DELETE FROM paper_test_identity.marker"))
          .hasMessageContaining("immutable");
    }
  }

  @Test
  void theMarkerTableCannotBeTruncated() throws Exception {
    try (Connection c = connection();
        Statement s = c.createStatement()) {
      assertThatThrownBy(() -> s.execute("TRUNCATE paper_test_identity.marker"))
          .hasMessageContaining("immutable");
    }
    assertThat(markerCount()).as("the row survives a refused truncate").isEqualTo(1);
  }

  @Test
  void theStartupGuardDoesNothingWhenThePaperTestScopeIsOff() {
    var environment =
        new MockEnvironment()
            .withProperty("spring.datasource.url", "jdbc:postgresql://127.0.0.1:1/unreachable");
    assertThatCode(() -> PaperTestIdentityGuard.check(environment)).doesNotThrowAnyException();
  }

  @Test
  void theStartupGuardRefusesWhenTheDatabaseCannotBeReachedAndNeverNamesThePassword() {
    var environment =
        new MockEnvironment()
            .withProperty("auratrade.paper-test.enabled", "true")
            .withProperty("auratrade.paper-test.db-marker", marker)
            .withProperty(
                "spring.datasource.url",
                "jdbc:postgresql://127.0.0.1:1/unreachable?connectTimeout=2")
            .withProperty("spring.datasource.username", "paper_test")
            .withProperty("spring.datasource.password", "very-secret-value");
    environment.setActiveProfiles("paper-test");
    assertThatThrownBy(() -> PaperTestIdentityGuard.check(environment))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("cannot connect")
        .satisfies(e -> assertThat(e.getMessage()).doesNotContain("very-secret-value"));
  }

  private void assertRefused(String m, String database, String user, String messagePart)
      throws Exception {
    try (Connection c = connection()) {
      assertThatThrownBy(() -> PaperTestIdentity.verify(c, m, database, user))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(messagePart);
    }
  }

  private long markerCount() throws SQLException {
    try (Connection c = connection();
        Statement s = c.createStatement();
        var rs = s.executeQuery("SELECT count(*) FROM paper_test_identity.marker")) {
      rs.next();
      return rs.getLong(1);
    }
  }

  private static Connection connection() throws SQLException {
    return DriverManager.getConnection(
        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
  }
}
