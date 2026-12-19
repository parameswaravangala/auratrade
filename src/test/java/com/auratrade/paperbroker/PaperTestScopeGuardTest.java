package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** Pre-bean validation of the paper-test scope settings (OM-27). */
class PaperTestScopeGuardTest {

  @Test
  void theDefaultEnvironmentPasses() {
    assertThatCode(() -> PaperTestScopeGuard.check(new MockEnvironment()))
        .doesNotThrowAnyException();
  }

  @Test
  void anEnabledScopeWithoutAnAccountIsRefused() {
    var env = new MockEnvironment();
    env.setActiveProfiles("paper-test");
    env.setProperty("auratrade.paper-test.enabled", "true");
    env.setProperty("auratrade.paper-test.starts-at", "2026-11-01T09:15:00+05:30");
    env.setProperty("auratrade.paper-test.ends-at", "2026-11-30T15:30:00+05:30");
    assertThatThrownBy(() -> PaperTestScopeGuard.check(env)).hasMessageContaining("account-id");
  }

  @Test
  void aStandaloneTimerOnWhileScopedIsRefused() {
    for (String worker : PaperTestScopeGuard.STANDALONE_WORKERS) {
      var env = new MockEnvironment();
      env.setActiveProfiles("paper-test");
      env.setProperty("auratrade.paper-test.enabled", "true");
      env.setProperty("auratrade.paper-test.account-id", "5");
      env.setProperty("auratrade.paper-test.starts-at", "2026-11-01T09:15:00+05:30");
      env.setProperty("auratrade.paper-test.ends-at", "2026-11-30T15:30:00+05:30");
      env.setProperty("auratrade.jobs.allowlist", "paper-trading-test");
      env.setProperty(worker, "true");
      assertThatThrownBy(() -> PaperTestScopeGuard.check(env))
          .as(worker)
          .hasMessageContaining(worker + "=false");
    }
  }

  @Test
  void aCompleteEnabledScopePasses() {
    var env = new MockEnvironment();
    env.setActiveProfiles("paper-test");
    env.setProperty("auratrade.paper-test.enabled", "true");
    env.setProperty("auratrade.paper-test.account-id", "5");
    env.setProperty("auratrade.paper-test.starts-at", "2026-11-01T09:15:00+05:30");
    env.setProperty("auratrade.paper-test.ends-at", "2026-11-30T15:30:00+05:30");
    env.setProperty("auratrade.jobs.allowlist", "paper-trading-test");
    assertThatCode(() -> PaperTestScopeGuard.check(env)).doesNotThrowAnyException();
  }

  @Test
  void anEnabledScopeWithoutTheJobAllowlistIsRefused() {
    var env = new MockEnvironment();
    env.setActiveProfiles("paper-test");
    env.setProperty("auratrade.paper-test.enabled", "true");
    env.setProperty("auratrade.paper-test.account-id", "5");
    env.setProperty("auratrade.paper-test.starts-at", "2026-11-01T09:15:00+05:30");
    env.setProperty("auratrade.paper-test.ends-at", "2026-11-30T15:30:00+05:30");
    assertThatThrownBy(() -> PaperTestScopeGuard.check(env))
        .hasMessageContaining("auratrade.jobs.allowlist=paper-trading-test");
    env.setProperty("auratrade.jobs.allowlist", "paper-trading-test,eod-candles");
    assertThatThrownBy(() -> PaperTestScopeGuard.check(env))
        .hasMessageContaining("and no other job");
  }

  private static MockEnvironment enabled() {
    var env = new MockEnvironment();
    env.setActiveProfiles("paper-test");
    env.setProperty("auratrade.paper-test.enabled", "true");
    env.setProperty("auratrade.paper-test.account-id", "5");
    env.setProperty("auratrade.paper-test.starts-at", "2026-11-01T09:15:00+05:30");
    env.setProperty("auratrade.paper-test.ends-at", "2026-11-30T15:30:00+05:30");
    env.setProperty("auratrade.jobs.allowlist", "paper-trading-test");
    return env;
  }

  @Test
  void theScopeNeedsTheDedicatedProfile() {
    var env = enabled();
    env.setActiveProfiles("dev");
    assertThatThrownBy(() -> PaperTestScopeGuard.check(env))
        .hasMessageContaining("needs the paper-test profile");
  }

  @Test
  void theScopeRefusesToBeCombinedWithAnotherProfile() {
    var env = enabled();
    env.setActiveProfiles("paper-test", "observation");
    assertThatThrownBy(() -> PaperTestScopeGuard.check(env))
        .hasMessageContaining("cannot be combined with 'observation'");
  }

  @Test
  void anOutsideSwitchOnWhileScopedIsRefused() {
    for (String flag : PaperTestScopeGuard.OUTSIDE_FLAGS) {
      var env = enabled();
      env.setProperty(flag, "true");
      assertThatThrownBy(() -> PaperTestScopeGuard.check(env)).hasMessageContaining(flag);
    }
  }

  @Test
  void theProfileWithTheScopeOffIsRefused() {
    var env = new MockEnvironment();
    env.setActiveProfiles("paper-test");
    assertThatThrownBy(() -> PaperTestScopeGuard.check(env))
        .hasMessageContaining("needs auratrade.paper-test.enabled=true");
  }
}
