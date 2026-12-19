package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/**
 * OM-27: the paper-test profile starts only with exact instants (IST, with an offset). A date-only
 * window is refused, and dates given beside the instants must agree with them.
 */
class PaperTestScopeInstantStartupTest {

  private static final String STARTS = "2026-12-21T09:15:00+05:30";
  private static final String ENDS = "2026-12-21T15:30:00+05:30";

  /** The environment the compose file produces for a valid paper-test start. */
  private static MockEnvironment valid() {
    var env = new MockEnvironment();
    env.setActiveProfiles("paper-test");
    env.setProperty("auratrade.paper-test.enabled", "true");
    env.setProperty("auratrade.paper-test.account-id", "987654327");
    env.setProperty("auratrade.jobs.allowlist", PaperTradingJob.SCOPED_NAME);
    env.setProperty("auratrade.paper-test.starts-at", STARTS);
    env.setProperty("auratrade.paper-test.ends-at", ENDS);
    env.setProperty("spring.datasource.url", PaperTestScopeGuard.PAPER_TEST_DATABASE_URL);
    env.setProperty("spring.datasource.username", PaperTestScopeGuard.PAPER_TEST_DATABASE_USER);
    return env;
  }

  @Test
  void theExactInstantsStartTheProfile() {
    assertThatCode(() -> PaperTestScopeGuard.check(valid())).doesNotThrowAnyException();
  }

  @Test
  void aDateOnlyWindowIsRefusedInTheProfile() {
    var env = valid();
    env.setProperty("auratrade.paper-test.starts-at", "");
    env.setProperty("auratrade.paper-test.ends-at", "");
    env.setProperty("auratrade.paper-test.from", "2026-12-21");
    env.setProperty("auratrade.paper-test.to", "2026-12-21");

    assertThatThrownBy(() -> PaperTestScopeGuard.check(env))
        .hasMessageContaining("date-only window is refused");
  }

  @Test
  void aMissingEndInstantIsRefused() {
    var env = valid();
    env.setProperty("auratrade.paper-test.ends-at", "");

    assertThatThrownBy(() -> PaperTestScopeGuard.check(env))
        .hasMessageContaining("starts-at and ends-at");
  }

  @Test
  void datesThatContradictTheInstantsAreRefused() {
    var env = valid();
    env.setProperty("auratrade.paper-test.from", "2026-12-20");
    env.setProperty("auratrade.paper-test.to", "2026-12-21");

    assertThatThrownBy(() -> PaperTestScopeGuard.check(env)).hasMessageContaining("conflict");
  }

  @Test
  void datesThatAgreeWithTheInstantsAreAccepted() {
    var env = valid();
    env.setProperty("auratrade.paper-test.from", "2026-12-21");
    env.setProperty("auratrade.paper-test.to", "2026-12-21");

    assertThatCode(() -> PaperTestScopeGuard.check(env)).doesNotThrowAnyException();
  }
}
