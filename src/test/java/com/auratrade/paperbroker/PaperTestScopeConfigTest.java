package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * The paper-test scope's startup configuration (OM-27): off by default, and an enabled scope that
 * is incomplete, inverted or malformed is refused before any bean starts work.
 */
class PaperTestScopeConfigTest {

  private final PaperTradingConfig config = new PaperTradingConfig();

  @Test
  void theDefaultConfigurationIsOff() {
    // Property defaults: enabled=false, account-id=0, from and to blank.
    assertThat(config.paperTestScope(false, 0L, "", "")).isEqualTo(PaperTestScope.OFF);
  }

  @Test
  void aDisabledScopeIgnoresWhateverElseIsSet() {
    // Off means off: stray values for a scope that is not enabled never widen or refuse anything.
    assertThat(config.paperTestScope(false, 5L, "2026-01-10", "not-a-date"))
        .isEqualTo(PaperTestScope.OFF);
  }

  @Test
  void anEnabledScopeWithoutAnAccountIsRefusedAtStartup() {
    assertThatThrownBy(() -> config.paperTestScope(true, 0L, "2026-01-10", "2026-01-12"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("account-id");
  }

  @Test
  void anEnabledScopeWithoutItsDatesIsRefusedAtStartup() {
    assertThatThrownBy(() -> config.paperTestScope(true, 5L, "", "2026-01-12"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("from and .to");
    assertThatThrownBy(() -> config.paperTestScope(true, 5L, "2026-01-10", " "))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("from and .to");
  }

  @Test
  void anInvertedOrMalformedWindowIsRefusedAtStartup() {
    assertThatThrownBy(() -> config.paperTestScope(true, 5L, "2026-01-12", "2026-01-10"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("before");
    assertThatThrownBy(() -> config.paperTestScope(true, 5L, "10/01/2026", "2026-01-12"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("ISO date");
  }

  @Test
  void aCompleteScopeIsAccepted() {
    var scope = config.paperTestScope(true, 5L, "2026-01-10", "2026-01-12");

    assertThat(scope.enabled()).isTrue();
    assertThat(scope.accountId()).isEqualTo(5L);
  }
}
