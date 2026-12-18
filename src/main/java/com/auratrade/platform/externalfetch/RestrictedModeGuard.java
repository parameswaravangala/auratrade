package com.auratrade.platform.externalfetch;

import java.util.Arrays;
import java.util.List;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;

/**
 * Restricted mode (OM-27, reviews #11036 and #11038). Runs as an application context initializer,
 * like the simulation guard, so it refuses to start before any bean (including any job, feed or
 * outbound client) is created. It reads the resolved environment, so values from the shell, Compose
 * or .env are checked the same way as profile files.
 */
public final class RestrictedModeGuard
    implements ApplicationContextInitializer<ConfigurableApplicationContext> {

  static final String PROFILE = "restricted";
  static final List<String> EXCLUSIVE = List.of("dev", "prod", "simulation");
  static final List<String> OFF_FLAGS =
      List.of(
          "auratrade.external-fetch.enabled",
          "auratrade.jobs.enabled",
          "auratrade.marketdata.upstox.stream.enabled",
          "auratrade.marketdata.historical-identity.enabled",
          "auratrade.news.shadow-review.enabled");
  static final String FEED_ALLOWLIST = "auratrade.news.feed-monitor.allowed-sources";

  @Override
  public void initialize(ConfigurableApplicationContext context) {
    check(context.getEnvironment());
  }

  /** Throws IllegalStateException naming the first problem. Does nothing without the profile. */
  public static void check(Environment environment) {
    List<String> active = Arrays.asList(environment.getActiveProfiles());
    if (!active.contains(PROFILE)) {
      return;
    }
    for (String other : EXCLUSIVE) {
      if (active.contains(other)) {
        throw new IllegalStateException(
            "The restricted profile cannot be combined with '" + other + "'");
      }
    }
    for (String flag : OFF_FLAGS) {
      if (environment.getProperty(flag, Boolean.class, false)) {
        throw new IllegalStateException(
            "Restricted mode requires " + flag + "=false, but it is true");
      }
    }
    String allowed = environment.getProperty(FEED_ALLOWLIST, "");
    if (!allowed.isBlank()) {
      throw new IllegalStateException(
          "Restricted mode requires " + FEED_ALLOWLIST + " to be empty");
    }
  }
}
