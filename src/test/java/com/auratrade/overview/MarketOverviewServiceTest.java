package com.auratrade.overview;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.overview.MarketOverview.Breadth;
import com.auratrade.overview.MarketOverview.MarketStatus;
import com.auratrade.overview.MarketOverviewCalculator.Settings;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class MarketOverviewServiceTest {

  /** Counts reads; no database. */
  static final class FakeRepository extends MarketOverviewRepository {
    final AtomicInteger reads = new AtomicInteger();

    FakeRepository() {
      super(null);
    }

    @Override
    Map<String, List<Candle>> indexBars(List<String> symbols, String source, LocalDate from) {
      reads.incrementAndGet();
      return Map.of("NIFTY", MarketOverviewCalculatorTest.bars(30, i -> String.valueOf(1000 + i)));
    }

    @Override
    Breadth breadth(LocalDate session, String source, List<String> series) {
      return null;
    }
  }

  /** A clock the test moves forward. */
  static final class MovingClock extends Clock {
    Instant now;

    MovingClock(Instant now) {
      this.now = now;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  // 2026-01-23 is a Friday; 04:00 UTC is 09:30 IST, inside the session.
  private final MovingClock clock = new MovingClock(Instant.parse("2026-01-23T04:00:00Z"));
  private final FakeRepository repository = new FakeRepository();
  private final MarketOverviewService service =
      new MarketOverviewService(
          repository,
          new TradingCalendar(Set.of(), Set.of(), Set.of(2026)),
          clock,
          new Settings("NIFTY", List.of("NIFTY"), null, List.of()),
          "FAKE",
          List.of("EQ"));

  @Test
  void reusesAResultAndRefreshesInTheBackgroundOnceItIsOld() throws InterruptedException {
    var first = service.overview();
    service.overview();
    assertThat(repository.reads).hasValue(1);
    assertThat(first.market()).isEqualTo(MarketStatus.OPEN);

    clock.now = clock.now.plus(MarketOverviewService.REUSE_FOR).plusSeconds(1);
    var stale = service.overview(); // served at once; a refresh starts

    assertThat(stale.computedAt()).isEqualTo(first.computedAt());
    for (int i = 0; i < 100 && repository.reads.get() < 2; i++) {
      Thread.sleep(50);
    }
    assertThat(repository.reads).hasValue(2);
  }

  @Test
  void theMarketStatusFollowsTheClockEvenForAReusedResult() {
    service.overview();
    clock.now = Instant.parse("2026-01-23T10:30:00Z"); // 16:00 IST

    assertThat(service.overview().market()).isEqualTo(MarketStatus.CLOSED);
    assertThat(service.status(Instant.parse("2026-01-23T03:00:00Z")))
        .isEqualTo(MarketStatus.PRE_OPEN);
    assertThat(service.status(Instant.parse("2026-01-24T05:00:00Z")))
        .isEqualTo(MarketStatus.NON_TRADING_DAY); // Saturday
    assertThat(service.status(Instant.parse("2027-01-04T05:00:00Z")))
        .isEqualTo(MarketStatus.UNKNOWN); // calendar does not cover 2027
  }
}
