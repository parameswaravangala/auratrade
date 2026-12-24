package com.auratrade.marketdata;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Keeps the stored listing dates up to date; a failed download leaves the last good list. */
final class NseListingRefresh {

  private static final Logger log = LoggerFactory.getLogger(NseListingRefresh.class);

  private final NseListingFeed feed;
  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final Clock clock;

  NseListingRefresh(
      NseListingFeed feed, JdbcClient jdbc, TransactionTemplate transactions, Clock clock) {
    this.feed = feed;
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.clock = clock;
  }

  void refresh() {
    try {
      List<NseListingFeed.Listing> listings = feed.fetch();
      replace(listings, clock.instant());
      log.info("NSE listing dates refreshed: {} shares", listings.size());
    } catch (IOException | RuntimeException error) {
      log.warn("NSE listing dates not refreshed; keeping the last list: {}", error.getMessage());
    }
  }

  void replace(List<NseListingFeed.Listing> listings, Instant loadedAt) {
    transactions.executeWithoutResult(status -> {
      jdbc.sql("delete from nse_listing").update();
      jdbc.sql(
              """
              insert into nse_listing (isin, symbol, listed_on, loaded_at, source_url)
              select isin, symbol, listed_on::date, :loadedAt, :source
              from unnest(:isins, :symbols, :dates) as t(isin, symbol, listed_on)
              """)
          .param("isins", listings.stream().map(l -> l.isin()).toArray(String[]::new))
          .param("symbols", listings.stream().map(l -> l.symbol()).toArray(String[]::new))
          .param(
              "dates", listings.stream().map(l -> l.listedOn().toString()).toArray(String[]::new))
          .param("loadedAt", OffsetDateTime.ofInstant(loadedAt, ZoneOffset.UTC))
          .param("source", feed.sourceUrl().toString())
          .update();
    });
  }
}
