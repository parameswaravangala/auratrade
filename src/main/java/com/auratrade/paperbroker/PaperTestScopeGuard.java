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
   * Standalone timers that run outside the job runner (their own @Scheduled, gated by their own
   * switch). None of them is part of the paper test, so the scope refuses to start while any is on.
   */
  /** Outside switches that must be off while the scope is on (no provider, feed or import). */
  static final java.util.List<String> OUTSIDE_FLAGS =
      java.util.List.of(
          "auratrade.external-fetch.enabled",
          "auratrade.marketdata.upstox.stream.enabled",
          "auratrade.marketdata.historical-identity.enabled",
          "auratrade.news.shadow-review.enabled");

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
          "the paper-test profile needs auratrade.paper-test.enabled=true (scope off is not allowed in that profile)");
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
      // OM-27 (review P0): the paper-test app never runs on the master database identity (host
      // "db",
      // database "auratrade", the dev and restricted stack's). Checked only when a datasource URL
      // is
      // present; the application always has one (application.yml supplies a default).
      String url = environment.getProperty("spring.datasource.url", "");
      if (!url.isEmpty() && isMasterOrUnverifiable(url)) {
        throw new IllegalStateException(
            "The paper-test profile refuses the master database identity (host 'db' or database"
                + " 'auratrade', or a URL it cannot read). Point DB_URL at the disposable"
                + " paper-test database.");
      }
    }
  }

  private static final java.util.regex.Pattern PG_URL =
      java.util.regex.Pattern.compile("^jdbc:postgresql://([^/:?]+)(?::\\d+)?/([^/?]+)");

  /** True for the master identity, and for any URL this check cannot read (fail closed). */
  static boolean isMasterOrUnverifiable(String url) {
    java.util.regex.Matcher m = PG_URL.matcher(url);
    if (!m.find()) {
      return true;
    }
    return "db".equals(m.group(1)) || "auratrade".equals(m.group(2));
  }
}
