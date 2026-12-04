package com.auratrade.backtest;

import com.auratrade.screener.Screen;
import java.time.LocalDate;
import java.util.List;

/**
 * An entry source whose daily list depends on every share scored that day, such as the Radar (ADR
 * 0083): a share's own result is not enough, because a cross-sectional rule (for example "top 10%
 * by relative strength") decides. One instance serves one simulation run; it may keep state.
 */
public interface RankedSource {

  /** Scores one share on one date, like a screen. */
  Screen screen();

  /** Sees every hit of every share, from any thread, before {@link #candidate}. */
  void observe(LocalDate date, Screen.Hit hit);

  /** Whether a hit can be selected at all; the others are dropped to save memory. */
  boolean candidate(Screen.Hit hit);

  /**
   * The day's list from the kept hits, best first, at most {@code keep}. Called once per date after
   * every share was replayed.
   */
  List<Screen.Hit> select(LocalDate date, List<Screen.Hit> kept, int keep);
}
