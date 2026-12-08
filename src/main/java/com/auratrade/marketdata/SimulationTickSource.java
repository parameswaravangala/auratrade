package com.auratrade.marketdata;

import java.time.Instant;

/** Deterministic synthetic observations. Does not publish events or write to a database. */
public final class SimulationTickSource {
  public enum Scenario {
    BREAKOUT,
    BREAKDOWN,
    SIDEWAYS,
    VOLUME_SPIKE
  }

  private final long instrumentId;
  private final double baseline;
  private final Instant start;
  private final Scenario scenario;
  private long sequence;
  private long volume;

  public SimulationTickSource(
      long instrumentId, double baseline, Instant start, Scenario scenario) {
    if (instrumentId <= 0 || !Double.isFinite(baseline) || baseline <= 0) {
      throw new IllegalArgumentException("positive instrument and baseline required");
    }
    this.instrumentId = instrumentId;
    this.baseline = baseline;
    this.start = java.util.Objects.requireNonNull(start);
    this.scenario = java.util.Objects.requireNonNull(scenario);
  }

  public synchronized LiveMarketTick next() {
    long step = sequence++;
    double progress = Math.min(step, 120L) / 120.0;
    double breakoutProgress = Math.min(Math.max(step - 899L, 0L), 120L) / 120.0;
    double change =
        switch (scenario) {
          case BREAKOUT -> 0.001 * progress + 0.04 * breakoutProgress;
          case BREAKDOWN -> -0.04 * progress;
          case SIDEWAYS, VOLUME_SPIKE -> 0.001 * Math.sin(step * 0.2);
        };
    boolean spike =
        (scenario == Scenario.VOLUME_SPIKE && step >= 30)
            || (scenario == Scenario.BREAKOUT && step >= 900 && step < 1020);
    volume = Math.addExact(volume, spike ? 5000 : 100);
    Instant time = start.plusSeconds(step);
    return new LiveMarketTick(
        instrumentId,
        "SIMULATION:" + instrumentId,
        time,
        time,
        time,
        baseline * (1 + change),
        volume);
  }
}
