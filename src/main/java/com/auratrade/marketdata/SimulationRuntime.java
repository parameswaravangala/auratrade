package com.auratrade.marketdata;

import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Instant;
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
      LiveMarketTick latest) {}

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
    Instant start = clock.instant();
    source = new SimulationTickSource(instrumentId, baseline, start, nextScenario);
    scenario = nextScenario;
    speed = nextSpeed;
    observations = 0;
    latest = null;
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
    return new Status(state, scenario, speed, observations, latest);
  }

  synchronized void advance() {
    if (state != State.RUNNING) return;
    for (int i = 0; i < speed && observations < MAX_OBSERVATIONS; i++) {
      latest = source.next();
      observations++;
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
