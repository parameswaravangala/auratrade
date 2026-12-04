package com.auratrade.backtest;

import com.auratrade.screener.Screen;
import com.auratrade.selection.RadarReplay;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The Radar as a portfolio entry source (ADR 0083): every share is scored each date, the day's
 * relative-strength cutoff is taken over all of them, and {@link RadarReplay#selectDay} picks the
 * list. One instance per run; it keeps one double per share and date for the cutoff.
 */
final class RadarRankedSource implements RankedSource {

  private final Screen screen = RadarReplay.screen();
  private final Map<LocalDate, Strengths> strengths = new ConcurrentHashMap<>();

  @Override
  public Screen screen() {
    return screen;
  }

  @Override
  public void observe(LocalDate date, Screen.Hit hit) {
    RadarReplay.relativeStrength(hit)
        .ifPresent(
            rs -> strengths.computeIfAbsent(date, d -> new Strengths()).add(rs.doubleValue()));
  }

  @Override
  public boolean candidate(Screen.Hit hit) {
    return RadarReplay.candidate(hit);
  }

  @Override
  public List<Screen.Hit> select(LocalDate date, List<Screen.Hit> kept, int keep) {
    Strengths s = strengths.get(date);
    double[] values = s == null ? new double[0] : s.values();
    return RadarReplay.selectDay(kept, RadarReplay.leaderCutoff(values), keep);
  }

  /** A growable array of doubles; adds are synchronized because shares replay in parallel. */
  private static final class Strengths {
    private double[] values = new double[64];
    private int size;

    synchronized void add(double v) {
      if (size == values.length) {
        values = java.util.Arrays.copyOf(values, size * 2);
      }
      values[size++] = v;
    }

    synchronized double[] values() {
      return java.util.Arrays.copyOf(values, size);
    }
  }
}
