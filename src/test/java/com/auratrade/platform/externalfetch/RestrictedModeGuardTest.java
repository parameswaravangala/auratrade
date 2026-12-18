package com.auratrade.platform.externalfetch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

class RestrictedModeGuardTest {

  static final AtomicBoolean PROBE_CREATED = new AtomicBoolean();

  private static MockEnvironment restricted() {
    MockEnvironment env = new MockEnvironment();
    env.setActiveProfiles("restricted");
    for (String flag : RestrictedModeGuard.OFF_FLAGS) {
      env.setProperty(flag, "false");
    }
    env.setProperty(RestrictedModeGuard.FEED_ALLOWLIST, "");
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
    env.setProperty("auratrade.external-fetch.enabled", "true");
    assertThatCode(() -> RestrictedModeGuard.check(env)).doesNotThrowAnyException();
  }

  @Test
  void refusesToCombineWithDevProdOrSimulation() {
    for (String other : RestrictedModeGuard.EXCLUSIVE) {
      MockEnvironment env = restricted();
      env.setActiveProfiles("restricted", other);
      assertThatThrownBy(() -> RestrictedModeGuard.check(env))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("'" + other + "'");
    }
  }

  @Test
  void refusesWhenAnyOffFlagIsOn() {
    for (String flag : RestrictedModeGuard.OFF_FLAGS) {
      MockEnvironment env = restricted();
      env.setProperty(flag, "true");
      assertThatThrownBy(() -> RestrictedModeGuard.check(env))
          .as(flag)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(flag);
    }
  }

  @Test
  void refusesWhenFeedAllowlistIsNotEmpty() {
    MockEnvironment env = restricted();
    env.setProperty(RestrictedModeGuard.FEED_ALLOWLIST, "NSE_ACTIONS");
    assertThatThrownBy(() -> RestrictedModeGuard.check(env))
        .hasMessageContaining(RestrictedModeGuard.FEED_ALLOWLIST);
  }

  @Test
  void restrictedProfileFileSatisfiesTheGuard() throws Exception {
    List<PropertySource<?>> sources =
        new YamlPropertySourceLoader()
            .load("application-restricted", new ClassPathResource("application-restricted.yml"));
    MockEnvironment env = new MockEnvironment();
    env.setActiveProfiles("restricted");
    sources.forEach(env.getPropertySources()::addLast);

    for (String flag : RestrictedModeGuard.OFF_FLAGS) {
      assertThat(env.getProperty(flag, Boolean.class)).as(flag).isFalse();
    }
    assertThat(env.getProperty(RestrictedModeGuard.FEED_ALLOWLIST)).isEmpty();
    assertThatCode(() -> RestrictedModeGuard.check(env)).doesNotThrowAnyException();
  }

  @Test
  void refusesBeforeAnyBeanIsCreated() {
    PROBE_CREATED.set(false);
    new ApplicationContextRunner()
        .withInitializer(context -> context.getEnvironment().setActiveProfiles("restricted"))
        .withInitializer(new RestrictedModeGuard())
        .withPropertyValues("auratrade.jobs.enabled=true")
        .withUserConfiguration(Probe.class)
        .run(context -> {
          assertThat(context).hasFailed();
          assertThat(context.getStartupFailure()).hasStackTraceContaining("auratrade.jobs.enabled");
          assertThat(PROBE_CREATED).isFalse();
        });
  }

  @Configuration(proxyBeanMethods = false)
  static class Probe {
    @Bean
    String probe() {
      PROBE_CREATED.set(true);
      return "probe";
    }
  }
}
