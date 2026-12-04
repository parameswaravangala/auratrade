package com.auratrade.overview;

import com.auratrade.llmgateway.LlmGateway;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.overview.MarketOverviewCalculator.SectorDef;
import com.auratrade.overview.MarketOverviewCalculator.Settings;
import com.auratrade.selection.OpportunityDiscoveryService;
import com.auratrade.strategy.StrategyRegistry;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Market overview wiring (ADR 0070); index lists come from {@code auratrade.overview}. */
@Configuration(proxyBeanMethods = false)
class OverviewConfig {

  @Bean
  MarketOverviewService marketOverviewService(
      JdbcClient jdbc,
      TradingCalendar calendar,
      Clock clock,
      MarketDataProvider provider,
      @Value("${auratrade.overview.regime-index:NIFTY}") String regimeIndex,
      @Value("${auratrade.overview.key-indices:NIFTY}") List<String> keyIndices,
      @Value("${auratrade.overview.volatility-index:}") String volatilityIndex,
      @Value("${auratrade.overview.sectors:}") List<String> sectors,
      @Value("${auratrade.jobs.eod-candles.series:EQ}") List<String> series) {
    return new MarketOverviewService(
        new MarketOverviewRepository(jdbc),
        calendar,
        clock,
        new Settings(
            regimeIndex.strip(),
            clean(keyIndices),
            volatilityIndex.isBlank() ? null : volatilityIndex.strip(),
            sectors(sectors)),
        provider.name(),
        series);
  }

  @Bean
  ScreenRadarService screenRadarService(
      com.auratrade.screener.ScreenerService screener,
      com.auratrade.selection.DiscoveryRankingRepository rankings,
      OpportunityDiscoveryService discovery) {
    return new ScreenRadarService(screener, rankings, discovery.source());
  }

  @Bean
  OpportunityBoardService opportunityBoardService(
      OpportunityDiscoveryService discovery,
      CandleSeriesReader reader,
      JdbcClient jdbc,
      TradingCalendar calendar,
      Clock clock,
      MarketDataProvider provider,
      @Value("${auratrade.jobs.eod-candles.series:EQ}") List<String> series) {
    var repository = new MarketOverviewRepository(jdbc);
    String source = provider.name();
    return new OpportunityBoardService(
        session -> discovery.run(session, Integer.MAX_VALUE),
        (symbols, asOf, lookback) -> {
          Map<Long, String> bySymbol = new HashMap<>();
          repository.shareIds(symbols, series).forEach((s, id) -> bySymbol.put(id, s));
          Map<String, List<Candle>> out = new HashMap<>();
          reader.forEachInstrument(
              source,
              Interval.DAY,
              asOf,
              lookback,
              List.copyOf(bySymbol.keySet()),
              s -> out.put(bySymbol.get(s.instrumentId()), s.candles()));
          return out;
        },
        calendar,
        clock,
        TagEvidence.load("overview/discovery-tag-evidence.csv"));
  }

  @Bean
  StrategyHealthService strategyHealthService(
      JdbcClient jdbc,
      StrategyRegistry registry,
      Clock clock,
      MarketDataProvider provider,
      @Value("${auratrade.overview.regime-index:NIFTY}") String benchmark) {
    return new StrategyHealthService(
        new StrategyHealthRepository(jdbc),
        registry.all(),
        clock,
        benchmark.strip(),
        provider.name());
  }

  @Bean
  GroundedCopilot groundedCopilot(
      LlmGateway gateway,
      MarketOverviewService overview,
      OpportunityBoardService board,
      StrategyHealthService health) {
    return new GroundedCopilot(gateway, overview, board, health);
  }

  /**
   * Computes the overview and the opportunity board once after startup so the first visitor does
   * not wait. Tied to the jobs switch: on in the dev and prod profiles, off in tests.
   */
  @Bean
  @ConditionalOnProperty(name = "auratrade.jobs.enabled", havingValue = "true")
  ApplicationListener<ApplicationReadyEvent> marketOverviewWarmUp(
      MarketOverviewService overview, OpportunityBoardService board) {
    return event -> {
      overview.warmUp();
      board.warmUp();
    };
  }

  static List<String> clean(List<String> values) {
    return values.stream().map(String::strip).filter(s -> !s.isEmpty()).toList();
  }

  /** "Label=SYMBOL" entries; a malformed entry fails startup rather than vanishing. */
  static List<SectorDef> sectors(List<String> entries) {
    return clean(entries).stream()
        .map(e -> {
          int eq = e.indexOf('=');
          if (eq <= 0 || eq == e.length() - 1) {
            throw new IllegalArgumentException(
                "auratrade.overview.sectors entry '" + e + "' must be Label=SYMBOL");
          }
          return new SectorDef(e.substring(0, eq).strip(), e.substring(eq + 1).strip());
        })
        .toList();
  }
}
