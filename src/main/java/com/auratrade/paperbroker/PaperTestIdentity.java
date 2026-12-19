package com.auratrade.paperbroker;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

/**
 * The disposable paper-test database's identity marker (OM-27 review). The marker is one row in a
 * schema the disposable bootstrap creates ({@code scripts/security/paper-test-identity.sql}); the
 * application never creates it, and Flyway never touches it. Startup reads the row over the real
 * connection and refuses unless it matches the UUID given in the disposable configuration, and the
 * database, user, purpose and profile are the disposable ones.
 *
 * <p>The row is immutable: triggers refuse UPDATE, DELETE and TRUNCATE. The application role keeps
 * its privileges (migration V1 creates the pgvector extension, which needs superuser), so the
 * marker stops a mis-targeted start rather than a deliberate tampering with the database.
 */
public final class PaperTestIdentity {

  /** The schema and table the bootstrap creates. */
  public static final String SCHEMA = "paper_test_identity";

  public static final String PURPOSE = "PAPER_TEST_DISPOSABLE";
  public static final String PROFILE = "paper-test";

  /** The disposable database and its user (docker-compose.paper-test.yml). */
  public static final String DATABASE = "auratrade_paper_test";

  public static final String USER = "paper_test";

  /** The master database's name. Refused under every name check, even one that matches. */
  static final String MASTER_DATABASE = "auratrade";

  private PaperTestIdentity() {}

  /**
   * Throws IllegalStateException unless the marker row matches {@code expectedMarker} and the
   * connection is the expected disposable database and user. Messages name what failed, never a
   * password.
   */
  public static void verify(
      Connection connection, String expectedMarker, String expectedDatabase, String expectedUser) {
    UUID expected = parse(expectedMarker);
    if (MASTER_DATABASE.equals(expectedDatabase)
        || MASTER_DATABASE.equals(currentDatabase(connection))) {
      throw new IllegalStateException(
          "paper-test identity: the connection names the master database; refused");
    }
    try (Statement statement = connection.createStatement()) {
      try (ResultSet count = statement.executeQuery("select count(*) from " + SCHEMA + ".marker")) {
        count.next();
        if (count.getLong(1) != 1) {
          throw new IllegalStateException(
              "paper-test identity: the marker must hold exactly one row, found "
                  + count.getLong(1));
        }
      }
      try (ResultSet row =
          statement.executeQuery(
              "select marker, purpose, profile, current_database(), current_user from "
                  + SCHEMA
                  + ".marker")) {
        if (!row.next()) {
          throw new IllegalStateException("paper-test identity: the marker row is absent");
        }
        if (!expected.equals(UUID.fromString(row.getString(1)))) {
          throw new IllegalStateException(
              "paper-test identity: the marker does not match the configured marker; refused");
        }
        if (!PURPOSE.equals(row.getString(2)) || !PROFILE.equals(row.getString(3))) {
          throw new IllegalStateException(
              "paper-test identity: the marker's purpose or profile is not the paper test's");
        }
        if (!expectedDatabase.equals(row.getString(4))) {
          throw new IllegalStateException(
              "paper-test identity: the connected database is not " + expectedDatabase);
        }
        if (!expectedUser.equals(row.getString(5))) {
          throw new IllegalStateException(
              "paper-test identity: the connected user is not " + expectedUser);
        }
      }
    } catch (SQLException e) {
      throw new IllegalStateException(
          "paper-test identity: the marker cannot be read (is the disposable bootstrap run?): "
              + e.getSQLState(),
          e);
    }
  }

  private static String currentDatabase(Connection connection) {
    try (Statement statement = connection.createStatement();
        ResultSet rs = statement.executeQuery("select current_database()")) {
      rs.next();
      return rs.getString(1);
    } catch (SQLException e) {
      throw new IllegalStateException(
          "paper-test identity: the connection could not name its database: " + e.getSQLState(), e);
    }
  }

  private static UUID parse(String marker) {
    if (marker == null || marker.isBlank()) {
      throw new IllegalStateException(
          "paper-test identity: auratrade.paper-test.db-marker is not set (the disposable bootstrap"
              + " prints it)");
    }
    try {
      return UUID.fromString(marker.trim());
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException("paper-test identity: the configured marker is not a UUID");
    }
  }
}
