package com.auratrade.marketdata;

import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalTime;
import java.util.Optional;

/** Experimental research policy, not a calibrated strategy or an executable order. */
public record IntradayResearchPlan(
    long instrumentId,
    IntradaySignal.Type signalType,
    Instant observedAt,
    Instant validUntil,
    BigDecimal entry,
    BigDecimal maxEntry,
    BigDecimal stop,
    BigDecimal target,
    BigDecimal invalidation,
    int ruleScore) {

  private static final BigDecimal TICK = new BigDecimal("0.01");
  private static final BigDecimal MAX_RISK_FRACTION = new BigDecimal("0.03");
  private static final BigDecimal MAX_CHASE_FRACTION = new BigDecimal("0.0025");

  /** The policy uses a completed 1-minute candle and rejects unsupported or inconsistent inputs. */
  public static Optional<IntradayResearchPlan> evaluate(
      IntradaySignal signal, LiveCandleUpdate update) {
    if (signal.type() == IntradaySignal.Type.FAILED_BREAKOUT
        || update.instrumentId() != signal.instrumentId()
        || update.interval() != Interval.MINUTE_1
        || !update.completed()
        || !update.volumeComplete()
        || !update.candle().ts().equals(signal.candleTime())
        || Double.compare(update.candle().close().doubleValue(), signal.close()) != 0
        || signal.observedVwap() <= 0
        || signal.referencePrice() <= 0
        || signal.relativeVolume()
            < (signal.type() == IntradaySignal.Type.OPENING_RANGE_BREAKOUT ? 1.8 : 1.2)
        || signal.close() <= Math.max(signal.observedVwap(), signal.referencePrice())) {
      return Optional.empty();
    }

    Instant observed = signal.candleTime().plusSeconds(60);
    Instant close =
        observed
            .atZone(MarketZones.IST)
            .toLocalDate()
            .atTime(LocalTime.of(15, 15))
            .atZone(MarketZones.IST)
            .toInstant();
    Instant validUntil = observed.plusSeconds(15 * 60);
    if (validUntil.isAfter(close)) validUntil = close;
    if (!observed.isBefore(validUntil)) return Optional.empty();

    BigDecimal entry = roundUp(update.candle().high()).add(TICK);
    BigDecimal level = BigDecimal.valueOf(signal.referencePrice());
    BigDecimal stop =
        roundDown(level.min(BigDecimal.valueOf(signal.observedVwap()))).subtract(TICK);
    BigDecimal maxEntry = roundDown(entry.multiply(BigDecimal.ONE.add(MAX_CHASE_FRACTION)));
    BigDecimal risk = maxEntry.subtract(stop);
    if (stop.signum() <= 0
        || entry.compareTo(stop) <= 0
        || risk.compareTo(entry.multiply(MAX_RISK_FRACTION)) > 0) {
      return Optional.empty();
    }
    BigDecimal target = roundUp(maxEntry.add(risk.multiply(BigDecimal.TWO)));
    return Optional.of(
        new IntradayResearchPlan(
            signal.instrumentId(),
            signal.type(),
            observed,
            validUntil,
            entry,
            maxEntry,
            stop,
            target,
            level,
            signal.score()));
  }

  private static BigDecimal roundUp(BigDecimal value) {
    return value.setScale(2, RoundingMode.CEILING);
  }

  private static BigDecimal roundDown(BigDecimal value) {
    return value.setScale(2, RoundingMode.FLOOR);
  }
}
