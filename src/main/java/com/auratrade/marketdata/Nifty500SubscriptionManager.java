package com.auratrade.marketdata;

import java.io.IOException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.context.event.EventListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import com.auratrade.platform.time.MarketZones;

/**
 * Maintains the NIFTY 500 constituent snapshot and maps its ISINs to active Upstox NSE_EQ keys.
 * A failed or implausible NSE download never clears the last known-good constituent snapshot.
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
    List<Nifty500ConstituentFeed.Constituent> members;
    try {
      members = feed.fetch();
    } catch (IOException error) {
      log.warn("NIFTY 500 universe refresh failed; retaining previous snapshot: {}", error.getMessage());
      lastResult =
          new RefreshResult("SOURCE_ERROR", 0, liveFeed.status().activeSubscriptions(), 0,
              clock.instant(), error.getMessage());
      return lastResult;
    }

    LocalDate asOf = LocalDate.now(clock.withZone(MarketZones.IST));
    transactions.executeWithoutResult(
        status -> instruments.replaceNifty500Constituents(members, asOf, clock.instant()));

    Map<String, Long> desired = instruments.nifty500UpstoxSubscriptions();
    if (desired.isEmpty()) {
      lastResult =
          new RefreshResult("WAITING_FOR_INSTRUMENT_MASTER", members.size(), 0,
              members.size(), clock.instant(),
              "No NIFTY 500 constituents currently map to active NSE EQ Upstox instruments");
      log.warn("NIFTY 500 snapshot loaded ({} members) but no Upstox instrument mappings exist yet",
          members.size());
      return lastResult;
    }

    liveFeed.replaceSubscriptions(desired);
    int unmapped = members.size() - desired.size();
    String state = unmapped == 0 ? "READY" : "PARTIALLY_MAPPED";
    String detail = unmapped == 0 ? "All constituents mapped" :
        unmapped + " constituents have no active NSE EQ Upstox mapping";
    lastResult =
        new RefreshResult(state, members.size(), desired.size(), unmapped, clock.instant(), detail);
    log.info("NIFTY 500 subscriptions reconciled: {} constituents, {} mapped, {} unmapped",
        members.size(), desired.size(), unmapped);
    return lastResult;
  }

  @EventListener(ApplicationReadyEvent.class)
  public void initializeAfterStartup() {
    refresh();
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
