package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Unit tests for the paper-test scope guard (OM-27): refuses only what the scope excludes. */
class PaperScopeGuardTest {

  private static final PaperTestScope SCOPED =
      PaperTestScope.of(true, 5L, "2026-01-10", "2026-01-12");

  @Test
  void scopeOff_refusesNothing() {
    var guard = new PaperScopeGuard(PaperTestScope.OFF);

    guard.refuseWhileScoped("manual buy");
    guard.refuseOutsideScope(6L, "decision");

    assertThat(guard.scoped()).isFalse();
    assertThat(guard.includes(6L)).isTrue();
  }

  @Test
  void scopeOn_refusesEveryAccountWideAction() {
    var guard = new PaperScopeGuard(SCOPED);

    assertThat(guard.scoped()).isTrue();
    assertThatThrownBy(() -> guard.refuseWhileScoped("account reset"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("refused while the paper-test scope is on");
  }

  @Test
  void scopeOn_refusesAnAccountOutsideTheScopeButNotTheNamedOne() {
    var guard = new PaperScopeGuard(SCOPED);

    guard.refuseOutsideScope(5L, "decision");
    assertThatThrownBy(() -> guard.refuseOutsideScope(6L, "decision"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("account 6 is outside the paper-test scope");
    assertThat(guard.includes(5L)).isTrue();
    assertThat(guard.includes(6L)).isFalse();
  }
}
