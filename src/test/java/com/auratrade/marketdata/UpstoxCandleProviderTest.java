package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.auratrade.platform.ratelimit.WindowRateLimiter;
import com.auratrade.platform.ratelimit.WindowRateLimiter.Limit;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * The Upstox client against a mock server. Response bodies copy the shape of a live response
 * (2026-11-26) with made-up numbers; no exchange data.
 */
class UpstoxCandleProviderTest {

  private static final String KEY = "NSE_EQ|INE000A01004";
  private static final String BASE = "https://api.upstox.test";

  private MockRestServiceServer server;
  private UpstoxCandleProvider provider;
  private final List<Duration> pauses = new ArrayList<>();

  @BeforeEach
  void setUp() {
    provider = providerWithToken("test-token");
  }

  private UpstoxCandleProvider providerWithToken(String token) {
    RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
    server = MockRestServiceServer.bindTo(builder).build();
    var limiter =
        new WindowRateLimiter(
            List.of(new Limit(1000, Duration.ofSeconds(1))), Clock.systemUTC(), d -> {});
    return new UpstoxCandleProvider(
        builder.build(),
        token,
        limiter,
        Clock.fixed(Instant.parse("2026-11-26T14:00:00Z"), ZoneOffset.UTC),
        pauses::add);
  }

  private static final String ONE_DAY =
      """
      {"status":"success","data":{"candles":[
        ["2026-11-20T00:00:00+05:30",100.05,101.1,99.95,100.75,1200,0]]}}
      """;

  /** Shape of a live v3 OHLC quote (2026-11-27), made-up instruments and numbers. */
  private static final String QUOTES =
      """
      {"status":"success","data":{
        "NSE_EQ:AAA":{"last_price":208.3,"instrument_token":"NSE_EQ|INE000A01004","prev_ohlc":null,
          "live_ohlc":{"open":205.85,"high":209.8,"low":205.3,"close":208.3,"volume":15261216,
                       "ts":1795631400000}},
        "NSE_EQ:BBB":{"last_price":11.5,"instrument_token":"NSE_EQ|INE000B01002","prev_ohlc":null,
          "live_ohlc":null}}}
      """;

  @Test
  void sessionBarsComeFromOneQuoteCallKeyedByInstrumentToken() {
    server
        .expect(
            requestTo(
                org.hamcrest.Matchers.startsWith(
                    BASE + "/v3/market-quote/ohlc?interval=1d&instrument_key=")))
        .andExpect(header("Authorization", "Bearer test-token"))
        .andRespond(withSuccess(QUOTES, MediaType.APPLICATION_JSON));

    var bars = provider.latestSessionBars(List.of(KEY, "NSE_EQ|INE000B01002"));

    server.verify();
    assertThat(bars).containsOnlyKeys(KEY); // BBB has no live bar
    Candle bar = bars.get(KEY);
    assertThat(bar.tradingDate()).isEqualTo(LocalDate.parse("2026-11-26"));
    assertThat(bar.ts()).isEqualTo(Instant.parse("2026-11-25T18:30:00Z")); // IST midnight
    assertThat(bar.close()).isEqualByComparingTo("208.3");
    assertThat(bar.close().scale()).isEqualTo(1); // from the text, no double
    assertThat(bar.volume()).isEqualTo(15261216);
  }

