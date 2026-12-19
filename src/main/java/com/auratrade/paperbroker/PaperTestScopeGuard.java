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
    PaperTestScope.of(enabled, accountId, from, to);
    if (enabled) {
      // OM-27: the scoped run is the only job that may run, and nothing else may be allowlisted.
      String allowlist = environment.getProperty("auratrade.jobs.allowlist", "").trim();
      if (!PaperTradingJob.SCOPED_NAME.equals(allowlist)) {
        throw new IllegalStateException(
            "auratrade.paper-test.enabled=true needs auratrade.jobs.allowlist="
                + PaperTradingJob.SCOPED_NAME
                + " and no other job");
      }
    }
  }
}
