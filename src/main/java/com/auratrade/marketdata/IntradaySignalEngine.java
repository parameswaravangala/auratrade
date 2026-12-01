package com.auratrade.marketdata;

import com.auratrade.platform.time.MarketZones;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumSet;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Deterministic, candle-close intraday signal detectors.
 *
 * <p>This component only emits research candidates. It never places orders and deliberately avoids
 * LLM/network/database work on the market-data event path. Volume-dependent signals are suppressed
 * whenever the upstream candle marks volume as incomplete.
 */
@Component
public final class IntradaySignalEngine {
  private static final LocalTime OPEN = LocalTime.of(9, 15);
  private static final LocalTime OPENING_RANGE_END = LocalTime.of(9, 30);
  private static final int OPENING_RANGE_MINUTES = 15;
  private static final int VOLUME_LOOKBACK = 20;
  private static final double ORB_VOLUME_MULTIPLE = 1.8;
  private static final double VWAP_RECLAIM_VOLUME_MULTIPLE = 1.2;

  private final Map<Long, State> states = new ConcurrentHashMap<>();
  private final ApplicationEventPublisher events;

  public IntradaySignalEngine(ApplicationEventPublisher events) {
    this.events = events;
  }

  @EventListener
  public void onCandle(LiveCandleUpdate update) {
    if (update.interval() != Interval.MINUTE_1 || !update.completed()) return;

    var local = update.candle().ts().atZone(MarketZones.IST);
    LocalDate session = local.toLocalDate();
    LocalTime time = local.toLocalTime();
    if (time.isBefore(OPEN) || !time.isBefore(LocalTime.of(15, 30))) return;

    State state = states.computeIfAbsent(update.instrumentId(), ignored -> new State());
    synchronized (state) {
      if (!session.equals(state.session)) state.reset(session);

      CandleValues candle = CandleValues.from(update.candle());
      if (state.lastCandleTime != null && !candle.time.isAfter(state.lastCandleTime)) return;
      state.lastCandleTime = candle.time;

      if (time.isBefore(OPENING_RANGE_END)) {
        if (state.openingRangeBars == 0) {
          state.openingRangeContiguous = time.equals(OPEN);
        } else {
          state.openingRangeContiguous &=
              candle.time.equals(state.lastOpeningRangeTime.plusSeconds(60));
        }
        state.openingRangeBars++;
        state.lastOpeningRangeTime = candle.time;
        state.openingRangeHigh = Math.max(state.openingRangeHigh, candle.high);
        state.openingRangeLow = Math.min(state.openingRangeLow, candle.low);
      }

      // Keep price continuity even when volume is incomplete, but never infer volume signals.
      double previousVwap = state.vwap();
      if (update.volumeComplete() && candle.volume > 0) {
        double typicalPrice = (candle.high + candle.low + candle.close) / 3.0;
        state.priceVolume += typicalPrice * candle.volume;
        state.totalVolume += candle.volume;
      }
      double currentVwap = state.vwap();

      double averageVolume = state.averageVolume();
      double volumeRatio =
          update.volumeComplete() && averageVolume > 0 ? candle.volume / averageVolume : 0.0;

      if (update.volumeComplete() && averageVolume > 0 && time.compareTo(OPENING_RANGE_END) >= 0) {
        if (state.openingRangeBars == OPENING_RANGE_MINUTES
            && state.openingRangeContiguous
            && !state.emitted.contains(IntradaySignal.Type.OPENING_RANGE_BREAKOUT)
            && candle.close > state.openingRangeHigh
            && candle.close > currentVwap
            && volumeRatio >= ORB_VOLUME_MULTIPLE) {
          emit(
              update,
              IntradaySignal.Type.OPENING_RANGE_BREAKOUT,
              currentVwap,
              state.openingRangeHigh,
              volumeRatio,
              score(65, volumeRatio, candle.close / state.openingRangeHigh - 1.0),
              "Closed above the first 15-minute range and VWAP with expanding volume.");
          state.emitted.add(IntradaySignal.Type.OPENING_RANGE_BREAKOUT);
          state.breakoutActive = true;
        }

        if (!state.emitted.contains(IntradaySignal.Type.VWAP_RECLAIM)
            && state.previousClose > 0
            && state.previousClose <= previousVwap
            && candle.close > currentVwap
            && volumeRatio >= VWAP_RECLAIM_VOLUME_MULTIPLE) {
          emit(
              update,
              IntradaySignal.Type.VWAP_RECLAIM,
              currentVwap,
              previousVwap,
              volumeRatio,
              score(55, volumeRatio, (candle.close - currentVwap) / currentVwap),
              "Price crossed from below to above session VWAP with supporting volume.");
          state.emitted.add(IntradaySignal.Type.VWAP_RECLAIM);
        }

        if (state.breakoutActive
            && !state.emitted.contains(IntradaySignal.Type.FAILED_BREAKOUT)
            && candle.close < state.openingRangeHigh
            && candle.close < currentVwap) {
          emit(
              update,
              IntradaySignal.Type.FAILED_BREAKOUT,
              currentVwap,
              state.openingRangeHigh,
              volumeRatio,
              score(
                  60,
                  volumeRatio,
                  (state.openingRangeHigh - candle.close) / state.openingRangeHigh),
              "Price fell back below the opening-range high and VWAP after a breakout.");
          state.emitted.add(IntradaySignal.Type.FAILED_BREAKOUT);
        }
      }

      state.previousClose = candle.close;
      if (update.volumeComplete()) {
        state.volumes.addLast(candle.volume);
        while (state.volumes.size() > VOLUME_LOOKBACK) state.volumes.removeFirst();
      }
    }
  }

