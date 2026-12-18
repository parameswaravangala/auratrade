package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class PaperTestScopeTest {

  private static final LocalDate JAN_1 = LocalDate.of(2026, 1, 1);
  private static final LocalDate JAN_31 = LocalDate.of(2026, 1, 31);

  @Test
  void offByDefaultAndIncludesEveryAccount() {
    var off = PaperTestScope.of(false, 0L, "", "");

    assertThat(off).isEqualTo(PaperTestScope.OFF);
    assertThat(off.includes(1L)).isTrue();
    assertThat(off.includes(999L)).isTrue();
    assertThat(off.allowsAutoApproval()).isTrue();
    // Off never narrows the job's own window.
    assertThat(off.restrict(JAN_1, JAN_31).orElseThrow()).containsExactly(JAN_1, JAN_31);
  }

  @Test
  void enabledNeedsAnAccountAndBothDates() {
    assertThatThrownBy(() -> PaperTestScope.of(true, 0L, "2026-01-01", "2026-01-31"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("account-id");
    assertThatThrownBy(() -> PaperTestScope.of(true, 5L, "", "2026-01-31"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("from");
    assertThatThrownBy(() -> PaperTestScope.of(true, 5L, "2026-01-01", null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("to");
  }

  @Test
  void rejectsInvertedAndMalformedDates() {
    assertThatThrownBy(() -> PaperTestScope.of(true, 5L, "2026-01-31", "2026-01-01"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("before");
    assertThatThrownBy(() -> PaperTestScope.of(true, 5L, "01/01/2026", "2026-01-31"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("ISO date");
  }

  @Test
  void enabledIncludesOnlyTheNamedAccount() {
    var scope = PaperTestScope.of(true, 5L, "2026-01-01", "2026-01-31");

    assertThat(scope.includes(5L)).isTrue();
    assertThat(scope.includes(6L)).isFalse();
    assertThat(scope.includes(1L)).isFalse();
  }

  @Test
  void enabledNeverAutoApproves() {
    assertThat(PaperTestScope.of(true, 5L, "2026-01-01", "2026-01-31").allowsAutoApproval())
        .isFalse();
  }

  @Test
  void narrowsTheJobWindowToTheScope() {
    var scope = PaperTestScope.of(true, 5L, "2026-01-10", "2026-01-20");

    // Owed history before the scope is not caught up.
    assertThat(scope.restrict(JAN_1, JAN_31).orElseThrow())
        .containsExactly(LocalDate.of(2026, 1, 10), LocalDate.of(2026, 1, 20));
    // A window inside the scope is kept as it is.
    assertThat(scope.restrict(LocalDate.of(2026, 1, 12), LocalDate.of(2026, 1, 14)).orElseThrow())
        .containsExactly(LocalDate.of(2026, 1, 12), LocalDate.of(2026, 1, 14));
  }

  @Test
  void doesNothingWhenTheWindowLiesOutsideTheScope() {
    var scope = PaperTestScope.of(true, 5L, "2026-01-10", "2026-01-20");

    assertThat(scope.restrict(JAN_1, LocalDate.of(2026, 1, 5))).isEmpty();
    assertThat(scope.restrict(LocalDate.of(2026, 1, 25), JAN_31)).isEmpty();
  }
}
