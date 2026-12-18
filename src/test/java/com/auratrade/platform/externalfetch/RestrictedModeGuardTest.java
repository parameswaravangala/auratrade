package com.auratrade.platform.externalfetch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

class RestrictedModeGuardTest {

  private static MockEnvironment restricted() {
    MockEnvironment env = new MockEnvironment();
    env.setActiveProfiles("restricted");
    env.setProperty(RestrictedModeGuard.FETCH, "false");
    env.setProperty(RestrictedModeGuard.JOBS, "false");
    env.setProperty(RestrictedModeGuard.STREAM, "false");
    return env;
  }

  @Test
  void passesWhenRestrictedAndEverythingIsOff() {
    assertThatCode(() -> RestrictedModeGuard.check(restricted())).doesNotThrowAnyException();
  }

  @Test
  void doesNothingWithoutTheRestrictedProfile() {
    MockEnvironment env = new MockEnvironment();
    env.setActiveProfiles("dev");
    env.setProperty(RestrictedModeGuard.FETCH, "true");
    assertThatCode(() -> RestrictedModeGuard.check(env)).doesNotThrowAnyException();
  }

  @Test
  void refusesToCombineWithDevProdOrSimulation() {
    for (String other : List.of("dev", "prod", "simulation")) {
      MockEnvironment env = restricted();
      env.setActiveProfiles("restricted", other);
      assertThatThrownBy(() -> RestrictedModeGuard.check(env))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("'" + other + "'");
    }
  }

  @Test
  void refusesWhenExternalFetchIsOn() {
    MockEnvironment env = restricted();
    env.setProperty(RestrictedModeGuard.FETCH, "true");
    assertThatThrownBy(() -> RestrictedModeGuard.check(env))
        .hasMessageContaining(RestrictedModeGuard.FETCH);
  }

  @Test
  void refusesWhenJobsOrLiveFeedAreOn() {
    MockEnvironment jobs = restricted();
    jobs.setProperty(RestrictedModeGuard.JOBS, "true");
    assertThatThrownBy(() -> RestrictedModeGuard.check(jobs))
        .hasMessageContaining(RestrictedModeGuard.JOBS);

    MockEnvironment stream = restricted();
    stream.setProperty(RestrictedModeGuard.STREAM, "true");
    assertThatThrownBy(() -> RestrictedModeGuard.check(stream))
        .hasMessageContaining(RestrictedModeGuard.STREAM);
  }

  @Test
  void restrictedProfileFileSetsEveryFlagOff() throws Exception {
    List<PropertySource<?>> sources =
        new YamlPropertySourceLoader()
            .load("application-restricted", new ClassPathResource("application-restricted.yml"));
    MockEnvironment env = new MockEnvironment();
    env.setActiveProfiles("restricted");
    sources.forEach(env.getPropertySources()::addLast);

    assertThat(env.getProperty(RestrictedModeGuard.FETCH, Boolean.class)).isFalse();
    assertThat(env.getProperty(RestrictedModeGuard.JOBS, Boolean.class)).isFalse();
    assertThat(env.getProperty(RestrictedModeGuard.STREAM, Boolean.class)).isFalse();
    assertThatCode(() -> RestrictedModeGuard.check(env)).doesNotThrowAnyException();
  }
}
