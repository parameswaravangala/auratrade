package com.auratrade.marketdata;

import com.auratrade.platform.time.MarketZones;
import java.io.IOException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Maintains the NIFTY 500 snapshot and maps ISINs to active Upstox keys.
 *
 * <p>Retains the last-known-good snapshot when NSE is unavailable.
 */
public final class Nifty500SubscriptionManager {
  private static final Logger log = LoggerFactory.getLogger(Nifty500SubscriptionManager.class);
  private final Nifty500ConstituentFeed feed;
  private final InstrumentRepository instruments;
  private final UpstoxMarketDataFeedClient liveFeed;
  private final TransactionTemplate transactions;
  private final Clock clock;

  private volatile RefreshResult lastResult =
      new RefreshResult("NOT_INITIALIZED", 0, 0, 0, null, "Universe has not been loaded");

  Nifty500SubscriptionManager(
      Nifty500ConstituentFeed feed,
      InstrumentRepository instruments,
      UpstoxMarketDataFeedClient liveFeed,
      TransactionTemplate transactions,
      Clock clock) {
    this.feed = feed;
    this.instruments = instruments;
    this.liveFeed = liveFeed;
    this.transactions = transactions;
    this.clock = clock;
  }

  /** Downloads the authoritative list, atomically persists it, then replaces the live key set. */
  public synchronized RefreshResult refresh() {
    boolean sourceStale = false;
    List<Nifty500ConstituentFeed.Constituent> members;
    try {
      members = feed.fetch();
      var observedAt = clock.instant();
      LocalDate snapshotDate = LocalDate.ofInstant(observedAt, MarketZones.IST);
      transactions.executeWithoutResult(status ->
          instruments.replaceNifty500Constituents(
              members, snapshotDate, observedAt, feed.sourceUrl()));
    } catch (IOException error) {
      sourceStale = true;
      log.warn(
          "NIFTY 500 source refresh failed; using last-known-good snapshot: {}",
          error.getMessage());
    }

    int constituentCount = instruments.nifty500ConstituentCount();
    Map<String, Long> desired = instruments.nifty500UpstoxSubscriptions();
    if (desired.isEmpty()) {
      String state = sourceStale ? "SOURCE_ERROR" : "WAITING_FOR_INSTRUMENT_MASTER";
      String detail =
          sourceStale
              ? "NSE source unavailable and no previously mapped constituents are available"
              : "No NIFTY 500 constituents currently map to active NSE EQ Upstox instruments";
      lastResult =
          new RefreshResult(
              state,
              constituentCount,
              liveFeed.status().activeSubscriptions(),
              constituentCount,
              clock.instant(),
              detail);
      log.warn("NIFTY 500 has {} constituents but no active Upstox mappings", constituentCount);
      return lastResult;
    }

    liveFeed.replaceSubscriptions(withDisplayed(desired));
    int unmapped = Math.max(0, constituentCount - desired.size());
    String state = sourceStale ? "SOURCE_STALE" : unmapped == 0 ? "READY" : "PARTIALLY_MAPPED";
    String detail =
        sourceStale
            ? "Using last-known-good NSE constituent snapshot"
            : unmapped == 0
                ? "All constituents mapped"
                : unmapped + " constituents have no active NSE EQ Upstox mapping";
    lastResult =
        new RefreshResult(
            state, constituentCount, desired.size(), unmapped, clock.instant(), detail);
    log.info(
        "NIFTY 500 subscriptions reconciled: {} constituents, {} mapped, {} unmapped{}",
        constituentCount,
        desired.size(),
        unmapped,
        sourceStale ? " (last-known-good snapshot)" : "");
    return lastResult;
  }

  /**
   * Brings the live feed in line with the stored lists, without asking NSE. Does nothing when they
   * already agree, so it can run often: a new watchlist share or Omega pick gets a price soon.
   */
  public synchronized void reconcile() {
    Map<String, Long> desired = withDisplayed(instruments.nifty500UpstoxSubscriptions());
    if (!desired.isEmpty() && !desired.keySet().equals(liveFeed.desiredKeys())) {
      liveFeed.replaceSubscriptions(desired);
      log.info("Live price subscriptions reconciled: {}", desired.size());
    }
  }

  private Map<String, Long> withDisplayed(Map<String, Long> members) {
    Map<String, Long> all = new java.util.HashMap<>(instruments.displayedUpstoxSubscriptions());
    all.putAll(members);
    return Map.copyOf(all);
  }

  public RefreshResult status() {
    return lastResult;
  }

  public record RefreshResult(
      String state,
      int constituents,
      int mappedSubscriptions,
      int unmappedConstituents,
      java.time.Instant refreshedAt,
      String detail) {}
}
