package com.auratrade.marketdata;

import com.auratrade.context.FundamentalContextProvider;
import com.auratrade.context.InstitutionalContextProvider;
import com.auratrade.context.NewsEventContextProvider;
import com.auratrade.context.PointInTimeContextProvider;
import com.auratrade.context.SectorContextProvider;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * Builds an explainable, point-in-time evidence bundle for one persisted opportunity. Missing
 * evidence remains explicitly unavailable; this service never fabricates neutral values.
 */
@Service
public class IntradayOpportunityContextService {
  public record RegimeView(
      String status, String regime, String score, String evidence, String source, LocalDate asOf) {}

  public record ContextBundle(
      long opportunityId,
      String symbol,
      String decisionTime,
      PointInTimeContextProvider.ContextResult sector,
      PointInTimeContextProvider.ContextResult institutional,
      PointInTimeContextProvider.ContextResult fundamental,
      PointInTimeContextProvider.ContextResult news,
      RegimeView marketRegime) {}

  private final IntradayOpportunityRepository opportunities;
  private final SectorContextProvider sector;
  private final InstitutionalContextProvider institutional;
  private final FundamentalContextProvider fundamental;
  private final NewsEventContextProvider news;
  private final CandleSeriesReader candles;
  private final List<MarketDataProvider> providers;

  public IntradayOpportunityContextService(
      IntradayOpportunityRepository opportunities,
      SectorContextProvider sector,
      InstitutionalContextProvider institutional,
      FundamentalContextProvider fundamental,
      NewsEventContextProvider news,
      CandleSeriesReader candles,
      List<MarketDataProvider> providers) {
    this.opportunities = opportunities;
    this.sector = sector;
    this.institutional = institutional;
    this.fundamental = fundamental;
    this.news = news;
    this.candles = candles;
    this.providers = List.copyOf(providers);
  }

  public ContextBundle forOpportunity(long id) {
    IntradayOpportunityRepository.Opportunity opportunity =
        opportunities
            .findById(id)
            .orElseThrow(() -> new IllegalArgumentException("no opportunity " + id));
    var decisionAt = opportunity.candleTime();
    String subject = opportunity.symbol();
    String newsSubject = opportunities.newsSubject(opportunity.instrumentId()).orElse(subject);
    return new ContextBundle(
        id,
        subject,
        decisionAt.toString(),
        sector.asOf(subject, decisionAt),
        institutional.asOf(subject, decisionAt),
        fundamental.asOf(subject, decisionAt),
        news.asOf(newsSubject, decisionAt),
        regime(opportunity.sessionDate()));
  }

  private RegimeView regime(LocalDate sessionDate) {
    // An intraday decision must never consume that session's eventual daily close.
    LocalDate asOf = sessionDate.minusDays(1);
    for (MarketDataProvider provider : providers) {
      if (!provider.supportedIntervals().contains(Interval.DAY)) continue;
      Optional<CandleSeriesReader.Series> series =
          candles.index(
              provider.name(),
              Interval.DAY,
              "NIFTY 50",
              asOf,
              MarketRegimeClassifier.MIN_HISTORY + 20);
      if (series.isEmpty()) continue;
      var classified =
          MarketRegimeClassifier.classify(
              series.get().candles().stream().map(Candle::close).toList());
      if (classified.isPresent()) {
        var snapshot = classified.get();
        return new RegimeView(
            "AVAILABLE",
            snapshot.regime().name(),
            snapshot.score().toPlainString(),
            snapshot.evidence(),
            provider.name(),
            asOf);
      }
    }
    return new RegimeView(
        "UNAVAILABLE",
        null,
        null,
        "No provider has at least "
            + MarketRegimeClassifier.MIN_HISTORY
            + " NIFTY 50 daily closes as of "
            + asOf,
        null,
        asOf);
  }
}
