package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.Test;

/** OM-27: the window is an instant range (IST with an offset), enforced at instant precision. */
class PaperTestScopeInstantTest {

  private static final PaperTestScope SCOPED =
      PaperTestScope.of(true, 5L, "", "", "2026-12-21T09:00:00+05:30", "2026-12-21T10:00:00+05:30");

  @Test
  void theWindowOpensAndClosesAtTheApprovedInstants() {
    assertThat(SCOPED.containsInstant(Instant.parse("2026-12-21T03:29:59.999Z"))).isFalse();
    assertThat(SCOPED.containsInstant(Instant.parse("2026-12-21T03:30:00Z"))).isTrue();
    assertThat(SCOPED.containsInstant(Instant.parse("2026-12-21T04:30:00Z"))).isTrue();
    assertThat(SCOPED.containsInstant(Instant.parse("2026-12-21T04:30:00.001Z"))).isFalse();
  }

  @Test
  void theGuardRefusesOneMillisecondAfterTheEnd() {
    var guard = new PaperScopeGuard(SCOPED);

    guard.checkSession(5L, null, Instant.parse("2026-12-21T04:30:00Z"));
    assertThatThrownBy(
            () -> guard.checkSession(5L, null, Instant.parse("2026-12-21T04:30:00.001Z")))
        .hasMessageContaining("window has ended");
    assertThatThrownBy(() -> guard.checkSession(5L, null, Instant.parse("2026-12-21T03:29:59Z")))
        .hasMessageContaining("window has not started");
  }

  @Test
  void anEndBeforeTheStartIsRefused() {
    assertThatThrownBy(() ->
            PaperTestScope.of(
                true, 5L, "", "", "2026-12-21T10:00:00+05:30", "2026-12-21T09:00:00+05:30"))
        .hasMessageContaining("ends-at is not after");
  }

  @Test
  void anInstantWithoutAnOffsetIsRefused() {
    assertThatThrownBy(
            () -> PaperTestScope.of(true, 5L, "", "", "2026-12-21T09:00:00", "2026-12-21T10:00:00"))
        .hasMessageContaining("must be an ISO date-time with an offset");
  }

  @Test
  void theIdentityNamesTheAccountAndTheExactInstants() {
    assertThat(SCOPED.identity().orElseThrow())
        .isEqualTo("account=5;starts=2026-12-21T03:30:00Z;ends=2026-12-21T04:30:00Z");
    assertThat(PaperTestScope.OFF.identity()).isEmpty();
  }
}
