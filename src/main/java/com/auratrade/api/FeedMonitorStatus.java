package com.auratrade.api;

import com.auratrade.marketdata.LiveCandlePersistenceWorker;
import com.auratrade.marketdata.UpstoxMarketDataFeedClient;
import java.time.Instant;

/** Read-only operational status for the live market-data pipeline. */
public record FeedMonitorStatus(
    UpstoxMarketDataFeedClient.FeedStatus feed,
    LiveCandlePersistenceWorker.PersistenceStatus persistence,
    com.auratrade.marketdata.Nifty500SubscriptionManager.RefreshResult nifty500,
    Instant observedAt) {}
