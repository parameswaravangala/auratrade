package com.auratrade.marketdata;

import com.auratrade.platform.time.MarketZones;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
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
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriUtils;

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
  private final RestClient http = RestClient.create();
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
      UpstoxMarketDataFeedClient feed) {
    this.token = token == null ? "" : token.trim();
    this.enabled = enabled;
    this.clock = clock;
    this.candles = candles;
    this.quality = quality;
    this.gaps = gaps;
    this.feed = feed;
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
    if (!feed.isRunning() || gaps.size() == 0) return;
    gaps.snapshot().stream().limit(MAX_INSTRUMENTS_PER_CYCLE).forEach(this::recoverInstrument);
  }

  private void recoverInstrument(long instrumentId) {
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

      Instant currentMinute =
          clock.instant()
              .atZone(MarketZones.IST)
              .truncatedTo(ChronoUnit.MINUTES)
              .toInstant();
      List<Candle> recovered = new ArrayList<>();
      for (JsonNode row : rows) {
        if (!row.isArray() || row.size() < 6) continue;
        Instant timestamp = OffsetDateTime.parse(row.get(0).asText()).toInstant();
        // Never persist the currently forming minute as a completed recovery candle.
        if (!timestamp.isBefore(currentMinute)) continue;
        recovered.add(
            new Candle(
                timestamp,
                decimal(row.get(1)),
                decimal(row.get(2)),
                decimal(row.get(3)),
                decimal(row.get(4)),
                row.get(5).asLong()));
      }
      recovered.sort(Comparator.comparing(Candle::ts));
      if (recovered.isEmpty()) return;
      Instant recordedAt = clock.instant();
      candles.upsert(instrumentId, Interval.MINUTE_1, SOURCE, recovered, recordedAt);
      List<LiveCandleUpdate> qualityUpdates =
          recovered.stream()
              .map(candle ->
                  new LiveCandleUpdate(
                      instrumentId, Interval.MINUTE_1, candle, true, true))
              .toList();
      quality.upsert(instrumentId, Interval.MINUTE_1, SOURCE, qualityUpdates, recordedAt);
      gaps.clear(instrumentId);
      log.info(
          "Reconciled {} completed 1m candles for instrument {} from Upstox",
          recovered.size(),
          instrumentId);
    } catch (RuntimeException failure) {
      log.warn(
          "Intraday REST reconciliation failed for instrument {}; it remains queued",
          instrumentId,
          failure);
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
