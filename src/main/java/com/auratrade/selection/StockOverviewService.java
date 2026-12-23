package com.auratrade.selection;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.marketdata.InstrumentRepository;
import com.auratrade.marketdata.Interval;
import com.auratrade.screener.ScreenerService;
import com.auratrade.strategy.MarketRegime;
import com.auratrade.strategy.StrategyEvaluation;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * One share's research overview for one session: every strategy's result, the combined score, the
 * discovery score with its factors, and the market regime. It runs the same code as {@link
 * StockSelectionService} and {@link OpportunityDiscoveryService} for a single share, so the numbers
 * match theirs. Rank needs every share and is not computed here. Read-only.
 */
@Service
public class StockOverviewService {

  /**
   * @param indices index codes whose current snapshot lists the share (NIFTY500 today)
   * @param lastBar the newest daily bar on or before {@code asOf}
   * @param previousBar the bar before it, or null
   * @param selectionSkip why strategies were not evaluated (a screener guard), or null
   * @param combinedScore the scoring profile's combined score; null unless an approved strategy
   *     passed
   * @param passedStrategies approved strategies that passed, as strategy references
   * @param discoverySkip why discovery did not score the share, or null
   * @param discovery the discovery result, without the cross-sectional leadership tag; null when
   *     skipped
   */
  public record Overview(
      LocalDate asOf,
      String source,
      long instrumentId,
      String symbol,
      String name,
      List<String> indices,
      Candle lastBar,
      Candle previousBar,
      List<String> approvedStrategies,
      ScoringProfile profile,
      MarketRegime.Snapshot regime,
      String selectionSkip,
      List<StrategyEvaluation> evaluations,
      BigDecimal combinedScore,
      List<String> passedStrategies,
      String discoverySkip,
      DiscoveryScorer.Result discovery) {}

  /** Discovery skip reason when the scorer returns nothing (too little history). */
  static final String NOT_SCORED = "NOT_SCORED";

  /** The share trades outside the series the strategies cover (EQ). */
  static final String OTHER_SERIES = "outside the screened series";

  private final CandleSeriesReader reader;
  private final ScreenerService screener;
  private final StockSelectionService selection;
  private final InstrumentRepository instruments;

  public StockOverviewService(
      CandleSeriesReader reader,
      ScreenerService screener,
      StockSelectionService selection,
      InstrumentRepository instruments) {
    this.instruments = instruments;
    this.reader = reader;
    this.screener = screener;
    this.selection = selection;
  }

  /** Empty when no active share has this symbol or it has no candles up to the session. */
  public Optional<Overview> overview(String symbol, Optional<LocalDate> asOf) {
    StockSelectionService.Session session = selection.prepare(asOf);
    String key = symbol.trim().toUpperCase();
    Optional<Long> id = reader.shareId(key, screener.series());
    boolean screened = id.isPresent();
    if (!screened) {
      // Still a share people hold and look at, for example one NSE moved to BE: prices, no scores.
      id = reader.shareId(key, CandleSeriesReader.SHARE_SERIES);
    }
    if (id.isEmpty()) {
      return Optional.empty();
    }
    int lookback = Math.max(session.history(), OpportunityDiscoveryService.LOOKBACK);
    List<Series> found = new ArrayList<>(1);
    reader.forEachInstrument(
        session.source(), Interval.DAY, session.asOf(), lookback, List.of(id.get()), found::add);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    Optional<Series> benchmark =
        reader.index(
            session.source(),
            Interval.DAY,
            screener.benchmark(),
            session.asOf(),
            OpportunityDiscoveryService.LOOKBACK);
    return Optional.of(compose(found.get(0), session, benchmark, screened));
  }

  private Overview compose(
      Series full,
      StockSelectionService.Session session,
      Optional<Series> benchmark,
      boolean screened) {
    LocalDate date = session.asOf();
    List<Candle> bars = full.candles();

    Series forSelection = tail(full, session.history());
    String selectionSkip =
        screened ? screener.guard(forSelection, date, session.lookback()) : OTHER_SERIES;
    List<StrategyEvaluation> evaluations = List.of();
    BigDecimal combined = null;
    List<String> passed = List.of();
    if (selectionSkip == null) {
      evaluations = selection.evaluate(forSelection, session.context());
      Selection.Result ranked =
          selection.rankOne(
              new Selection.ShareEvaluations(
                  full.instrumentId(), full.symbol(), full.name(), evaluations));
      if (!ranked.shortlist().isEmpty()) {
        combined = ranked.shortlist().get(0).combinedScore();
        passed = ranked.shortlist().get(0).passedStrategies();
      }
    }

    Series forDiscovery = tail(full, OpportunityDiscoveryService.LOOKBACK);
    String discoverySkip =
        screened
            ? screener.guard(forDiscovery, date, OpportunityDiscoveryService.LOOKBACK)
            : OTHER_SERIES;
    DiscoveryScorer.Result discovery = null;
    if (discoverySkip == null) {
      Optional<Series> sameDay = benchmark.filter(b -> date.equals(b.lastDate()));
      discovery = DiscoveryScorer.score(forDiscovery, sameDay).orElse(null);
      if (discovery == null) {
        discoverySkip = NOT_SCORED;
      }
    }

    return new Overview(
        date,
        session.source(),
        full.instrumentId(),
        full.symbol(),
        full.name(),
        instruments.indexMemberships(full.instrumentId()),
        bars.get(bars.size() - 1),
        bars.size() > 1 ? bars.get(bars.size() - 2) : null,
        selection.approvedStrategies(),
        selection.profile(),
        session.regime(),
        selectionSkip,
        evaluations,
        combined,
        passed,
        discoverySkip,
        discovery);
  }

  /** The newest {@code n} candles, as the full-universe runs would have read them. */
  static Series tail(Series s, int n) {
    List<Candle> c = s.candles();
    return c.size() <= n
        ? s
        : new Series(s.instrumentId(), s.symbol(), s.name(), c.subList(c.size() - n, c.size()));
  }
}
