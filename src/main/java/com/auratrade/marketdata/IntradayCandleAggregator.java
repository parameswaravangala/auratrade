package com.auratrade.marketdata;

import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory 1m candle aggregation with derived 3m, 5m, 15m and 30m bars.
 * State is isolated per instrument; no database, network or blocking work runs on the tick path.
 */
public final class IntradayCandleAggregator {

  private static final LocalTime OPEN = LocalTime.of(9, 15);
  private static final LocalTime CLOSE = LocalTime.of(15, 30);
  private static final List<Interval> DERIVED =
      List.of(Interval.MINUTE_3, Interval.MINUTE_5, Interval.MINUTE_15, Interval.MINUTE_30);

  private final Map<Long, InstrumentState> states = new ConcurrentHashMap<>();

  /** Accepts one normalized trade and returns provisional and completed candle updates. */
  public List<LiveCandleUpdate> onTick(LiveMarketTick tick) {
    var local = tick.eventTime().atZone(MarketZones.IST);
    LocalTime time = local.toLocalTime();
    if (time.isBefore(OPEN) || !time.isBefore(CLOSE)) return List.of();

    int minuteOffset = (int) Duration.between(OPEN, time).toMinutes();
    Instant minuteStart =
        local.toLocalDate()
            .atTime(OPEN)
            .plusMinutes(minuteOffset)
            .atZone(MarketZones.IST)
            .toInstant();

    InstrumentState state =
        states.computeIfAbsent(tick.instrumentId(), ignored -> new InstrumentState());
    synchronized (state) {
      if (state.sessionDate != null && local.toLocalDate().isBefore(state.sessionDate)) {
        state.outOfOrderTicks++;
        return List.of();
      }
      if (!local.toLocalDate().equals(state.sessionDate)) {
        state.resetForSession(local.toLocalDate());
      }
      if (state.lastEventTime != null && tick.eventTime().isBefore(state.lastEventTime)) {
        state.outOfOrderTicks++;
        return List.of();
      }

      List<LiveCandleUpdate> updates = new ArrayList<>(6);
      if (state.minute != null && minuteStart.isAfter(state.minute.start)) {
        Candle completed = state.minute.toCandle();
        updates.add(
            new LiveCandleUpdate(
                tick.instrumentId(),
                Interval.MINUTE_1,
                completed,
                true,
                state.minute.volumeComplete));
        appendDerived(tick.instrumentId(), state, completed, state.minute.volumeComplete, updates);
        state.minute = null;
      }

      long volumeDelta = 0;
      boolean volumeComplete = true;
      if (tick.cumulativeVolume() == null || state.lastCumulativeVolume == null) {
        // First snapshot can contain whole-session volume. Never attribute it to one minute.
        volumeComplete = false;
      } else if (tick.cumulativeVolume() >= state.lastCumulativeVolume) {
        volumeDelta = tick.cumulativeVolume() - state.lastCumulativeVolume;
      } else {
        // A provider counter reset/regression starts a new, incomplete volume baseline.
        volumeComplete = false;
      }
      if (tick.cumulativeVolume() != null) state.lastCumulativeVolume = tick.cumulativeVolume();

      if (state.minute == null) {
        state.minute = new MutableBar(minuteStart, tick.lastPrice(), volumeDelta, volumeComplete);
      } else {
        state.minute.update(tick.lastPrice(), volumeDelta, volumeComplete);
      }
      state.lastEventTime = tick.eventTime();
      updates.add(
          new LiveCandleUpdate(
              tick.instrumentId(),
              Interval.MINUTE_1,
              state.minute.toCandle(),
              false,
              state.minute.volumeComplete));
      return List.copyOf(updates);
    }
  }

