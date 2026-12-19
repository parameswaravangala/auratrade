package com.auratrade.paperbroker;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;

/**
 * Checks the disposable database's identity marker before any bean and before Flyway (OM-27
 * review). Runs only for an enabled paper-test scope, so every other profile is unchanged. It opens
 * one connection with the configured datasource settings, so a wrong database, user or marker stops
 * startup before a migration or a job can touch it.
 */
public final class PaperTestIdentityGuard
    implements ApplicationContextInitializer<ConfigurableApplicationContext> {

  @Override
  public void initialize(ConfigurableApplicationContext context) {
    check(context.getEnvironment());
  }

  /** Throws IllegalStateException when the identity cannot be verified. */
  public static void check(Environment environment) {
    boolean enabled = environment.getProperty("auratrade.paper-test.enabled", Boolean.class, false);
    if (!enabled
        || !Arrays.asList(environment.getActiveProfiles()).contains(PaperTestIdentity.PROFILE)) {
      return;
    }
    String marker = environment.getProperty("auratrade.paper-test.db-marker", "");
    String url = environment.getProperty("spring.datasource.url", "");
    String user = environment.getProperty("spring.datasource.username", "");
    String password = environment.getProperty("spring.datasource.password", "");
    try (Connection connection = DriverManager.getConnection(url, user, password)) {
      PaperTestIdentity.verify(
          connection, marker, PaperTestIdentity.DATABASE, PaperTestIdentity.USER);
    } catch (SQLException e) {
      throw new IllegalStateException(
          "paper-test identity: cannot connect to verify the marker: " + e.getSQLState(), e);
    }
  }
}
