package com.auratrade.platform.externalfetch;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** Observation guard (OM-27 Phase A): refuses any outside switch on, and any other profile. */
class ObservationModeGuardTest {

  private static MockEnvironment observation() {
    var env = new MockEnvironment();
    env.setActiveProfiles("observation");
    env.setProperty("spring.datasource.url", ObservationModeGuard.OBSERVATION_DATABASE_URL);
    env.setProperty("spring.datasource.username", "observation");
    return env;
  }

  @Test
  void theOfflineProfileWithEverySwitchOffIsAccepted() {
    assertThatCode(() -> ObservationModeGuard.check(observation())).doesNotThrowAnyException();
  }

  @Test
  void anyOutsideSwitchTurnedOnIsRefused() {
    for (String flag : ObservationModeGuard.OFF_FLAGS) {
      var env = observation();
      env.setProperty(flag, "true");
      assertThatThrownBy(() -> ObservationModeGuard.check(env))
          .as(flag)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(flag);
    }
  }

  @Test
  void theFeedAllowlistMustBeEmpty() {
    var env = observation();
    env.setProperty("auratrade.news.feed-monitor.allowed-sources", "some-source");
    assertThatThrownBy(() -> ObservationModeGuard.check(env))
        .hasMessageContaining("allowed-sources");
  }

  @Test
  void itCannotBeCombinedWithAnotherProfile() {
    for (String other : ObservationModeGuard.EXCLUSIVE) {
      var env = observation();
      env.addActiveProfile(other);
      assertThatThrownBy(() -> ObservationModeGuard.check(env))
          .as(other)
          .hasMessageContaining("cannot be combined");
    }
  }

  @Test
  void withoutTheProfileNothingIsChecked() {
    var env = new MockEnvironment();
    env.setProperty("auratrade.jobs.enabled", "true");
    assertThatCode(() -> ObservationModeGuard.check(env)).doesNotThrowAnyException();
  }
}
