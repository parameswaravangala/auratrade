package com.auratrade.platform.externalfetch;

import java.util.Arrays;
import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Fails startup when the restricted profile is combined with another profile, or when a restricted
 * flag is on (OM-27, review #11038). Checked from the resolved environment, so a value set by the
 * shell, Compose or .env is seen the same way as one set in a profile file.
 */
@Configuration(proxyBeanMethods = false)
class RestrictedModeGuard {

  static final String PROFILE = "restricted";
  static final List<String> EXCLUSIVE = List.of("dev", "prod", "simulation");
  static final String FETCH = "auratrade.external-fetch.enabled";
  static final String JOBS = "auratrade.jobs.enabled";
  static final String STREAM = "auratrade.marketdata.upstox.stream.enabled";

  RestrictedModeGuard(Environment environment) {
    check(environment);
  }

  /**
   * Throws IllegalStateException naming the problem. Does nothing when the profile is not active.
   */
  static void check(Environment environment) {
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
    for (String flag : List.of(FETCH, JOBS, STREAM)) {
      if (environment.getProperty(flag, Boolean.class, false)) {
        throw new IllegalStateException(
            "Restricted mode requires " + flag + "=false, but it is true");
      }
    }
  }
}
