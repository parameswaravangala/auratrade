package com.auratrade.selection;

import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.screener.ScreenerService;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.stereotype.Service;

/**
 * Full-universe OHLCV discovery pass. Independent of the strategy pass gate and trade readiness.
 */
@Service
public class OpportunityDiscoveryService {
  public record Run(
      LocalDate asOf,
      String source,
      int evaluated,
      Map<String, Integer> skipped,
      int discovered,
      List<DiscoveryScorer.Result> candidates) {}

  private static final int LOOKBACK = 253;
  private final CandleSeriesReader reader;
  private final MarketDataProvider provider;
  private final ScreenerService screener;

  public OpportunityDiscoveryService(
      CandleSeriesReader reader, MarketDataProvider provider, ScreenerService screener) {
    this.reader = reader;
    this.provider = provider;
    this.screener = screener;
  }

  public Run run(Optional<LocalDate> requestedDate, int limit) {
    if (limit < 1) throw new IllegalArgumentException("limit must be at least 1");
    String source = provider.name();
    LocalDate date =
        requestedDate
            .or(() -> reader.latestDate(source, Interval.DAY))
            .orElseThrow(() -> new IllegalStateException("no candles from " + source + " yet"));
    Optional<Series> benchmark =
        reader.index(source, Interval.DAY, screener.benchmark(), date, LOOKBACK);
    if (benchmark.isPresent() && !date.equals(benchmark.get().lastDate())) {
      benchmark = Optional.empty();
    }
    final Optional<Series> benchmarkSeries = benchmark;

    List<DiscoveryScorer.Result> candidates = new ArrayList<>();
    Map<String, Integer> skipped = new TreeMap<>();
    int[] evaluated = {0};
    reader.forEachShare(
        source,
        Interval.DAY,
        date,
        LOOKBACK,
        screener.series(),
        share -> {
          String guard = screener.guard(share, date, LOOKBACK);
          if (guard != null) {
            skipped.merge(guard, 1, Integer::sum);
            return;
          }
          evaluated[0]++;
          DiscoveryScorer.score(share, benchmarkSeries).ifPresent(candidates::add);
        });
    candidates.sort(
        Comparator.comparing(DiscoveryScorer.Result::discoveryScore)
            .reversed()
            .thenComparing(DiscoveryScorer.Result::symbol));
    return new Run(
        date,
        source,
        evaluated[0],
        Map.copyOf(skipped),
        candidates.size(),
        candidates.stream().limit(limit).toList());
  }
}