  /** Finalizes the last minute and emits any incomplete higher-timeframe bar at session close. */
  public List<LiveCandleUpdate> closeSession(LocalDate session) {
    List<LiveCandleUpdate> updates = new ArrayList<>();
    for (var entry : states.entrySet()) {
      InstrumentState state = entry.getValue();
      synchronized (state) {
        if (state.minute != null
            && state.minute.start.atZone(MarketZones.IST).toLocalDate().equals(session)) {
          Candle completed = state.minute.toCandle();
          updates.add(
              new LiveCandleUpdate(
                  entry.getKey(),
                  Interval.MINUTE_1,
                  completed,
                  true,
                  state.minute.volumeComplete));
          appendDerived(entry.getKey(), state, completed, state.minute.volumeComplete, updates);
          state.minute = null;
        }
        for (Interval interval : DERIVED) {
          MutableBar partial = state.derived.remove(interval);
          if (partial != null
              && partial.start.atZone(MarketZones.IST).toLocalDate().equals(session)) {
            updates.add(
                new LiveCandleUpdate(
                    entry.getKey(), interval, partial.toCandle(), false, partial.volumeComplete));
          } else if (partial != null) {
            state.derived.put(interval, partial);
          }
        }
      }
    }
    return List.copyOf(updates);
  }

  public long outOfOrderTicks(long instrumentId) {
    InstrumentState state = states.get(instrumentId);
    if (state == null) return 0;
    synchronized (state) {
      return state.outOfOrderTicks;
    }
  }

  private static void appendDerived(
      long id,
      InstrumentState state,
      Candle minute,
      boolean volumeComplete,
      List<LiveCandleUpdate> updates) {
    for (Interval interval : DERIVED) {
      int width = Math.toIntExact(interval.duration().toMinutes());
      var local = minute.ts().atZone(MarketZones.IST);
      Instant sessionOpen =
          local.toLocalDate().atTime(OPEN).atZone(MarketZones.IST).toInstant();
      int offset = (int) Duration.between(sessionOpen, minute.ts()).toMinutes();
      int bucket = offset / width;
      Instant start = sessionOpen.plus(Duration.ofMinutes((long) bucket * width));

      MutableBar bar = state.derived.get(interval);
      if (bar == null || !bar.start.equals(start)) {
        bar = new MutableBar(start, minute.open().doubleValue(), minute.volume(), volumeComplete);
        bar.high = minute.high().doubleValue();
        bar.low = minute.low().doubleValue();
        bar.close = minute.close().doubleValue();
        bar.contiguous = minute.ts().equals(start);
        state.derived.put(interval, bar);
      } else {
        bar.add(minute, volumeComplete);
      }
      if (bar.minuteCount == width && bar.contiguous) {
        updates.add(
            new LiveCandleUpdate(id, interval, bar.toCandle(), true, bar.volumeComplete));
        state.derived.remove(interval);
      }
    }
  }

  private static final class InstrumentState {
    private MutableBar minute;
    private Instant lastEventTime;
    private Long lastCumulativeVolume;
    private long outOfOrderTicks;
    private LocalDate sessionDate;
    private final Map<Interval, MutableBar> derived = new ConcurrentHashMap<>();

    private void resetForSession(LocalDate date) {
      minute = null;
      lastEventTime = null;
      lastCumulativeVolume = null;
      derived.clear();
      sessionDate = date;
    }
  }

  private static final class MutableBar {
    private final Instant start;
    private final double open;
    private double high;
    private double low;
    private double close;
    private long volume;
    private boolean volumeComplete;
    private int minuteCount = 1;
    private boolean contiguous = true;

    private MutableBar(Instant start, double price, long volume, boolean volumeComplete) {
      this.start = start;
      this.open = price;
      this.high = price;
      this.low = price;
      this.close = price;
      this.volume = volume;
      this.volumeComplete = volumeComplete;
    }

    private void update(double price, long delta, boolean complete) {
      high = Math.max(high, price);
      low = Math.min(low, price);
      close = price;
      volume = Math.addExact(volume, delta);
      volumeComplete &= complete;
    }

    private void add(Candle candle, boolean complete) {
      high = Math.max(high, candle.high().doubleValue());
      low = Math.min(low, candle.low().doubleValue());
      close = candle.close().doubleValue();
      volume = Math.addExact(volume, candle.volume());
      volumeComplete &= complete;
      contiguous &= candle.ts().equals(start.plus(Duration.ofMinutes(minuteCount)));
      minuteCount++;
    }

    private Candle toCandle() {
      return new Candle(
          start,
          BigDecimal.valueOf(open),
          BigDecimal.valueOf(high),
          BigDecimal.valueOf(low),
          BigDecimal.valueOf(close),
          volume);
    }
  }
}
