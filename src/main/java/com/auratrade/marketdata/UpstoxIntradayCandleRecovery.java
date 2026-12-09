package com.auratrade.marketdata;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriUtils;
import tools.jackson.databind.JsonNode;

/**
 * Repairs instruments marked with a live-feed or persistence gap from Upstox's current-session
 * intraday candle endpoint. It is deliberately rate-limited to 50 instruments per minute.
 */
@Component
public final class UpstoxIntradayCandleRecovery implements SmartLifecycle {
  private static final Logger log = LoggerFactory.getLogger(UpstoxIntradayCandleRecovery.class);
  private static final int MAX_INSTRUMENTS_PER_CYCLE = 50;
  private static final String SOURCE = "UPSTOX_LIVE";

  private final String token;
  private final boolean enabled;
  private final Clock clock;
  private final CandleRepository candles;
  private final CandleQualityRepository quality;
  private final MarketDataGapRegistry gaps;
  private final UpstoxMarketDataFeedClient feed;
  private final TradingCalendar calendar;
  private final CandleValidator validator;
  private final TransactionTemplate transactions;
  private final RestClient http;
  private final ScheduledExecutorService scheduler =
      Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "upstox-intraday-recovery");
        thread.setDaemon(true);
        return thread;
      });

  public UpstoxIntradayCandleRecovery(
      @Value("${UPSTOX_ACCESS_TOKEN:}") String token,
      @Value("${auratrade.marketdata.upstox.recovery.enabled:true}") boolean enabled,
      Clock clock,
      CandleRepository candles,
      CandleQualityRepository quality,
      MarketDataGapRegistry gaps,
      UpstoxMarketDataFeedClient feed,
      TradingCalendar calendar,
      CandleValidator validator,
      PlatformTransactionManager transactions) {
    this.token = token == null ? "" : token.trim();
    this.enabled = enabled;
    this.clock = clock;
    this.candles = candles;
    this.quality = quality;
    this.gaps = gaps;
    this.feed = feed;
    this.calendar = calendar;
    this.validator = validator;
    this.transactions = new TransactionTemplate(transactions);
    Duration timeout = Duration.ofSeconds(15);
    var factory =
        new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(timeout).build());
    factory.setReadTimeout(timeout);
    this.http = RestClient.builder().requestFactory(factory).build();
  }

  @Override
  public void start() {
    if (enabled && !token.isBlank()) {
      scheduler.scheduleWithFixedDelay(this::recoverSafely, 60, 60, TimeUnit.SECONDS);
    } else {
      log.info("Upstox intraday recovery is disabled or UPSTOX_ACCESS_TOKEN is missing");
    }
  }

  private void recoverSafely() {
    try {
      if (!feed.isRunning() || gaps.size() == 0) return;
      if (IntradayRecoveryWindow.at(calendar, clock.instant()).isEmpty()) return;
      for (var claim : gaps.nextBatch(MAX_INSTRUMENTS_PER_CYCLE)) {
        var window = IntradayRecoveryWindow.at(calendar, clock.instant());
        if (window.isEmpty()) break;
        recoverInstrument(claim, window.get());
      }
    } catch (RuntimeException failure) {
      log.warn("Intraday recovery cycle failed: {}", failure.getClass().getSimpleName());
    }
  }

  private void recoverInstrument(
      MarketDataGapRegistry.Claim claim, IntradayRecoveryWindow window) {
    long instrumentId = claim.instrumentId();
    String providerKey = feed.providerKey(instrumentId);
    if (providerKey == null) {
      log.warn("Cannot reconcile instrument {}: no active Upstox provider key", instrumentId);
      return;
    }
    try {
      String encodedKey = UriUtils.encodePathSegment(providerKey, StandardCharsets.UTF_8);
      JsonNode response =
          http.get()
              .uri(
                  URI.create(
                      "https://api.upstox.com/v3/historical-candle/intraday/"
                          + encodedKey
                          + "/minutes/1"))
              .header("Authorization", "Bearer " + token)
              .header("Accept", "application/json")
              .retrieve()
              .body(JsonNode.class);
      JsonNode rows = response == null ? null : response.path("data").path("candles");
      if (rows == null || !rows.isArray() || rows.isEmpty()) return;

      List<Candle> recovered = new ArrayList<>();
      for (JsonNode row : rows) {
        if (!row.isArray() || row.size() < 6) {
          throw new IllegalArgumentException("malformed recovery candle");
        }
        Instant timestamp = OffsetDateTime.parse(row.get(0).asText()).toInstant();
        // Only accept aligned completed minutes from the requested regular session.
        if (!window.contains(timestamp)) continue;
        recovered.add(
            new Candle(
                timestamp,
                decimal(row.get(1)),
                decimal(row.get(2)),
                decimal(row.get(3)),
                decimal(row.get(4)),
                Long.parseLong(row.get(5).asText())));
      }
      recovered.sort(Comparator.comparing(Candle::ts));
      if (recovered.isEmpty() || validator.validate(Interval.MINUTE_1, recovered).hasErrors()) {
        return;
      }
      Instant recordedAt = clock.instant();
      List<LiveCandleUpdate> qualityUpdates =
          recovered.stream()
              .map(candle ->
                  new LiveCandleUpdate(instrumentId, Interval.MINUTE_1, candle, true, true))
              .toList();
      // Candle and quality metadata must commit together before acknowledging a gap.
      transactions.executeWithoutResult(status -> {
        candles.upsert(instrumentId, Interval.MINUTE_1, SOURCE, recovered, recordedAt);
        quality.upsert(instrumentId, Interval.MINUTE_1, SOURCE, qualityUpdates, recordedAt);
      });
      boolean cleared = window.complete(recovered) && gaps.clear(claim);
      log.info(
          "Stored {} recovered 1m candles for instrument {}; gap acknowledged={}",
          recovered.size(),
          instrumentId,
          cleared);
    } catch (RuntimeException failure) {
      log.warn(
          "Intraday REST reconciliation failed for instrument {}; it remains queued ({})",
          instrumentId,
          failure.getClass().getSimpleName());
    }
  }

  private static BigDecimal decimal(JsonNode value) {
    return new BigDecimal(value.asText());
  }

  @Override
  public void stop() {
    scheduler.shutdownNow();
  }

  @Override
  public void stop(Runnable callback) {
    stop();
    callback.run();
  }

  @Override
  public boolean isRunning() {
    return !scheduler.isShutdown();
  }

  @Override
  public boolean isAutoStartup() {
    return true;
  }

  @Override
  public int getPhase() {
    return Integer.MAX_VALUE - 200;
  }
}
