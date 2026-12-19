package com.auratrade.paperbroker;

import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;

/**
 * Validates the paper-test scope settings before any bean (and before Flyway) runs (OM-27). An
 * enabled scope without a valid account and window stops startup here, so no database or job is
 * touched on a misconfigured start.
 */
public final class PaperTestScopeGuard
    implements ApplicationContextInitializer<ConfigurableApplicationContext> {

  /**
   * The only datasource the paper-test profile accepts: the disposable database service
   * (docker-compose.paper-test.yml, service paper-test-db). Exact match, no options, no other host,
   * port or database name. The master (host db, database auratrade) and the dev default are
   * refused.
   */
  public static final String PAPER_TEST_DATABASE_URL =
      "jdbc:postgresql://paper-test-db:5432/auratrade_paper_test";

  /** Outside switches that must be off while the scope is on (no provider, feed or import). */
  static final java.util.List<String> OUTSIDE_FLAGS =
      java.util.List.of(
          "auratrade.external-fetch.enabled",
          "auratrade.marketdata.upstox.stream.enabled",
          "auratrade.marketdata.historical-identity.enabled",
          "auratrade.news.shadow-review.enabled");

  /**
   * Standalone timers that run outside the job runner (their own @Scheduled, gated by their own
   * switch). None of them is part of the paper test, so the scope refuses to start while any is on.
   */
  static final java.util.List<String> STANDALONE_WORKERS =
      java.util.List.of(
          "auratrade.news.upstox.polling-enabled",
          "auratrade.news.exchange-poll.enabled",
          "auratrade.intelligence.intraday.enabled",
          "auratrade.intelligence.recommendation-alerts.enabled",
          "auratrade.intelligence.swing.enabled");

  @Override
  public void initialize(ConfigurableApplicationContext context) {
    check(context.getEnvironment());
  }

  /** Throws IllegalStateException when the scope is enabled and incomplete or malformed. */
  public static void check(Environment environment) {
    boolean enabled = environment.getProperty("auratrade.paper-test.enabled", Boolean.class, false);
    long accountId = environment.getProperty("auratrade.paper-test.account-id", Long.class, 0L);
    String from = environment.getProperty("auratrade.paper-test.from", "");
    String to = environment.getProperty("auratrade.paper-test.to", "");
    String startsAt = environment.getProperty("auratrade.paper-test.starts-at", "");
    String endsAt = environment.getProperty("auratrade.paper-test.ends-at", "");
    PaperTestScope.of(enabled, accountId, from, to, startsAt, endsAt);
    // OM-27: the deployable profile takes exact instants only. A date-only window is refused, and
    // dates given beside the instants must agree with them (no conflicting inputs).
    if (enabled
        && java.util.Arrays.asList(environment.getActiveProfiles()).contains("paper-test")) {
      if (startsAt.isBlank() || endsAt.isBlank()) {
        throw new IllegalStateException(
            "the paper-test profile needs auratrade.paper-test.starts-at and .ends-at (exact"
                + " instants with an offset); a date-only window is refused");
      }
      PaperTestScope derived = PaperTestScope.of(enabled, accountId, from, to, startsAt, endsAt);
      if ((!from.isBlank() && !from.equals(derived.from().toString()))
          || (!to.isBlank() && !to.equals(derived.to().toString()))) {
        throw new IllegalStateException(
            "auratrade.paper-test.from and .to conflict with starts-at and ends-at (IST "
                + derived.from()
                + " to "
                + derived.to()
                + ")");
      }
    }
    // OM-27: the dedicated profile alone, with the scope off, is refused too (no half-configured
    // run).
    if (!enabled
        && java.util.Arrays.asList(environment.getActiveProfiles()).contains("paper-test")) {
      throw new IllegalStateException(
          "the paper-test profile needs auratrade.paper-test.enabled=true (scope off is not allowed"
              + " in that profile)");
    }
    if (enabled) {
      // OM-27: the scoped run is the only job that may run, and nothing else may be allowlisted.
      String allowlist = environment.getProperty("auratrade.jobs.allowlist", "").trim();
      if (!PaperTradingJob.SCOPED_NAME.equals(allowlist)) {
        throw new IllegalStateException(
            "auratrade.paper-test.enabled=true needs auratrade.jobs.allowlist="
                + PaperTradingJob.SCOPED_NAME
                + " and no other job");
      }
      for (String worker : STANDALONE_WORKERS) {
        if (environment.getProperty(worker, Boolean.class, false)) {
          throw new IllegalStateException(
              "auratrade.paper-test.enabled=true needs " + worker + "=false");
        }
      }
      // Profile exclusivity and outside switches are enforced here, not only by the compose file.
      java.util.List<String> active = java.util.Arrays.asList(environment.getActiveProfiles());
      if (!active.contains("paper-test")) {
        throw new IllegalStateException(
            "auratrade.paper-test.enabled=true needs the paper-test profile");
      }
      for (String other :
          java.util.List.of("dev", "prod", "simulation", "restricted", "observation")) {
        if (active.contains(other)) {
          throw new IllegalStateException(
              "The paper-test profile cannot be combined with '" + other + "'");
        }
      }
      for (String flag : OUTSIDE_FLAGS) {
        if (environment.getProperty(flag, Boolean.class, false)) {
          throw new IllegalStateException(
              "auratrade.paper-test.enabled=true needs " + flag + "=false");
        }
      }
      // OM-27 (review P0): the datasource must be the disposable database, exactly. An absent or
      // empty URL is refused too: the application's own default is the master identity.
      String url = environment.getProperty("spring.datasource.url", "");
      if (!PAPER_TEST_DATABASE_URL.equals(url)) {
        throw new IllegalStateException(
            "auratrade.paper-test.enabled=true needs spring.datasource.url="
                + PAPER_TEST_DATABASE_URL
                + " (the disposable paper-test database); any other URL, the master or none is"
                + " refused");
      }
    }
  }
}
