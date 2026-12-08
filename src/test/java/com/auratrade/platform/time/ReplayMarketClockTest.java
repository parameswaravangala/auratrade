package com.auratrade.platform.time;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class ReplayMarketClockTest {
  @Test
  void advancesOnlyAtExplicitBoundariesAndRejectsBackwardMovement() {
    var clock = new ReplayMarketClock();
    var open = Instant.parse("2026-12-07T03:45:00Z");
    assertThatThrownBy(clock::instant).isInstanceOf(IllegalStateException.class);
    clock.begin(open);
    assertThat(clock.instant()).isEqualTo(open);
    clock.advanceTo(open.plusSeconds(60));
    assertThat(clock.instant()).isEqualTo(open.plusSeconds(60));
    assertThatThrownBy(() -> clock.advanceTo(open)).isInstanceOf(IllegalArgumentException.class);
    clock.begin(open);
    assertThat(clock.instant()).isEqualTo(open);
  }
}
