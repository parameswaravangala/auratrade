package com.auratrade.marketdata;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * Refuses an OM-27 rehearsal unless it is aimed at a scratch database and the scratch database is
 * in the state the launcher built. Both rehearsal tests call {@link #check} from a static block,
 * which runs when JUnit loads the class: before any Spring context, migration or write.
 *
 * <p>The datasource URL is a constant that each test also passes to {@code @SpringBootTest}, so the
 * context cannot use another one. The login comes from {@code OM27_DB_USER} and {@code
 * OM27_DB_PASSWORD}, and the guard requires that user to be the dedicated rehearsal role. A {@code
 * spring.datasource.url} system property or a differing {@code SPRING_DATASOURCE_URL} variable is
 * refused, so no other source can redirect the run.
 */
final class Om27RehearsalGuard {

  /** The dedicated scratch role. It owns the scratch databases and nothing else. */
  static final String ROLE = "om27_rehearsal";

  /** Scratch PostgreSQL on loopback, port 5444. Never the dev (5433) or master database. */
  static final String ISOLATED_URL = "jdbc:postgresql://localhost:5444/auratrade_om27_rehearsal";

  static final String RESTORED_URL = "jdbc:postgresql://localhost:5444/auratrade_om27_v78";

  private static final String PORT = "5444";

  /** One expected value of a baseline query. */
  record Check(String sql, String expected, String what) {}

  private Om27RehearsalGuard() {}

  /**
   * Refuses unless the URL is the given scratch URL, the connected role is {@link #ROLE}, the
   * server port is 5444, the database has the sentinel token and every baseline check holds.
   */
  static void check(String url, String expectedDatabase, List<Check> baseline) throws SQLException {
    if (!url.equals(ISOLATED_URL) && !url.equals(RESTORED_URL)) {
      throw new SQLException("datasource is not a rehearsal scratch URL");
    }
    if (!url.endsWith("/" + expectedDatabase)) {
      throw new SQLException("datasource does not name " + expectedDatabase);
    }
    if (System.getProperty("spring.datasource.url") != null) {
      throw new SQLException("spring.datasource.url is set as a system property; refused");
    }
    String env = System.getenv("SPRING_DATASOURCE_URL");
    if (env != null && !env.isBlank() && !env.equals(url)) {
      throw new SQLException("SPRING_DATASOURCE_URL differs from the rehearsal URL; refused");
    }
    String user = requireEnv("OM27_DB_USER");
    if (!ROLE.equals(user)) {
      throw new SQLException("OM27_DB_USER is not the dedicated rehearsal role");
    }
    try (Connection c = DriverManager.getConnection(url, user, requireEnv("OM27_DB_PASSWORD"))) {
      expectOne(c, "select current_user", ROLE, "connected role");
      expectOne(c, "select inet_server_port()::text", PORT, "server port");
      expectOne(c, "select current_database()", expectedDatabase, "database name");
      expectOne(
          c,
          "select token from om27_rehearsal_sentinel where id = 1",
          requireEnv("OM27_SENTINEL"),
          "sentinel token");
      for (Check check : baseline) {
        expectOne(c, check.sql(), check.expected(), check.what());
      }
    }
  }

  static String requireEnv(String name) throws SQLException {
    String value = System.getenv(name);
    if (value == null || value.isBlank()) {
      throw new SQLException("missing " + name);
    }
    return value;
  }

  private static void expectOne(Connection c, String sql, String expected, String what)
      throws SQLException {
    try (Statement s = c.createStatement();
        ResultSet rs = s.executeQuery(sql)) {
      if (!rs.next() || !expected.equals(rs.getString(1)) || rs.next()) {
        throw new SQLException(what + " is not " + expected);
      }
    }
  }
}