  @Test
  void quoteCallsAreLimitedToTheDocumentedMaximum() {
    var keys = java.util.Collections.nCopies(UpstoxCandleProvider.MAX_QUOTE_KEYS + 1, KEY);

    assertThatThrownBy(() -> provider.latestSessionBars(keys))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aQuoteWithoutAnInstrumentTokenFailsTheResponse() {
    assertThatThrownBy(() ->
            UpstoxCandleParser.parseSessionBars(
                "{\"status\":\"success\",\"data\":{\"NSE_EQ:X\":{\"live_ohlc\":null}}}"))
        .isInstanceOf(ProviderException.BadResponse.class)
        .hasMessageContaining("instrument_token");
  }

  @Test
  void bulkThrottleDefersSubsequentBulkWithoutSleepingOrRetrying() {
    String day = url("days", 1, "2026-11-20", "2026-11-20");
    server
        .expect(requestTo(day))
        .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "151"));
    server.expect(requestTo(day)).andRespond(withSuccess(ONE_DAY, MediaType.APPLICATION_JSON));
    LocalDate date = LocalDate.parse("2026-11-20");
    assertThatThrownBy(() -> provider.bulkCandles(KEY, Interval.DAY, date, date))
        .isInstanceOf(ProviderException.RateLimited.class);
    assertThatThrownBy(() -> provider.bulkCandles(KEY, Interval.DAY, date, date))
        .isInstanceOf(ProviderException.CapacityDeferred.class);
    assertThat(provider.candles(KEY, Interval.DAY, date, date)).hasSize(1);
    assertThat(pauses).isEmpty();
    server.verify();
  }

  @Test
  void bulkAdmissionDenialDoesNotSendHttpAndPreservesOrdinaryCapacity() {
    RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
    server = MockRestServiceServer.bindTo(builder).build();
    Clock fixed = Clock.fixed(Instant.parse("2026-11-26T14:00:00Z"), ZoneOffset.UTC);
    var limiter =
        new WindowRateLimiter(
            List.of(new Limit(2, Duration.ofSeconds(1))),
            fixed,
            d -> {
              throw new AssertionError("unexpected sleep");
            });
    provider = new UpstoxCandleProvider(builder.build(), "test-token", limiter, fixed, pauses::add);
    String day = url("days", 1, "2026-11-20", "2026-11-20");
    server.expect(requestTo(day)).andRespond(withSuccess(ONE_DAY, MediaType.APPLICATION_JSON));
    server.expect(requestTo(day)).andRespond(withSuccess(ONE_DAY, MediaType.APPLICATION_JSON));
    LocalDate date = LocalDate.parse("2026-11-20");
    assertThat(provider.bulkCandles(KEY, Interval.DAY, date, date)).hasSize(1);
    assertThatThrownBy(() -> provider.bulkCandles(KEY, Interval.DAY, date, date))
        .isInstanceOf(ProviderException.CapacityDeferred.class);
    assertThat(provider.candles(KEY, Interval.DAY, date, date)).hasSize(1);
    server.verify();
    // It waited for a permit (the clock stands still here), but never for longer than the bound.
    assertThat(pauses.stream().reduce(Duration.ZERO, Duration::plus))
        .isPositive()
        .isLessThanOrEqualTo(UpstoxCandleProvider.MAX_BULK_WAIT);
  }

  @Test
  void bulkCallsWaitOutAFullSecondInsteadOfEndingTheBatch() {
    RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
    server = MockRestServiceServer.bindTo(builder).build();
    var now =
        new java.util.concurrent.atomic.AtomicReference<>(Instant.parse("2026-11-26T14:00:00Z"));
    Clock moving =
        new Clock() {
          @Override
          public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
          }

          @Override
          public Clock withZone(java.time.ZoneId zone) {
            return Clock.fixed(now.get(), zone);
          }

          @Override
          public Instant instant() {
            return now.get();
          }
        };
    WindowRateLimiter.Sleeper sleeper =
        d -> {
          pauses.add(d);
          now.updateAndGet(t -> t.plus(d));
        };
    var limiter =
        new WindowRateLimiter(
            List.of(new Limit(5, Duration.ofSeconds(1)), new Limit(60, Duration.ofMinutes(1))),
            moving,
            sleeper);
    provider = new UpstoxCandleProvider(builder.build(), "test-token", limiter, moving, sleeper);
    String day = url("days", 1, "2026-11-20", "2026-11-20");
    server
        .expect(org.springframework.test.web.client.ExpectedCount.times(40), requestTo(day))
        .andRespond(withSuccess(ONE_DAY, MediaType.APPLICATION_JSON));
    LocalDate date = LocalDate.parse("2026-11-20");
    for (int i = 0; i < 40; i++) {
      assertThat(provider.bulkCandles(KEY, Interval.DAY, date, date)).hasSize(1);
    }
    server.verify();
  }

  @Test
  void aRateLimitAnswerIsRetriedAfterAPause() {
    String day = url("days", 1, "2026-11-20", "2026-11-20");
    server.expect(requestTo(day)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
    server.expect(requestTo(day)).andRespond(withSuccess(ONE_DAY, MediaType.APPLICATION_JSON));

    var candles =
        provider.candles(
            KEY, Interval.DAY, LocalDate.parse("2026-11-20"), LocalDate.parse("2026-11-20"));

    server.verify();
    assertThat(candles).hasSize(1);
    assertThat(pauses).containsExactly(UpstoxCandleProvider.RATE_LIMIT_PAUSE);
  }

  @Test
  void aRetryAfterHeaderSetsThePause() {
    String day = url("days", 1, "2026-11-20", "2026-11-20");
    server
        .expect(requestTo(day))
        .andRespond(
            withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", "151")
                .contentType(MediaType.TEXT_PLAIN)
                .body("error code: 1015"));
    server.expect(requestTo(day)).andRespond(withSuccess(ONE_DAY, MediaType.APPLICATION_JSON));

    provider.candles(
        KEY, Interval.DAY, LocalDate.parse("2026-11-20"), LocalDate.parse("2026-11-20"));

    assertThat(pauses).containsExactly(Duration.ofSeconds(156));
  }

  @Test
  void aRetryAfterBeyondTheMaximumIsNotWaitedFor() {
    server
        .expect(requestTo(url("days", 1, "2026-11-20", "2026-11-20")))
        .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "3600"));

    assertThatThrownBy(() ->
            provider.candles(
                KEY, Interval.DAY, LocalDate.parse("2026-11-20"), LocalDate.parse("2026-11-20")))
        .isInstanceOf(ProviderException.RateLimited.class)
        .hasMessageContaining("retry after 3600 s");
    assertThat(pauses).isEmpty();
  }

  @Test
  void aRateLimitThatPersistsIsRaisedAfterTheRetries() {
    server
        .expect(
            ExpectedCount.times(UpstoxCandleProvider.RATE_LIMIT_RETRIES + 1),
            requestTo(url("days", 1, "2026-11-20", "2026-11-20")))
        .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

    assertThatThrownBy(() ->
            provider.candles(
                KEY, Interval.DAY, LocalDate.parse("2026-11-20"), LocalDate.parse("2026-11-20")))
        .isInstanceOf(ProviderException.RateLimited.class);
    assertThat(pauses).hasSize(UpstoxCandleProvider.RATE_LIMIT_RETRIES);
  }

  private static String url(String unit, int interval, String to, String from) {
    return BASE
        + "/v3/historical-candle/NSE_EQ%7CINE000A01004/"
        + unit
        + "/"
        + interval
        + "/"
        + to
        + "/"
        + from;
  }

  @Test
  void parsesCandlesOldestFirstWithExactPrices() {
    server
        .expect(requestTo(url("days", 1, "2026-11-20", "2026-11-19")))
        .andExpect(header("Authorization", "Bearer test-token"))
        .andRespond(
            withSuccess(
                """
                {"status":"success","data":{"candles":[
                  ["2026-11-20T00:00:00+05:30",100.05,101.1,99.95,100.75,1200,0],
                  ["2026-11-19T00:00:00+05:30",99.5,100.2,99.1,100.05,900,0]]}}
                """,
                MediaType.APPLICATION_JSON));

    var candles =
        provider.candles(
            KEY, Interval.DAY, LocalDate.parse("2026-11-19"), LocalDate.parse("2026-11-20"));

    server.verify();
    assertThat(candles).hasSize(2);
    assertThat(candles.get(0).tradingDate()).isEqualTo(LocalDate.parse("2026-11-19"));
    assertThat(candles.get(1).close()).isEqualByComparingTo("100.75");
    assertThat(candles.get(1).close().scale()).isEqualTo(2); // straight from the text, no double
    assertThat(candles.get(1).volume()).isEqualTo(1200);
  }

  @Test
  void splitsLongRangesIntoRequestsWithinTheDocumentedMaximum() {
    server
        .expect(requestTo(url("days", 1, "2008-12-31", "2000-01-01")))
        .andRespond(
            withSuccess(
                "{\"status\":\"success\",\"data\":{\"candles\":[]}}", MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(url("days", 1, "2010-06-30", "2009-01-01")))
        .andRespond(
            withSuccess(
                "{\"status\":\"success\",\"data\":{\"candles\":[]}}", MediaType.APPLICATION_JSON));

    provider.candles(
        KEY, Interval.DAY, LocalDate.parse("2000-01-01"), LocalDate.parse("2010-06-30"));

    server.verify();
  }

  @Test
  void anUnauthorisedAnswerIsAnAuthFailure() {
    server
        .expect(requestTo(url("days", 1, "2026-11-20", "2026-11-20")))
        .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

    assertThatThrownBy(() ->
            provider.candles(
                KEY, Interval.DAY, LocalDate.parse("2026-11-20"), LocalDate.parse("2026-11-20")))
        .isInstanceOf(ProviderException.Auth.class);
  }

  @Test
  void aMissingTokenFailsBeforeAnyCall() {
    var noToken = providerWithToken("  ");

    assertThatThrownBy(() ->
            noToken.candles(
                KEY, Interval.DAY, LocalDate.parse("2026-11-20"), LocalDate.parse("2026-11-20")))
        .isInstanceOf(ProviderException.Auth.class)
        .hasMessageContaining("UPSTOX_ANALYTICS_TOKEN");
    server.verify(); // no request was made
  }

  @Test
  void errorAnswersAndChangedFormatsAreRejected() {
    server
        .expect(requestTo(url("days", 1, "2026-11-20", "2026-11-20")))
        .andRespond(
            withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(
                    "{\"status\":\"error\",\"errors\":[{\"errorCode\":\"UDAPI1021\","
                        + "\"message\":\"Invalid instrument key\"}]}"));

    assertThatThrownBy(() ->
            provider.candles(
                KEY, Interval.DAY, LocalDate.parse("2026-11-20"), LocalDate.parse("2026-11-20")))
        .isInstanceOf(ProviderException.BadResponse.class)
        .hasMessageContaining("UDAPI1021");
  }

  @Test
  void parserRejectsShapesItDoesNotKnow() {
    assertThatThrownBy(() -> UpstoxCandleParser.parse("{\"status\":\"error\"}"))
        .isInstanceOf(ProviderException.BadResponse.class);
    assertThatThrownBy(() ->
            UpstoxCandleParser.parse(
                "{\"status\":\"success\",\"data\":{\"candles\":[[\"2026-11-20T00:00:00+05:30\",1,2,3]]}}"))
        .hasMessageContaining("7 fields");
    assertThatThrownBy(() ->
            UpstoxCandleParser.parse(
                "{\"status\":\"success\",\"data\":{\"candles\":[[1763577000,1,2,0.5,1,10,0]]}}"))
        .hasMessageContaining("timestamp");
    assertThatThrownBy(() ->
            UpstoxCandleParser.parse(
                "{\"status\":\"success\",\"data\":{\"candles\":[[\"2026-11-20T00:00:00+05:30\",1,2,0.5,1,10.5,0]]}}"))
        .hasMessageContaining("volume");
  }

  @Test
  void refusesRangesBeforeTheDocumentedHistory() {
    assertThatThrownBy(() ->
            provider.candles(
                KEY,
                Interval.MINUTE_5,
                LocalDate.parse("2021-12-31"),
                LocalDate.parse("2022-01-05")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("2022-01-01");
  }

  @Test
  void oldDailyBarsStampedAtTheOpenAreRestampedToIstMidnight() {
    // Upstox stamps daily bars up to 2018-11-30 with 09:15 IST (seen live on 2026-11-26).
    server
        .expect(requestTo(url("days", 1, "2018-01-02", "2018-01-01")))
        .andRespond(
            withSuccess(
                """
                {"status":"success","data":{"candles":[
                  ["2018-01-02T09:15:00+05:30",10.5,11.2,10.1,11.0,500,0],
                  ["2018-01-01T09:15:00+05:30",10.0,10.6,9.9,10.5,400,0]]}}
                """,
                MediaType.APPLICATION_JSON));

    var candles =
        provider.candles(
            KEY, Interval.DAY, LocalDate.parse("2018-01-01"), LocalDate.parse("2018-01-02"));

    assertThat(candles)
        .extracting(Candle::ts)
        .containsExactly(
            LocalDate.parse("2018-01-01")
                .atStartOfDay(com.auratrade.platform.time.MarketZones.IST)
                .toInstant(),
            LocalDate.parse("2018-01-02")
                .atStartOfDay(com.auratrade.platform.time.MarketZones.IST)
                .toInstant());
  }

  @Test
  void aRangeThatReachesTodayTakesTodayFromTheIntradayEndpoint() {
    // The clock says 2026-11-26 (IST). History stops at yesterday; today comes from intraday.
    server
        .expect(requestTo(url("days", 1, "2026-11-25", "2026-11-25")))
        .andRespond(
            withSuccess(
                "{\"status\":\"success\",\"data\":{\"candles\":["
                    + "[\"2026-11-25T00:00:00+05:30\",10,11,9,10.5,100,0]]}}",
                MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(BASE + "/v3/historical-candle/intraday/NSE_EQ%7CINE000A01004/days/1"))
        .andRespond(
            withSuccess(
                "{\"status\":\"success\",\"data\":{\"candles\":["
                    + "[\"2026-11-26T00:00:00+05:30\",10.5,12,10.4,11.8,300,0]]}}",
                MediaType.APPLICATION_JSON));

    var candles =
        provider.candles(
            KEY, Interval.DAY, LocalDate.parse("2026-11-25"), LocalDate.parse("2026-11-26"));

    server.verify();
    assertThat(candles)
        .extracting(Candle::tradingDate)
        .containsExactly(LocalDate.parse("2026-11-25"), LocalDate.parse("2026-11-26"));
    assertThat(candles.get(1).close()).isEqualByComparingTo("11.8");
  }

  @Test
  void aRangeOfOnlyTodayMakesOneIntradayCall() {
    server
        .expect(requestTo(BASE + "/v3/historical-candle/intraday/NSE_EQ%7CINE000A01004/days/1"))
        .andRespond(
            withSuccess(
                "{\"status\":\"success\",\"data\":{\"candles\":["
                    + "[\"2026-11-26T00:00:00+05:30\",10.5,12,10.4,11.8,300,0]]}}",
                MediaType.APPLICATION_JSON));

    var candles =
        provider.candles(
            KEY, Interval.DAY, LocalDate.parse("2026-11-26"), LocalDate.parse("2026-11-26"));

    server.verify();
    assertThat(candles).hasSize(1);
  }
}
