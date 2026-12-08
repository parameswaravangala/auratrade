package com.auratrade.intelligence;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class RealtimeDeliveryPoolTest {
  @Test
  void busyConnectionDoesNotBlockAnotherConnection() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var other = new CountDownLatch(1);
    UUID slow = UUID.randomUUID();
    try (var pool = new RealtimeDeliveryPool()) {
      assertThat(
              pool.submit(
                  slow,
                  () -> {
                    entered.countDown();
                    try {
                      release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                      Thread.currentThread().interrupt();
                    }
                  }))
          .isTrue();
      assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(pool.submit(slow, () -> {})).isFalse();
      assertThat(pool.submit(UUID.randomUUID(), other::countDown)).isTrue();
      assertThat(other.await(5, TimeUnit.SECONDS)).isTrue();
    } finally {
      release.countDown();
    }
  }
}
