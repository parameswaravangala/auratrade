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
 * filter, not a validation; no tag has been backtested. The pass is slow (minutes over the whole
 * universe); {@link DiscoveryRankingService} stores it once per session (ADR 0071).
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

  /**
   * Every scored share of one session, tagged and best first: position i has rank i + 1.
   *
   * @param ranked all scored shares, including those that do not qualify
   */
  public record Ranking(
      LocalDate asOf,
      String source,
      int evaluated,
      Map<String, Integer> skipped,
      List<DiscoveryScorer.Result> ranked) {
    public Ranking {
      skipped = Map.copyOf(skipped);
      ranked = List.copyOf(ranked);
    }

    /** The ADR 0067 cut over this ranking, best first. */
    public Run qualify(BigDecimal minScore, int limit) {
      List<DiscoveryScorer.Result> qualified =
          ranked.stream().filter(r -> qualifies(r, minScore)).toList();
      return new Run(
          asOf,
          source,
          evaluated,
          skipped,
          ranked.size(),
          minScore,
          qualified.size(),
          qualified.stream().limit(limit).toList());
    }
  }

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

  /** The candle source discovery reads. */
  public String source() {
    return provider.name();
  }

  /** The latest stored daily session of {@link #source()}, if any. */
  public Optional<LocalDate> latestSession() {
    return reader.latestDate(source(), Interval.DAY);
  }

  public Run run(Optional<LocalDate> requestedDate, int limit) {
    return run(requestedDate, limit, DEFAULT_MIN_SCORE);
  }

  public Run run(Optional<LocalDate> requestedDate, int limit, BigDecimal minScore) {
    validate(limit, minScore);
    LocalDate date =
        requestedDate
            .or(this::latestSession)
            .orElseThrow(() -> new IllegalStateException("no candles from " + source() + " yet"));
    return rank(date).qualify(minScore, limit);
  }

  static void validate(int limit, BigDecimal minScore) {
    if (limit < 1) throw new IllegalArgumentException("limit must be at least 1");
    if (minScore.signum() < 0 || minScore.compareTo(BigDecimal.valueOf(100)) > 0)
      throw new IllegalArgumentException("minScore must be between 0 and 100");
  }

  /** Scores the whole universe for one session. Slow: minutes over the full universe. */
  public Ranking rank(LocalDate date) {
    String source = source();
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
    return new Ranking(date, source, evaluated[0], skipped, rankAll(candidates));
  }

  /**
   * Keeps shares with a score of at least {@code minScore} and at least one tag, best score first.
   * Pure, so it is unit tested directly.
   */
  static List<DiscoveryScorer.Result> qualify(
      List<DiscoveryScorer.Result> scored, BigDecimal minScore) {
    return rankAll(scored).stream().filter(r -> qualifies(r, minScore)).toList();
  }

  static boolean qualifies(DiscoveryScorer.Result r, BigDecimal minScore) {
    return r.discoveryScore().compareTo(minScore) >= 0 && !r.strategyPatterns().isEmpty();
  }

  /**
   * Adds the cross-sectional relative-strength tag to every scored share, then orders them by
   * score, best first (ties by symbol, then instrument id). Pure.
   */
  static List<DiscoveryScorer.Result> rankAll(List<DiscoveryScorer.Result> scored) {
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
        .sorted(
            Comparator.comparing(DiscoveryScorer.Result::discoveryScore)
                .reversed()
                .thenComparing(DiscoveryScorer.Result::symbol)
                .thenComparingLong(DiscoveryScorer.Result::instrumentId))
        .toList();
  }
}
