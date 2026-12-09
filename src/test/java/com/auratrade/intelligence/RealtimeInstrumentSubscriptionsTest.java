package com.auratrade.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RealtimeInstrumentSubscriptionsTest {
  @Test
  void aggregatesSharedInterestWithoutRemovingOtherConnections() {
    var subscriptions = new RealtimeInstrumentSubscriptions();
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();
    subscriptions.open(first, 1);
    subscriptions.open(second, 2);
    subscriptions.replace(first, 1, Set.of(10L, 20L));
    subscriptions.replace(second, 2, Set.of(20L, 30L));

    assertThat(subscriptions.aggregate()).containsExactlyInAnyOrder(10L, 20L, 30L);
    subscriptions.close(first, 1);
    assertThat(subscriptions.aggregate()).containsExactlyInAnyOrder(20L, 30L);
    subscriptions.replace(second, 2, Set.of(40L));
    assertThat(subscriptions.aggregate()).containsExactly(40L);
  }

  @Test
  void rejectsCrossUserAccessAndInvalidInstrumentWithoutChangingInterest() {
    var subscriptions = new RealtimeInstrumentSubscriptions();
    UUID connection = UUID.randomUUID();
    subscriptions.open(connection, 1);
    subscriptions.replace(connection, 1, Set.of(10L));

    assertThatThrownBy(() -> subscriptions.replace(connection, 2, Set.of(20L)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> subscriptions.close(connection, 2))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> subscriptions.replace(connection, 1, Set.of(-1L)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(subscriptions.instruments(connection, 1)).containsExactly(10L);
  }
}
