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

  @Test
  void scopeOff_neverReadsTheEligibilityMarker() {
    var guard = new PaperScopeGuard(PaperTestScope.OFF);

    guard.refuseOutsideScope(
        6L,
        () -> {
          throw new AssertionError("the marker must not be read while the scope is off");
        },
        "decision");
  }

  @Test
  void scopeOn_refusesAnInScopeAccountWithoutTheMarkerAndAllowsItWithIt() {
    var guard = new PaperScopeGuard(SCOPED);

    guard.refuseOutsideScope(5L, () -> true, "decision");
    assertThatThrownBy(() -> guard.refuseOutsideScope(5L, () -> false, "decision"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("account 5 has no paper-test eligibility marker");
  }

  @Test
  void scopeOn_refusesAnOutOfScopeAccountEvenWithTheMarker() {
    var guard = new PaperScopeGuard(SCOPED);

    assertThatThrownBy(() -> guard.refuseOutsideScope(6L, () -> true, "decision"))
        .hasMessageContaining("account 6 is outside the paper-test scope");
  }

  @Test
  void checkSessionRefusesOtherAccountsOutsideTheWindowAndAfterExpiry() {
    var guard = new PaperScopeGuard(SCOPED);
    var inside = java.time.Instant.parse("2026-01-11T10:00:00Z");

    guard.checkSession(5L, java.time.LocalDate.of(2026, 1, 11), inside);
    assertThatThrownBy(() -> guard.checkSession(6L, java.time.LocalDate.of(2026, 1, 11), inside))
        .hasMessageContaining("account 6");
    assertThatThrownBy(() -> guard.checkSession(5L, java.time.LocalDate.of(2026, 1, 13), inside))
        .hasMessageContaining("outside the paper-test window");
    // 12 January 19:00 UTC is 13 January 00:30 IST: after the window's last day (12 January).
    assertThatThrownBy(
            () -> guard.checkSession(5L, null, java.time.Instant.parse("2026-01-12T19:00:00Z")))
        .hasMessageContaining("window has ended");
  }
}
