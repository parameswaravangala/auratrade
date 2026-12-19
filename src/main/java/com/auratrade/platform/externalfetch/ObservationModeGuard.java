package com.auratrade.platform.externalfetch;

import java.util.Arrays;
import java.util.List;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;

/**
 * Observation mode (OM-27 Phase A). Like the restricted guard, it runs as an application context
 * initializer, so an observation start with any outside switch on, or combined with another
 * profile, stops before any bean is created. It checks the resolved environment, so values from
 * Compose or the shell are checked the same way as profile files.
 */
public final class ObservationModeGuard
    implements ApplicationContextInitializer<ConfigurableApplicationContext> {

  static final String PROFILE = "observation";
  static final List<String> EXCLUSIVE = List.of("dev", "prod", "simulation", "restricted");
  static final List<String> OFF_FLAGS =
      List.of(
          "auratrade.external-fetch.enabled",
          "auratrade.jobs.enabled",
          "auratrade.marketdata.upstox.stream.enabled",
          "auratrade.marketdata.historical-identity.enabled",
          "auratrade.news.shadow-review.enabled",
          "auratrade.paper-test.enabled");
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
            "The observation profile cannot be combined with '" + other + "'");
      }
    }
    for (String flag : OFF_FLAGS) {
      if (environment.getProperty(flag, Boolean.class, false)) {
        throw new IllegalStateException(
            "Observation mode requires " + flag + "=false, but it is true");
      }
    }
    if (!environment.getProperty("auratrade.jobs.allowlist", "").isBlank()) {
      throw new IllegalStateException(
          "Observation mode requires auratrade.jobs.allowlist to be empty");
    }
    if (!environment.getProperty(FEED_ALLOWLIST, "").isBlank()) {
      throw new IllegalStateException(
          "Observation mode requires " + FEED_ALLOWLIST + " to be empty");
    }
  }
}
