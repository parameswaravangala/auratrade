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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Bounded playback preview. Deliberately not connected to the production event publisher. */
@Component
@Profile("simulation")
public final class SimulationRuntime {
  public enum State {
    STOPPED,
    RUNNING,
    PAUSED,
    COMPLETED,
    FAILED
  }

  public record Status(
      State state,
      SimulationTickSource.Scenario scenario,
      int speed,
      long observations,
      LiveMarketTick latest,
      long completedCandles,
      LiveCandleUpdate latestCompleted,
      List<IntradaySignal> signals,
      long publishedOpportunities,
      String error) {}

  private static final long MAX_OBSERVATIONS = 3600;
  private final Clock clock;
  private final JdbcClient jdbc;
  private final IntradayOpportunityRepository opportunities;
  private long publishedOpportunities;
  private String error;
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
      if (event instanceof IntradaySignal signal) {
        if (opportunities.save(
            signal, signal.candleTime().atZone(MarketZones.IST).toLocalDate(), clock.instant())) {
          publishedOpportunities++;
        }
        signals.add(signal);
      }
    });
  }

  public SimulationRuntime(
      Clock clock, JdbcClient jdbc, IntradayOpportunityRepository opportunities) {
    this.clock = clock;
    this.jdbc = jdbc;
    this.opportunities = opportunities;
    executor.scheduleWithFixedDelay(this::advanceSafely, 1, 1, TimeUnit.SECONDS);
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
    // A fresh synthetic identity per run avoids replay collisions and real-stock confusion.
    if (instrumentId <= 0 || !Double.isFinite(baseline) || baseline <= 0 || nextScenario == null) {
      throw new IllegalArgumentException("Invalid simulation parameters");
    }
    String symbol = "SIM-" + java.util.UUID.randomUUID();
    LocalDate date = start.atZone(MarketZones.IST).toLocalDate();
    long syntheticId =
        jdbc.sql(
                """
                insert into instrument (exchange, trading_symbol, series, segment, instrument_type,
                    name, tick_size, lot_size, first_seen_on, last_seen_on)
                values ('SIMULATION', :symbol, 'EQ', 'EQ', 'EQ', :name, 0.01, 1, :date, :date)
                returning id
                """)
            .param("symbol", symbol)
            .param("name", "SIMULATED " + nextScenario.name() + " reference " + instrumentId)
            .param("date", date)
            .query(Long.class)
            .single();
    source = new SimulationTickSource(syntheticId, baseline, start, nextScenario);
    publishedOpportunities = 0;
    error = null;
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
        List.copyOf(signals), publishedOpportunities, error);
  }

  private synchronized void advanceSafely() {
    try {
      advance();
    } catch (RuntimeException failure) {
      state = State.FAILED;
      error = "Simulation processing failed: " + failure.getClass().getSimpleName();
      source = null;
    }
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
