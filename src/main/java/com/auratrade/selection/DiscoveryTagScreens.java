package com.auratrade.selection;

import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.screener.Screen;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Discovery pattern tags wrapped as {@link Screen}s so the screen backtest can replay them with the
 * same no-look-ahead window, guards and entry and exit rules (ADR 0067). Plain Java, no I/O.
 *
 * <p>Besides one screen per per-share tag there are two cross-sectional helpers that the backtest
 * finishes with a per-date filter:
 *
 * <ul>
 *   <li>{@value #BASELINE}: every eligible share, scored by its discovery score. Its "all matches"
 *       row is the average share, the control every tag must beat; its top-N row is "the N best
 *       discovery scores per date".
 *   <li>{@value DiscoveryScorer#RELATIVE_STRENGTH_LEADERSHIP}: every share with a relative
 *       strength, scored by it; the backtest keeps the top {@link #LEADER_FRACTION} with a positive
 *       value per date, which is the live rule.
 * </ul>
 */
public final class DiscoveryTagScreens {

  public static final String BASELINE = "all-eligible";
  public static final double LEADER_FRACTION = OpportunityDiscoveryService.LEADER_FRACTION;

  /** Same window the live discovery reads. */
  static final int LOOKBACK = 253;

  private DiscoveryTagScreens() {}

  /** Baseline first, then every tag in display order. */
  public static List<Screen> all() {
    List<Screen> screens = new ArrayList<>();
    screens.add(
        new TagScreen(
            BASELINE,
            "Every eligible share, ranked by discovery score (control)",
            r -> Optional.of(r.discoveryScore())));
    DiscoveryScorer.PATTERN_RULES.forEach((tag, rule) ->
        screens.add(
            tag.equals(DiscoveryScorer.RELATIVE_STRENGTH_LEADERSHIP)
                ? new TagScreen(tag, rule, r -> Optional.ofNullable(r.relativeStrength60d()))
                : new TagScreen(
                    tag,
                    rule,
                    r ->
                        r.strategyPatterns().contains(tag)
                            ? Optional.of(r.discoveryScore())
                            : Optional.empty())));
    return List.copyOf(screens);
  }

  /** The scorer's answer for one window; empty means the tag does not apply. */
  @FunctionalInterface
  private interface Rank {
    Optional<BigDecimal> score(DiscoveryScorer.Result result);
  }

  private record TagScreen(String name, String description, Rank rank) implements Screen {

    @Override
    public int lookback() {
      return LOOKBACK;
    }

    @Override
    public boolean needsBenchmark() {
      return true;
    }

    @Override
    public Optional<Hit> evaluate(Series share, Context context) {
      return LastScore.of(share, context)
          .flatMap(r ->
              rank.score(r)
                  .map(s ->
                      new Hit(
                          share.symbol(),
                          share.name(),
                          s,
                          Map.of("discoveryScore", r.discoveryScore()),
                          name)));
    }
  }

  /**
   * The replay asks every screen about the same window in turn on one thread, so the scorer runs
   * once per share and date instead of once per tag.
   */
  private static final class LastScore {
    private record Key(long instrumentId, LocalDate asOf, int bars) {}

    private record Entry(Key key, Optional<DiscoveryScorer.Result> result) {}

    private static final ThreadLocal<Entry> LAST = new ThreadLocal<>();

    static Optional<DiscoveryScorer.Result> of(Series share, Screen.Context context) {
      Key key = new Key(share.instrumentId(), context.asOf(), share.candles().size());
      Entry last = LAST.get();
      if (last != null && last.key().equals(key)) return last.result();
      Optional<DiscoveryScorer.Result> result = DiscoveryScorer.score(share, context.benchmark());
      LAST.set(new Entry(key, result));
      return result;
    }
  }
}
