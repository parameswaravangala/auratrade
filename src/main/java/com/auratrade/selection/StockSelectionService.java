package com.auratrade.selection;

import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.screener.ScreenerService;
import com.auratrade.strategy.DataRequirement;
import com.auratrade.strategy.Strategy;
import com.auratrade.strategy.StrategyContext;
import com.auratrade.strategy.StrategyEvaluation;
import com.auratrade.strategy.StrategyEvaluator;
import com.auratrade.strategy.StrategyRegistry;
import com.auratrade.strategy.StrategyVersion;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Runs every registered strategy (at its default version) over the NIFTY-style share list for one
 * session and ranks the results (plan slice P1). Reuses the screener's share guards, so stale,
 * short-history, illiquid and split-like shares are skipped the same way as today. Nothing here
 * writes to the database.
 */
@Service
public class StockSelectionService {

  /** The result with the session it was computed for and the source that supplied the candles. */
  public record Run(
      LocalDate asOf,
      String source,
      List<String> approvedStrategies,
      ScoringProfile profile,
      com.auratrade.strategy.MarketRegime.Snapshot regime,
      Selection.Result result) {}

  private static final int MIN_HISTORY = 21;

  private final CandleSeriesReader reader;
  private final MarketDataProvider provider;
  private final ScreenerService screener;
  private final List<StrategyVersion> versions;
  private final StrategyRegistry registry;
  private final Set<String> approved;
  private volatile Kept kept;

  private record Kept(LocalDate date, String source, String stamp, Run run) {}

  public StockSelectionService(
      CandleSeriesReader reader,
      MarketDataProvider provider,
      ScreenerService screener,
      StrategyRegistry registry,
      @Value("${auratrade.selection.approved-strategies:}") String approvedStrategies) {
    this.approved = parse(approvedStrategies);
    this.reader = reader;
    this.provider = provider;
    this.screener = screener;
    this.registry = registry;
    this.versions =
        registry.all().stream().map(s -> StrategyVersion.defaults(s, s.version())).toList();
  }

  /** Every registered strategy at its default version, in registry order. */
  public List<StrategyVersion> versions() {
    return versions;
  }

  /**
   * What evaluating one session needs: the date, how many candles a share must hand over, and the
   * benchmark context with its market regime.
   */
  public record Session(
      String source,
      LocalDate asOf,
      int lookback,
      int history,
      StrategyContext context,
      com.auratrade.strategy.MarketRegime.Snapshot regime) {}

  /** Every strategy's result for one share that has passed the screener's guard. */
  public List<StrategyEvaluation> evaluate(Series share, StrategyContext context) {
    List<StrategyEvaluation> evaluations = new ArrayList<>(versions.size());
    for (StrategyVersion v : versions) {
      evaluations.add(StrategyEvaluator.evaluate(strategy(v), v, share, context));
    }
    return evaluations;
  }

  /** Strategy ids whose gate has passed, sorted. */
  public List<String> approvedStrategies() {
    return approved.stream().sorted().toList();
  }

  /** The scoring profile that combines strategy scores. */
  public ScoringProfile profile() {
    return ScoringProfile.BALANCED_SWING;
  }

  /** Ranks one share on its own, which gives it the same combined score as a full run. */
  public Selection.Result rankOne(Selection.ShareEvaluations share) {
    return Selection.rank(List.of(share), 1, Map.of(), approved, profile());
  }

  /**
   * The newest session's full list, kept until a candle of that session changes. A pass over every
   * share takes about half a minute; concurrent callers wait for the same one.
   */
  public synchronized Run newest() {
    String source = provider.name();
    LocalDate date =
        reader
            .latestDate(source, Interval.DAY)
            .orElseThrow(() -> new IllegalStateException("no candles from " + source + " yet"));
    String stamp = reader.stamp(source, Interval.DAY, date);
    Kept k = kept;
    if (k == null
        || !k.date().equals(date)
        || !k.source().equals(source)
        || !k.stamp().equals(stamp)) {
      k = new Kept(date, source, stamp, run(Optional.of(date), Selection.MAX_SHORTLIST));
      kept = k;
    }
    return k.run();
  }

  public Run run(Optional<LocalDate> asOf, int limit) {
    Session session = prepare(asOf);
    LocalDate date = session.asOf();
    List<Selection.ShareEvaluations> shares = new ArrayList<>();
    Map<String, Integer> skipped = new TreeMap<>();
    reader.forEachShare(
        session.source(),
        Interval.DAY,
        date,
        session.history(),
        screener.series(),
        share -> {
          String guard = screener.guard(share, date, session.lookback());
          if (guard != null) {
            skipped.merge(guard, 1, Integer::sum);
            return;
          }
          shares.add(
              new Selection.ShareEvaluations(
                  share.instrumentId(),
                  share.symbol(),
                  share.name(),
                  evaluate(share, session.context())));
        });
    return new Run(
        date,
        session.source(),
        List.copyOf(approved),
        profile(),
        session.regime(),
        Selection.rank(shares, limit, skipped, approved, profile()));
  }

  /**
   * Fixes the session (the newest data when {@code asOf} is empty) and loads the benchmark. Fails
   * when a strategy needs the benchmark and it has no candle for that session.
   */
  public Session prepare(Optional<LocalDate> asOf) {
    String source = provider.name();
    LocalDate date =
        asOf.or(() -> reader.latestDate(source, Interval.DAY))
            .orElseThrow(() -> new IllegalStateException("no candles from " + source + " yet"));
    int lookback =
        versions.stream()
            .mapToInt(v -> strategy(v).lookback(v.parameters()))
            .max()
            .orElse(MIN_HISTORY);
    int history =
        Math.max(lookback, Math.max(MIN_HISTORY, com.auratrade.strategy.MarketRegime.MIN_HISTORY));

    Optional<Series> benchmark =
        reader.index(source, Interval.DAY, screener.benchmark(), date, history);
    boolean needsBenchmark =
        versions.stream().anyMatch(v -> strategy(v).requires().contains(DataRequirement.BENCHMARK));
    if (needsBenchmark) {
      if (benchmark.isEmpty() || !date.equals(benchmark.get().lastDate())) {
        throw new IllegalStateException(
            screener.benchmark()
                + " has no candle for "
                + date
                + "; load the benchmark history first");
      }
    }
    StrategyContext context = new StrategyContext(date, benchmark);
    return new Session(
        source,
        date,
        lookback,
        history,
        context,
        com.auratrade.strategy.MarketRegime.snapshot(context).orElse(null));
  }

  /** Comma-separated strategy ids whose gate has passed (ADR 0042). Blank means none. */
  static Set<String> parse(String csv) {
    if (csv == null || csv.isBlank()) {
      return Set.of();
    }
    return java.util.Arrays.stream(csv.split(","))
        .map(String::trim)
        .filter(s -> !s.isEmpty())
        .collect(java.util.stream.Collectors.toUnmodifiableSet());
  }

  private Strategy strategy(StrategyVersion v) {
    return registry.get(v.strategyId());
  }
}