  private void emit(
      LiveCandleUpdate update,
      IntradaySignal.Type type,
      double vwap,
      double reference,
      double volumeRatio,
      int score,
      String rationale) {
    events.publishEvent(
        new IntradaySignal(
            update.instrumentId(),
            type,
            update.candle().ts(),
            update.candle().close().doubleValue(),
            vwap,
            reference,
            volumeRatio,
            score,
            rationale));
  }

  private static int score(int base, double volumeRatio, double distanceRatio) {
    int volumePoints = (int) Math.min(20, Math.max(0, (volumeRatio - 1.0) * 10));
    int distancePoints = (int) Math.min(15, Math.max(0, distanceRatio * 1000));
    return Math.min(100, base + volumePoints + distancePoints);
  }

  private static final class State {
    private LocalDate session;
    private java.time.Instant lastCandleTime;
    private double openingRangeHigh = Double.NEGATIVE_INFINITY;
    private double openingRangeLow = Double.POSITIVE_INFINITY;
    private int openingRangeBars;
    private boolean openingRangeContiguous;
    private java.time.Instant lastOpeningRangeTime;
    private double priceVolume;
    private long totalVolume;
    private double previousClose;
    private boolean breakoutActive;
    private final Deque<Long> volumes = new ArrayDeque<>();
    private final EnumSet<IntradaySignal.Type> emitted = EnumSet.noneOf(IntradaySignal.Type.class);

    private void reset(LocalDate date) {
      session = date;
      lastCandleTime = null;
      openingRangeHigh = Double.NEGATIVE_INFINITY;
      openingRangeLow = Double.POSITIVE_INFINITY;
      openingRangeBars = 0;
      openingRangeContiguous = false;
      lastOpeningRangeTime = null;
      priceVolume = 0;
      totalVolume = 0;
      previousClose = 0;
      breakoutActive = false;
      volumes.clear();
      emitted.clear();
    }

    private double vwap() {
      return totalVolume == 0 ? 0 : priceVolume / totalVolume;
    }

    private double averageVolume() {
      if (volumes.isEmpty()) return 0;
      long total = 0;
      for (long volume : volumes) total += volume;
      return (double) total / volumes.size();
    }
  }

  private record CandleValues(
      java.time.Instant time, double high, double low, double close, long volume) {
    private static CandleValues from(Candle candle) {
      return new CandleValues(
          candle.ts(),
          candle.high().doubleValue(),
          candle.low().doubleValue(),
          candle.close().doubleValue(),
          candle.volume());
    }
  }
}
