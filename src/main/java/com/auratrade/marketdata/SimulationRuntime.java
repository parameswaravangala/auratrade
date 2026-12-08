package com.auratrade.marketdata;

import com.auratrade.platform.time.MarketZones;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Bounded playback preview. Deliberately not connected to the production event publisher. */
@Component
@Profile("simulation")
public final class SimulationRuntime {
  public enum State {
    STOPPED,
    RUNNING,
    PAUSED,
    COMPLETED
  }

  public record Status(
      State state,
      SimulationTickSource.Scenario scenario,
      int speed,
      long observations,
      LiveMarketTick latest,
      long completedCandles,
      LiveCandleUpdate latestCompleted,
      List<IntradaySignal> signals) {}

  private static final long MAX_OBSERVATIONS = 3600;
  private final Clock clock;
  private final ScheduledExecutorService executor =
      Executors.newSingleThreadScheduledExecutor(
          Thread.ofPlatform().daemon().name("simulation-preview").factory());
  private State state = State.STOPPED;
  private SimulationTickSource source;
  private SimulationTickSource.Scenario scenario;
  private int speed = 1;
  private long observations;
  private LiveMarketTick latest;
  private IntradayCandleAggregator candles = new IntradayCandleAggregator();
  private final List<IntradaySignal> signals = new ArrayList<>();
  private IntradaySignalEngine detector = newDetector();
  private long completedCandles;
  private LiveCandleUpdate latestCompleted;

  private IntradaySignalEngine newDetector() {
    return new IntradaySignalEngine(event -> {
      if (event instanceof IntradaySignal signal) signals.add(signal);
    });
  }

  public SimulationRuntime(Clock clock) {
    this.clock = clock;
    executor.scheduleWithFixedDelay(this::advance, 1, 1, TimeUnit.SECONDS);
  }

  public synchronized Status start(
      long instrumentId, double baseline, SimulationTickSource.Scenario nextScenario, int nextSpeed) {
    if (state == State.RUNNING || state == State.PAUSED) {
      throw new IllegalStateException("Stop the current playback first");
    }
    if (nextSpeed != 1 && nextSpeed != 5 && nextSpeed != 10 && nextSpeed != 50
        && nextSpeed != 100) {
      throw new IllegalArgumentException("Unsupported playback speed");
    }
    Instant start =
        LocalDate.now(clock.withZone(MarketZones.IST))
            .atTime(LocalTime.of(9, 15))
            .atZone(MarketZones.IST)
            .toInstant();
    source = new SimulationTickSource(instrumentId, baseline, start, nextScenario);
    scenario = nextScenario;
    speed = nextSpeed;
    observations = 0;
    latest = null;
    candles = new IntradayCandleAggregator();
    signals.clear();
    detector = newDetector();
    completedCandles = 0;
    latestCompleted = null;
    state = State.RUNNING;
    return status();
  }

  public synchronized Status pause() {
    if (state == State.RUNNING) state = State.PAUSED;
    return status();
  }

  public synchronized Status resume() {
    if (state == State.PAUSED) state = State.RUNNING;
    return status();
  }

  public synchronized Status stop() {
    state = State.STOPPED;
    source = null;
    return status();
  }

  public synchronized Status status() {
    return new Status(
        state, scenario, speed, observations, latest, completedCandles, latestCompleted,
        List.copyOf(signals));
  }

  synchronized void advance() {
    if (state != State.RUNNING) return;
    for (int i = 0; i < speed && observations < MAX_OBSERVATIONS; i++) {
      latest = source.next();
      observations++;
      for (var update : candles.onTick(latest)) {
        if (update.completed()) {
          completedCandles++;
          if (update.interval() == Interval.MINUTE_1) latestCompleted = update;
        }
        detector.onCandle(update);
      }
    }
    if (observations == MAX_OBSERVATIONS) {
      state = State.COMPLETED;
      source = null;
    }
  }

  @PreDestroy
  void close() {
    executor.shutdownNow();
    stop();
  }
}
