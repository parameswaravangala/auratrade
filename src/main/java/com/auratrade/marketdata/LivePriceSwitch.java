package com.auratrade.marketdata;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Live prices on or off, as the owner last set it. The setting is a revision of the workspace
 * configuration (V102), so it has an author, a reason and a history, and it survives a restart. The
 * server's own {@code auratrade.marketdata.upstox.stream.enabled} stays above it: where that is
 * off, this switch cannot turn prices on.
 */
@Component
public class LivePriceSwitch {
  public static final String SCOPE = "live-prices";

  private final JdbcClient jdbc;
  private final UpstoxMarketDataFeedClient feed;

  /** Applies the stored setting before the feed starts. */
  LivePriceSwitch(JdbcClient jdbc, UpstoxMarketDataFeedClient feed) {
    this.jdbc = jdbc;
    this.feed = feed;
    apply();
  }

  /** Whether this server may stream prices at all. */
  public boolean available() {
    return feed.status().enabled();
  }

  /** Brings the feed in line with the newest stored setting. Call after the change is committed. */
  public synchronized void apply() {
    feed.switchTo(
        jdbc.sql(
                """
                select (settings->>'enabled')::boolean from workspace_config_revision
                where scope = :scope order by revision desc limit 1
                """)
            .param("scope", SCOPE)
            .query(Boolean.class)
            .optional()
            .orElse(true));
  }
}
