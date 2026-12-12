package com.auratrade.paperbroker;

import com.auratrade.screener.ScreenerService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The Radar as an account's entry source, in place of a screen: entries come from the newest stored
 * discovery ranking (ADR 0071), the same list the Opportunity Radar shows. An account picks it by
 * the screen name {@link #NAME}. It is not a {@code Screen}, so it never enters backtests or the
 * strategy gate; it has no backtest evidence.
 */
public interface RadarEntries {

  /** The name an account uses in place of a screen. */
  String NAME = "discovery-radar";

  /** For the settings form, next to the screens. */
  ScreenerService.ScreenInfo INFO =
      new ScreenerService.ScreenInfo(
          NAME,
          "Radar: the best-ranked shares of the stored discovery ranking for the session (score 60"
              + " or more with a pattern tag, ADR 0067). Failed its backtest 2026-12-04 (4 of 6"
              + " checks); forward test only.",
          0);

  /** One share of the ranking, best first. */
  record Candidate(
      long instrumentId, String symbol, int rank, BigDecimal score, List<String> tags) {}

  record Ranking(
      int evaluated, int qualified, Map<String, Integer> skipped, List<Candidate> shortlist) {}

  /**
   * The best {@code limit} shares that qualify on session {@code d}, or empty when that session's
   * ranking is not stored yet (the caller then waits; it never falls back to an older session).
   */
  Optional<Ranking> top(LocalDate d, int limit);

  /** No ranking at all: a Radar account proposes nothing. */
  RadarEntries NONE = (d, limit) -> Optional.empty();

  static boolean isRadar(String screen) {
    return NAME.equals(screen);
  }
}
