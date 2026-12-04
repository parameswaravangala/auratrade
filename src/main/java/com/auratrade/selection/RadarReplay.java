package com.auratrade.selection;

import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.screener.Screen;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * The Radar (stored discovery ranking, ADR 0067, 0071) replayed day by day for portfolio backtests.
 * Pure. {@link #screen()} scores one share on one date with {@link DiscoveryScorer}; {@link
 * #selectDay} then applies the live day-level rules to every share scored that date: the
 * cross-sectional relative-strength tag, the minimum score and at least one tag, best score first
 * (the same rules as {@code OpportunityDiscoveryService.rankAll} and {@code qualify}).
 */
public final class RadarReplay {

  /** The entry-source name, the same as the paper accounts use (ADR 0083). */
  public static final String NAME = "discovery-radar";

  static final String SCORE = "discoveryScore";
  static final String RS = "relativeStrength60d";
  static final String TAGGED = "tagged";

  private RadarReplay() {}

  /** Scores every share it can; the day-level selection decides which ones count. */
  public static Screen screen() {
    return new Screen() {
      @Override
      public String name() {
        return NAME;
      }

      @Override
      public String description() {
        return "Radar: discovery score 60 or more with a pattern tag, best score first (ADR 0067)";
      }

      @Override
      public int lookback() {
        return OpportunityDiscoveryService.LOOKBACK;
      }

      @Override
      public boolean needsBenchmark() {
        return true;
      }

      @Override
      public Optional<Hit> evaluate(Series share, Context context) {
        return DiscoveryScorer.score(share, context.benchmark()).map(RadarReplay::hit);
      }
    };
  }

  static Screen.Hit hit(DiscoveryScorer.Result r) {
    Map<String, BigDecimal> metrics = new LinkedHashMap<>();
    metrics.put(SCORE, r.discoveryScore());
    if (r.relativeStrength60d() != null) {
      metrics.put(RS, r.relativeStrength60d());
    }
    metrics.put(TAGGED, r.strategyPatterns().isEmpty() ? BigDecimal.ZERO : BigDecimal.ONE);
    return new Screen.Hit(
        r.symbol(),
        r.name(),
        r.discoveryScore(),
        Map.copyOf(metrics),
        String.join(", ", r.strategyPatterns()));
  }

  /** The hit's 60-session relative strength, if the scorer had one. */
  public static Optional<BigDecimal> relativeStrength(Screen.Hit h) {
    return Optional.ofNullable(h.metrics().get(RS));
  }

  /**
   * The lowest relative strength that earns the leadership tag among {@code strengths} (every
   * scored share's value on one date): the top {@code LEADER_FRACTION}, as the live ranking does.
   * Doubles, so a run can keep one number per share and date; distinct values that are equal as
   * doubles are the only difference from the live BigDecimal rule.
   */
  public static OptionalDouble leaderCutoff(double[] strengths) {
    if (strengths.length == 0) {
      return OptionalDouble.empty();
    }
    double[] sorted = strengths.clone();
    Arrays.sort(sorted);
    int k =
        Math.max(
            0, (int) Math.ceil(sorted.length * OpportunityDiscoveryService.LEADER_FRACTION) - 1);
    return OptionalDouble.of(sorted[sorted.length - 1 - k]);
  }

  /**
   * Whether a hit can make the day's list at all: score high enough, and a tag or a chance of one.
   */
  public static boolean candidate(Screen.Hit h) {
    if (h.metrics().get(SCORE).compareTo(OpportunityDiscoveryService.DEFAULT_MIN_SCORE) < 0) {
      return false;
    }
    return h.metrics().get(TAGGED).signum() > 0
        || relativeStrength(h).map(rs -> rs.signum() > 0).orElse(false);
  }

  /**
   * The shares the Radar would have listed that evening, best first, at most {@code keep}.
   *
   * @param candidates hits that passed {@link #candidate}
   * @param cutoff {@link #leaderCutoff} over every share scored that date
   */
  public static List<Screen.Hit> selectDay(
      List<Screen.Hit> candidates, OptionalDouble cutoff, int keep) {
    return candidates.stream()
        .filter(RadarReplay::candidate)
        .filter(h ->
            h.metrics().get(TAGGED).signum() > 0
                || (cutoff.isPresent()
                    && relativeStrength(h)
                        .map(rs -> rs.signum() > 0 && rs.doubleValue() >= cutoff.getAsDouble())
                        .orElse(false)))
        .sorted(
            Comparator.comparing((Screen.Hit h) -> h.metrics().get(SCORE))
                .reversed()
                .thenComparing(Screen.Hit::symbol))
        .limit(keep)
        .toList();
  }
}
