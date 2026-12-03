package com.auratrade.watchlist;

import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.LiveQuoteCache;
import com.auratrade.paperbroker.PaperRepository;
import com.auratrade.screener.ScreenerService;
import com.auratrade.selection.DiscoveryRankingService;
import com.auratrade.selection.OpportunityDiscoveryService;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

@Configuration(proxyBeanMethods = false)
class WatchlistConfig {

  @Bean
  WatchlistRepository watchlistRepository(JdbcClient jdbc) {
    return new WatchlistRepository(jdbc);
  }

  @Bean
  WatchlistService watchlistService(
      WatchlistRepository repo,
      PaperRepository accounts,
      CandleSeriesReader reader,
      ScreenerService screener,
      OpportunityDiscoveryService discovery,
      DiscoveryRankingService rankings,
      LiveQuoteCache quotes,
      Clock clock) {
    return new WatchlistService(
        repo, accounts, reader, screener, discovery, rankings, quotes, clock);
  }
}
