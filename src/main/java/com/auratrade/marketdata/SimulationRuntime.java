package com.auratrade.marketdata;

import com.auratrade.intelligence.FullMarketReplay;
import com.auratrade.platform.time.MarketZones;
import com.auratrade.platform.time.ReplayMarketClock;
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
import org.springframework.context.ApplicationEventPublisher;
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
      List<IntradayResearchPlan> researchPlans,
      List<PlanAlert> alerts,
      String error,
      String replaySource,
      LocalDate replayDate,
      int replayTotal,
      Instant marketTime,
      boolean fullMarket,
      long canonicalPublished,
      long canonicalExpired,
      long canonicalInvalidated) {}

  public record PlanAlert(long id, long opportunityId, String eventType, Instant marketAt) {}

  private static final long MAX_OBSERVATIONS = 3600;
  private final Clock clock;
  private final ReplayMarketClock marketClock;
  private final FullMarketReplay fullMarketReplay;
  private FullMarketReplay.Session fullSession;
  private long canonicalPublished;
  private long canonicalExpired;
  private long canonicalInvalidated;
  private final JdbcClient jdbc;
  private final SimulationMasterData master;
  private final TradingCalendar calendar;
  private final SimulationIdentityStore identities;
  private final ApplicationEventPublisher events;
  private final IntradayOpportunityRepository opportunities;
  private final IntradayOpportunityService lifecycle;
  private Long activeBreakoutId;
  private Long syntheticInstrumentId;
  private List<Candle> replay = List.of();
  private String replaySource;
  private LocalDate replayDate;
  private int replayIndex;
  private final List<IntradayResearchPlan> researchPlans = new ArrayList<>();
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
        if (signal.type() == IntradaySignal.Type.FAILED_BREAKOUT) {
          if (activeBreakoutId != null) {
            var current = opportunities.findById(activeBreakoutId).orElseThrow();
            if (java.util.Set.of("DISCOVERED", "QUALIFIED", "CONFIRMED")
                .contains(current.state())) {
              lifecycle.transition(
                  current.id(), current.state(), "INVALIDATED", "simulation", signal.rationale());
            }
            activeBreakoutId = null;
          }
        } else {
          if (opportunities.save(
              signal, signal.candleTime().atZone(MarketZones.IST).toLocalDate(), clock.instant())) {
            publishedOpportunities++;
          }
          long opportunityId =
              jdbc.sql(
                      """
                      select id from intraday_opportunity
                      where instrument_id = :instrument and signal_type = :type
                        and candle_time = :time
                      """)
                  .param("instrument", signal.instrumentId())
                  .param("type", signal.type().name())
                  .param("time", java.sql.Timestamp.from(signal.candleTime()))
                  .query(Long.class)
                  .single();
          if (signal.type() == IntradaySignal.Type.OPENING_RANGE_BREAKOUT) {
            activeBreakoutId = opportunityId;
          }
          if (latestCompleted != null) {
            IntradayResearchPlan.evaluate(signal, latestCompleted)
                .ifPresent(plan -> persistPlan(opportunityId, plan));
          }
        }
        signals.add(signal);
      }
    });
  }

  public SimulationRuntime(
      Clock clock,
      JdbcClient jdbc,
      IntradayOpportunityRepository opportunities,
      IntradayOpportunityService lifecycle,
      SimulationMasterData master,
      TradingCalendar calendar,
      SimulationIdentityStore identities,
      ApplicationEventPublisher events,
      ReplayMarketClock marketClock,
      FullMarketReplay fullMarketReplay) {
    this.clock = clock;
    this.marketClock = marketClock;
    this.fullMarketReplay = fullMarketReplay;
    this.jdbc = jdbc;
    this.opportunities = opportunities;
    this.lifecycle = lifecycle;
    this.master = master;
    this.calendar = calendar;
    this.identities = identities;
    this.events = events;
    executor.scheduleWithFixedDelay(this::advanceSafely, 1, 1, TimeUnit.SECONDS);
  }

  public synchronized Status start(
      long instrumentId,
      double baseline,
      SimulationTickSource.Scenario nextScenario,
      int nextSpeed) {
    if (state == State.RUNNING || state == State.PAUSED) {
      throw new IllegalStateException("Stop the current playback first");
    }
    if (nextSpeed != 1
        && nextSpeed != 5
        && nextSpeed != 10
        && nextSpeed != 50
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
    fullSession = null;
    canonicalPublished = 0;
    canonicalExpired = 0;
    canonicalInvalidated = 0;
    syntheticInstrumentId = syntheticId;
    source = new SimulationTickSource(syntheticId, baseline, start, nextScenario);
    replay = List.of();
    replaySource = null;
    replayDate = null;
    replayIndex = 0;
    publishedOpportunities = 0;
    activeBreakoutId = null;
    error = null;
    scenario = nextScenario;
    speed = nextSpeed;
    observations = 0;
    latest = null;
    candles = new IntradayCandleAggregator();
    signals.clear();
    researchPlans.clear();
    detector = newDetector();
    completedCandles = 0;
    latestCompleted = null;
    marketClock.begin(start);
    state = State.RUNNING;
    return status();
  }

  public synchronized Status startReplay(
      long instrumentId, LocalDate date, String provider, int nextSpeed) {
    if (state == State.RUNNING || state == State.PAUSED) {
      throw new IllegalStateException("Stop the current playback first");
    }
    if (instrumentId <= 0
        || date == null
        || provider == null
        || provider.isBlank()
        || !date.isBefore(LocalDate.now(clock.withZone(MarketZones.IST)))) {
      throw new IllegalArgumentException(
          "A historical instrument, source and past date are required");
    }
    if (!calendar.covers(date.getYear())
        || !calendar.isTradingDay(date)
        || calendar.isSpecialSession(date)) {
      throw new IllegalArgumentException("Replay requires a covered regular trading session");
    }
    var identity = master.identity(instrumentId);
    Instant open = date.atTime(9, 15).atZone(MarketZones.IST).toInstant();
    List<Candle> stored = master.minutes(instrumentId, date, provider);
    validateReplay(stored, open);
    start(
        instrumentId,
        stored.getFirst().open().doubleValue(),
        SimulationTickSource.Scenario.SIDEWAYS,
        nextSpeed);
    try {
      identities.bind(syntheticInstrumentId, identity, date, provider, clock.instant());
    } catch (RuntimeException failure) {
      state = State.FAILED;
      source = null;
      error = "Unable to persist historical replay identity";
      throw failure;
    }
    source = null;
    scenario = null;
    replay = List.copyOf(stored);
    replaySource = provider;
    replayDate = date;
    marketClock.begin(open);
    return status();
  }

  public synchronized Status startFullMarket(LocalDate date, int nextSpeed) {
    if (state == State.RUNNING || state == State.PAUSED) {
      throw new IllegalStateException("Stop the current playback first");
    }
    if (date == null
        || !date.isBefore(LocalDate.now(clock.withZone(MarketZones.IST)))
        || !calendar.covers(date.getYear())
        || !calendar.isTradingDay(date)
        || calendar.isSpecialSession(date)
        || !java.util.Set.of(1, 5, 10, 50, 100).contains(nextSpeed)) {
      throw new IllegalArgumentException("Historical regular session and supported speed required");
    }
    fullSession = fullMarketReplay.prepare(date);
    syntheticInstrumentId = null;
    replay = List.of();
    replaySource = "UPSTOX";
    replayDate = date;
    replayIndex = 0;
    canonicalPublished = 0;
    canonicalExpired = 0;
    canonicalInvalidated = 0;
    publishedOpportunities = 0;
    activeBreakoutId = null;
    error = null;
    scenario = null;
    source = null;
    speed = nextSpeed;
    observations = 0;
    completedCandles = 0;
    latest = null;
    latestCompleted = null;
    signals.clear();
    researchPlans.clear();
    marketClock.begin(date.atTime(9, 15).atZone(MarketZones.IST).toInstant());
    state = State.RUNNING;
    return status();
  }

  static void validateReplay(List<Candle> stored, Instant open) {
    if (stored.size() != 375) {
      throw new IllegalArgumentException("Replay requires all 375 regular-session minute candles");
    }
    for (int i = 0; i < stored.size(); i++) {
      Candle bar = stored.get(i);
      if (!bar.ts().equals(open.plusSeconds(i * 60L))
          || bar.volume() < 0
          || bar.low().signum() <= 0
          || bar.high().compareTo(bar.open().max(bar.close())) < 0
          || bar.low().compareTo(bar.open().min(bar.close())) > 0) {
        throw new IllegalArgumentException("Invalid or missing historical candle at minute " + i);
      }
    }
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
    if (state == State.RUNNING || state == State.PAUSED) finishPlans();
    state = State.STOPPED;
    source = null;
    return status();
  }

  public synchronized Status status() {
    return new Status(
        state,
        scenario,
        speed,
        observations,
        latest,
        completedCandles,
        latestCompleted,
        List.copyOf(signals),
        publishedOpportunities,
        List.copyOf(researchPlans),
        alerts(),
        error,
        replaySource,
        replayDate,
        fullSession == null ? replay.size() : FullMarketReplay.MINUTES,
        marketClock.currentOrNull(),
        fullSession != null,
        canonicalPublished,
        canonicalExpired,
        canonicalInvalidated);
  }

  private void persistPlan(long opportunityId, IntradayResearchPlan plan) {
    int inserted =
        jdbc.sql(
                """
                insert into simulation_research_plan
                  (opportunity_id, observed_at, valid_until, entry, max_entry, stop,
                   target, invalidation, rule_score, recorded_at)
                select o.id, :observed, :expiry, :entry, :max, :stop,
                       :target, :invalidation, :score, :recorded
                from intraday_opportunity o join instrument i on i.id = o.instrument_id
                where o.id = :id and i.exchange = 'SIMULATION'
                on conflict (opportunity_id) do nothing
                """)
            .param("id", opportunityId)
            .param("observed", java.sql.Timestamp.from(plan.observedAt()))
            .param("expiry", java.sql.Timestamp.from(plan.validUntil()))
            .param("entry", plan.entry())
            .param("max", plan.maxEntry())
            .param("stop", plan.stop())
            .param("target", plan.target())
            .param("invalidation", plan.invalidation())
            .param("score", plan.ruleScore())
            .param("recorded", java.sql.Timestamp.from(clock.instant()))
            .update();
    if (inserted == 1) researchPlans.add(plan);
  }

  private List<PlanAlert> alerts() {
    if (syntheticInstrumentId == null) return List.of();
    return jdbc.sql(
            """
            select a.id, a.opportunity_id, a.event_type, a.market_at
            from simulation_plan_alert a
            join intraday_opportunity o on o.id = a.opportunity_id
            where o.instrument_id = :instrument
            order by a.id
            """)
        .param("instrument", syntheticInstrumentId)
        .query((rs, row) ->
            new PlanAlert(
                rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getTimestamp(4).toInstant()))
        .list();
  }

  private void updatePlans(Candle candle) {
    if (syntheticInstrumentId == null) return;
    jdbc.sql(
            """
            update simulation_research_plan p
            set state = case when p.valid_until <= :at then 'EXPIRED' else 'INVALIDATED' end,
                state_market_at = :at
            from intraday_opportunity o
            where o.id = p.opportunity_id and o.instrument_id = :instrument
              and p.state = 'PUBLISHED' and p.observed_at < :at
              and (p.valid_until <= :at or :close < p.invalidation)
            """)
        .param("instrument", syntheticInstrumentId)
        .param("at", java.sql.Timestamp.from(candle.ts().plusSeconds(60)))
        .param("close", candle.close())
        .update();
  }

  private void finishPlans() {
    if (syntheticInstrumentId == null || (latest == null && latestCompleted == null)) return;
    jdbc.sql(
            """
            update simulation_research_plan p
            set state = 'STOPPED', state_market_at = :at
            from intraday_opportunity o
            where o.id = p.opportunity_id and o.instrument_id = :instrument
              and p.state = 'PUBLISHED'
            """)
        .param("instrument", syntheticInstrumentId)
        .param(
            "at",
            java.sql.Timestamp.from(
                latest == null
                    ? latestCompleted.candle().ts().plusSeconds(60)
                    : latest.eventTime()))
        .update();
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
    if (fullSession != null) {
      advanceFullMarket();
      return;
    }
    if (replaySource != null) {
      advanceReplay();
      return;
    }
    for (int i = 0; i < speed && observations < MAX_OBSERVATIONS; i++) {
      latest = source.next();
      marketClock.advanceTo(latest.eventTime());
      observations++;
      for (var update : candles.onTick(latest)) {
        if (update.completed()) {
          completedCandles++;
          if (update.interval() == Interval.MINUTE_1) latestCompleted = update;
        }
        detector.onCandle(update);
        if (update.completed() && update.interval() == Interval.MINUTE_1) {
          updatePlans(update.candle());
        }
      }
    }
    if (observations == MAX_OBSERVATIONS) {
      finishPlans();
      state = State.COMPLETED;
      source = null;
    }
  }

  private void advanceFullMarket() {
    for (int i = 0; i < speed && replayIndex < FullMarketReplay.MINUTES; i++) {
      var result = fullMarketReplay.evaluate(fullSession, replayIndex);
      replayIndex++;
      observations++;
      completedCandles += 500;
      canonicalPublished += result.published();
      canonicalExpired += result.expired();
      canonicalInvalidated += result.invalidated();
    }
    if (replayIndex == FullMarketReplay.MINUTES) state = State.COMPLETED;
  }

  private void advanceReplay() {
    // Speed is measured in historical minutes per wall-clock second, not fabricated ticks.
    for (int i = 0; i < speed && replayIndex < replay.size(); i++) {
      Candle bar = replay.get(replayIndex++);
      marketClock.advanceTo(bar.ts().plusSeconds(60));
      observations++;
      completedCandles++;
      latestCompleted =
          new LiveCandleUpdate(
              syntheticInstrumentId,
              Interval.MINUTE_1,
              bar,
              true,
              true,
              LiveCandleUpdate.Origin.REPLAY);
      detector.onCandle(latestCompleted);
      events.publishEvent(
          new HistoricalCandleObserved(latestCompleted, replaySource, marketClock.instant()));
      updatePlans(bar);
    }
    if (replayIndex == replay.size()) {
      finishPlans();
      state = State.COMPLETED;
    }
  }

  @PreDestroy
  void close() {
    executor.shutdownNow();
    stop();
  }
}
