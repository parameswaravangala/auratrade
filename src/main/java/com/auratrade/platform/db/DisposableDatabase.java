package com.auratrade.platform.db;

import org.springframework.core.env.Environment;

/**
 * Identity check for a profile that must run on one disposable database (OM-27 review P0). It runs
 * in an application context initializer, before any bean and before Flyway, so a wrong target is
 * refused before a connection or a migration. It checks the datasource and Flyway settings, which
 * are the two places an application can be pointed at a different database.
 *
 * <p>Exact matches only: no prefix, no option string and no other host, port, database name or user
 * is accepted. An absent value is refused, because the application's own default is the master
 * identity.
 */
public final class DisposableDatabase {

  private DisposableDatabase() {}

  /**
   * Throws IllegalStateException unless the datasource is exactly {@code url} with user {@code
   * user}, and any Flyway override names the same URL and user and carries no separate password.
   *
   * @param label the switch or profile being checked, used in the message (no secret values)
   */
  public static void require(Environment environment, String label, String url, String user) {
    String dsUrl = environment.getProperty("spring.datasource.url", "");
    if (!url.equals(dsUrl)) {
      throw new IllegalStateException(
          label
              + " needs spring.datasource.url="
              + url
              + " (the disposable database); any other"
              + " URL, the master, or none is refused");
    }
    String dsUser = environment.getProperty("spring.datasource.username", "");
    if (!user.equals(dsUser)) {
      throw new IllegalStateException(label + " needs spring.datasource.username=" + user);
    }
    String flywayUrl = environment.getProperty("spring.flyway.url", "");
    if (!flywayUrl.isEmpty() && !url.equals(flywayUrl)) {
      throw new IllegalStateException(
          label
              + " refuses a Flyway URL other than "
              + url
              + ": migrations must run on the"
              + " disposable database");
    }
    String flywayUser = environment.getProperty("spring.flyway.user", "");
    if (!flywayUser.isEmpty() && !user.equals(flywayUser)) {
      throw new IllegalStateException(label + " refuses a Flyway user other than " + user);
    }
    if (!environment.getProperty("spring.flyway.password", "").isEmpty()) {
      throw new IllegalStateException(
          label + " refuses a separate Flyway password: migrations use the datasource credentials");
    }
  }
}
