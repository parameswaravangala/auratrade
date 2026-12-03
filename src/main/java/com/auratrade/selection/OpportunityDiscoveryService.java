package com.auratrade.selection;

import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.screener.ScreenerService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.stereotype.Service;

/**
 * Full-universe OHLCV discovery pass. Independent of the strategy pass gate and trade readiness.
 *
 * <p>Every eligible share is scored, but only shares that qualify are returned (ADR 0067): a
 * discovery score of at least {@code minScore} and at least one pattern tag. Qualifying is a
 * filter, not a validation; no tag has been backtested.
 */
@Service
public class OpportunityDiscoveryService {
  public record Run(
      LocalDate asOf,
      String source,
      int evaluated,
      Map<String, Integer> skipped,
      int scored,
      BigDecimal minScore,
      int discovered,
      List<DiscoveryScorer.Result> candidates) {}

  public static final BigDecimal DEFAULT_MIN_SCORE = new BigDecimal("60");

  /** Share of scored shares, by 60-session relative strength, that earns the leadership tag. */
  static final double LEADER_FRACTION = 0.10;

  /** Sessions of history read per share; the stock overview reads the same. */
  static final int LOOKBACK = 253;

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
    return run(requestedDate, limit, DEFAULT_MIN_SCORE);
  }

  public Run run(Optional<LocalDate> requestedDate, int limit, BigDecimal minScore) {
    if (limit < 1) throw new IllegalArgumentException("limit must be at least 1");
    if (minScore.signum() < 0 || minScore.compareTo(BigDecimal.valueOf(100)) > 0)
      throw new IllegalArgumentException("minScore must be between 0 and 100");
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
    List<DiscoveryScorer.Result> qualified = qualify(candidates, minScore);
    return new Run(
        date,
        source,
        evaluated[0],
        Map.copyOf(skipped),
        candidates.size(),
        minScore,
        qualified.size(),
        qualified.stream().limit(limit).toList());
  }

  /**
   * Adds the cross-sectional relative-strength tag, then keeps shares with a score of at least
   * {@code minScore} and at least one tag, best score first. Pure, so it is unit tested directly.
   */
  static List<DiscoveryScorer.Result> qualify(
      List<DiscoveryScorer.Result> scored, BigDecimal minScore) {
    List<BigDecimal> strengths =
        scored.stream()
            .map(DiscoveryScorer.Result::relativeStrength60d)
            .filter(Objects::nonNull)
            .sorted(Comparator.reverseOrder())
            .toList();
    Optional<BigDecimal> leaderCutoff =
        strengths.isEmpty()
            ? Optional.empty()
            : Optional.of(
                strengths.get(
                    Math.max(0, (int) Math.ceil(strengths.size() * LEADER_FRACTION) - 1)));
    return scored.stream()
        .map(r -> {
          BigDecimal rs = r.relativeStrength60d();
          boolean leader =
              rs != null
                  && rs.signum() > 0
                  && leaderCutoff.map(c -> rs.compareTo(c) >= 0).orElse(false);
          return leader
              ? DiscoveryScorer.withPattern(r, DiscoveryScorer.RELATIVE_STRENGTH_LEADERSHIP)
              : r;
        })
        .filter(r -> r.discoveryScore().compareTo(minScore) >= 0)
        .filter(r -> !r.strategyPatterns().isEmpty())
        .sorted(
            Comparator.comparing(DiscoveryScorer.Result::discoveryScore)
                .reversed()
                .thenComparing(DiscoveryScorer.Result::symbol))
        .toList();
  }
}
