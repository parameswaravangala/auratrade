package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.platform.ratelimit.WindowRateLimiter;
import com.auratrade.platform.ratelimit.WindowRateLimiter.Limit;
import com.auratrade.platform.time.MarketZones;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

/**
 * Live check that Upstox still behaves as our code assumes (ADR 0015). Excluded from normal builds;
 * run with {@code ./mvnw verify -Pcontract} and UPSTOX_ANALYTICS_TOKEN in the environment. Reads
 * live data but stores nothing.
 */
@Tag("contract")
class UpstoxContractIT {

  @Test
  void instrumentFileAndDailyCandlesHaveTheExpectedShape() throws Exception {
    String token = System.getenv("UPSTOX_ANALYTICS_TOKEN");
    assertThat(token).as("UPSTOX_ANALYTICS_TOKEN must be set for contract tests").isNotBlank();

    List<Instrument> instruments =
        new UpstoxInstrumentFeed(
                URI.create(
                    "https://assets.upstox.com/market-quote/instruments/exchange/NSE.json.gz"),
                Duration.ofSeconds(60))
            .fetch();
    Instrument share =
        instruments.stream()
            .filter(i -> "EQ".equals(i.series()) && Isin.isValid(i.isin()))
            .findFirst()
            .orElseThrow();

    var provider =
        new UpstoxCandleProvider(
            RestClient.builder().baseUrl("https://api.upstox.com").build(),
            token,
            WindowRateLimiter.realTime(
                List.of(new Limit(5, Duration.ofSeconds(1))), Clock.systemUTC()),
            Clock.systemUTC());
    // Up to today: the historical endpoint serves earlier days, the intraday endpoint today.
    LocalDate to = LocalDate.now(MarketZones.IST);
    List<Candle> candles =
        provider.candles(share.providerKey(), Interval.DAY, to.minusDays(14), to);

    assertThat(candles).as("daily candles for " + share.tradingSymbol()).isNotEmpty();
    for (int i = 0; i < candles.size(); i++) {
      Candle c = candles.get(i);
      assertThat(c.ts().atZone(MarketZones.IST).toLocalTime()).isEqualTo(LocalTime.MIDNIGHT);
      assertThat(c.low()).isPositive();
      assertThat(c.high()).isGreaterThanOrEqualTo(c.open().max(c.close()));
      assertThat(c.low()).isLessThanOrEqualTo(c.open().min(c.close()));
      if (i > 0) {
        assertThat(c.ts()).isAfter(candles.get(i - 1).ts()); // oldest first after sorting
      }
    }
  }

  /**
   * The session snapshot the paper fills use (the v3 OHLC quote). Read-only. The test runs on any
   * day, so it checks the shape and that the bar is not from the future; it does not assume the bar
   * is today's session.
   */
  @Test
  void sessionSnapshotHasTheExpectedShape() throws Exception {
    String token = System.getenv("UPSTOX_ANALYTICS_TOKEN");
    assertThat(token).as("UPSTOX_ANALYTICS_TOKEN must be set for contract tests").isNotBlank();

    List<Instrument> instruments =
        new UpstoxInstrumentFeed(
                URI.create(
                    "https://assets.upstox.com/market-quote/instruments/exchange/NSE.json.gz"),
                Duration.ofSeconds(60))
            .fetch();
    Instrument share =
        instruments.stream()
            .filter(i -> "EQ".equals(i.series()) && Isin.isValid(i.isin()))
            .findFirst()
            .orElseThrow();

    var provider =
        new UpstoxCandleProvider(
            RestClient.builder().baseUrl("https://api.upstox.com").build(),
            token,
            WindowRateLimiter.realTime(
                List.of(new Limit(5, Duration.ofSeconds(1))), Clock.systemUTC()),
            Clock.systemUTC());
    var bars = provider.latestSessionBars(List.of(share.providerKey()));

    assertThat(bars)
        .as("session snapshot for " + share.tradingSymbol())
        .containsKey(share.providerKey());
    Candle bar = bars.get(share.providerKey());
    LocalDate today = LocalDate.now(MarketZones.IST);
    assertThat(bar.tradingDate()).isBeforeOrEqualTo(today);
    assertThat(bar.open()).isPositive();
    assertThat(bar.low()).isPositive();
    assertThat(bar.high()).isGreaterThanOrEqualTo(bar.open().max(bar.close()));
    assertThat(bar.low()).isLessThanOrEqualTo(bar.open().min(bar.close()));
    assertThat(bar.volume()).isNotNegative();
  }
}
