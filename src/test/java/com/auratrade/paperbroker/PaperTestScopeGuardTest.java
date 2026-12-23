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
    env.setProperty("spring.datasource.url", PaperTestScopeGuard.PAPER_TEST_DATABASE_URL);
    env.setProperty("spring.datasource.username", PaperTestScopeGuard.PAPER_TEST_DATABASE_USER);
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

  /**
   * Only the exact disposable URL passes; the master, the dev default and near-misses are refused.
   */
  @Test
  void onlyTheExactDisposableDatabaseIsAccepted() {
    for (String url :
        new String[] {
          "jdbc:postgresql://db:5432/auratrade", // the base compose file's master service
          "jdbc:postgresql://localhost:5433/auratrade", // the dev default
          "jdbc:postgresql://paper-test-db:5432/auratrade", // master name on the disposable host
          "jdbc:postgresql://paper-test-db:5432/auratrade_paper_test_copy", // near miss
          "jdbc:postgresql://other-host:5432/auratrade_paper_test", // right name, other host
          "jdbc:postgresql://paper-test-db:5433/auratrade_paper_test", // other port
          "jdbc:postgresql://paper-test-db:5432/auratrade_paper_test?ssl=false", // extra options
          "not-a-jdbc-url"
        }) {
      var env = enabled();
      env.setProperty("spring.datasource.url", url);
      assertThatThrownBy(() -> PaperTestScopeGuard.check(env))
          .as(url)
          .hasMessageContaining("needs spring.datasource.url");
    }
  }

  @Test
  void theDisposableDatabaseIsTheOnlyAcceptedIdentity() {
    var env = enabled();
    env.setProperty("spring.datasource.url", PaperTestScopeGuard.PAPER_TEST_DATABASE_URL);
    env.setProperty("spring.datasource.username", PaperTestScopeGuard.PAPER_TEST_DATABASE_USER);
    assertThatCode(() -> PaperTestScopeGuard.check(env)).doesNotThrowAnyException();
  }

  @Test
  void anEmptyDatasourceUrlIsRefusedWhenTheScopeIsOn() {
    var env = enabled();
    env.setProperty("spring.datasource.url", "");
    assertThatThrownBy(() -> PaperTestScopeGuard.check(env))
        .hasMessageContaining("needs spring.datasource.url");
  }

  private static MockEnvironment enabled() {
    var env = new MockEnvironment();
    env.setActiveProfiles("paper-test");
    env.setProperty("auratrade.paper-test.enabled", "true");
    env.setProperty("auratrade.paper-test.account-id", "5");
    env.setProperty("auratrade.paper-test.starts-at", "2026-11-01T09:15:00+05:30");
    env.setProperty("auratrade.paper-test.ends-at", "2026-11-30T15:30:00+05:30");
    env.setProperty("auratrade.jobs.allowlist", "paper-trading-test");
    env.setProperty("spring.datasource.url", PaperTestScopeGuard.PAPER_TEST_DATABASE_URL);
    env.setProperty("spring.datasource.username", PaperTestScopeGuard.PAPER_TEST_DATABASE_USER);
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
