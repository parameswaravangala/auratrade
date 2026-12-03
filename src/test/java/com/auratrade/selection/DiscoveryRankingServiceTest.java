package com.auratrade.selection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.marketdata.TradingCalendar;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** The one-pass-at-a-time guard, without a database: live passes never touch the repository. */
class DiscoveryRankingServiceTest {

  private static final LocalDate DAY = LocalDate.parse("2026-12-02");

  /** A discovery pass that blocks until released. */
  static final class SlowDiscovery extends OpportunityDiscoveryService {
    final CountDownLatch started = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);

    SlowDiscovery() {
      super(null, null, null);
    }

    @Override
    public String source() {
      return "test";
    }

    @Override
    public Ranking rank(LocalDate date) {
      started.countDown();
      try {
        release.await(10, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return new Ranking(date, "test", 0, Map.of(), List.of());
    }
  }

  private static DiscoveryRankingService service(OpportunityDiscoveryService discovery) {
    return new DiscoveryRankingService(
        discovery,
        null,
        new TradingCalendar(Set.of(), Set.of(), Set.of(2026)),
        null,
        Clock.fixed(Instant.parse("2026-12-02T15:00:00Z"), ZoneOffset.UTC));
  }

  @Test
  void aSecondLivePassIsRefusedWhileOneRuns() throws Exception {
    var slow = new SlowDiscovery();
    var service = service(slow);
    Thread first =
        Thread.ofVirtual()
            .start(() -> service.discovery(Optional.of(DAY), 10, BigDecimal.TEN, true));
    assertThat(slow.started.await(5, TimeUnit.SECONDS)).isTrue();

    assertThatThrownBy(() -> service.discovery(Optional.of(DAY), 10, BigDecimal.TEN, true))
        .isInstanceOf(DiscoveryRankingService.Busy.class);
    assertThatThrownBy(() -> service.storeNow(DAY))
        .isInstanceOf(DiscoveryRankingService.Busy.class);

    slow.release.countDown();
    first.join(5_000);
    var after = service.discovery(Optional.of(DAY), 10, BigDecimal.TEN, true);
    assertThat(after.origin()).isEqualTo(DiscoveryRankingService.Origin.LIVE);
  }

  @Test
  void refusesToStoreANonTradingDay() {
    assertThatThrownBy(() -> service(new SlowDiscovery()).storeNow(LocalDate.parse("2026-12-05")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("not a trading day");
  }
}
