package com.auratrade.news;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Point-in-time material reaction benchmark over paired security and benchmark observations. */
public final class MarketReactionBenchmark {

  public enum Outcome {
    MATERIAL_MOVE,
    BELOW_THRESHOLD,
    NO_BASELINE,
    NO_POST_EVENT_OBSERVATION
  }

  /** Both prices must already be observable at observedAt. */
  public record Sample(Instant observedAt, BigDecimal securityPrice, BigDecimal benchmarkPrice) {
    public Sample {
      Objects.requireNonNull(observedAt, "observedAt");
      if (securityPrice == null
          || securityPrice.signum() <= 0
          || benchmarkPrice == null
          || benchmarkPrice.signum() <= 0) {
        throw new IllegalArgumentException("Security and benchmark prices must be positive");
      }
    }
  }

  public record Result(
      UUID traceId,
      Outcome outcome,
      Instant marketReactionAt,
      BigDecimal abnormalMoveBps,
      Long leadMs) {}

  public record AsOfResult(Instant decisionAt, boolean horizonElapsed, Result reaction) {}

  /**
   * Restricts reaction evidence to the decision boundary; an elapsed horizon is not data coverage.
   */
  public static AsOfResult evaluateAsOf(
      UUID traceId,
      Instant eventAt,
      Instant decisionAt,
      Duration horizon,
      BigDecimal thresholdBps,
      List<Sample> observations) {
    Objects.requireNonNull(decisionAt, "decisionAt");
    if (decisionAt.isBefore(eventAt)) {
      throw new IllegalArgumentException("Event is not yet observable");
    }
    var known = observations.stream().filter(s -> !s.observedAt().isAfter(decisionAt)).toList();
    var reaction = evaluate(traceId, eventAt, null, horizon, thresholdBps, known);
    return new AsOfResult(decisionAt, !decisionAt.isBefore(eventAt.plus(horizon)), reaction);
  }

  private static final MathContext PRECISION = MathContext.DECIMAL128;
  private static final BigDecimal BASIS_POINTS = BigDecimal.valueOf(10_000);

  private MarketReactionBenchmark() {}

  /**
   * Finds the first threshold crossing after the event. Samples must already be paired by time.
   * Positive lead means actual recommendation publication preceded the observed reaction.
   */
  public static Result evaluate(
      UUID traceId,
      Instant eventAt,
      Instant recommendationPublishedAt,
      Duration horizon,
      BigDecimal thresholdBps,
      List<Sample> observations) {
    Objects.requireNonNull(traceId, "traceId");
    Objects.requireNonNull(eventAt, "eventAt");
    Objects.requireNonNull(observations, "observations");
    if (horizon == null
        || horizon.isZero()
        || horizon.isNegative()
        || horizon.compareTo(Duration.ofDays(1)) > 0
        || thresholdBps == null
        || thresholdBps.signum() <= 0
        || observations.size() > 5_000) {
      throw new IllegalArgumentException(
          "Supply a positive threshold, a horizon of up to one day and at most 5,000 samples");
    }
    if (recommendationPublishedAt != null && recommendationPublishedAt.isBefore(eventAt)) {
      throw new IllegalArgumentException("Recommendation publication precedes the reference event");
    }
    Sample baseline = null;
    Instant previous = null;
    for (Sample sample : observations) {
      if (previous != null && !sample.observedAt().isAfter(previous)) {
        throw new IllegalArgumentException("Samples must be strictly ordered by observation time");
      }
      previous = sample.observedAt();
      if (!previous.isAfter(eventAt)) {
        baseline = sample;
      }
    }
    if (baseline == null || baseline.observedAt().isBefore(eventAt.minus(horizon))) {
      return new Result(traceId, Outcome.NO_BASELINE, null, null, null);
    }

    Instant limit = eventAt.plus(horizon);
    boolean observed = false;
    for (Sample sample : observations) {
      Instant at = sample.observedAt();
      if (!at.isAfter(eventAt)) {
        continue;
      }
      if (at.isAfter(limit)) {
        break;
      }
      observed = true;
      BigDecimal abnormal =
          sample
              .securityPrice()
              .divide(baseline.securityPrice(), PRECISION)
              .subtract(sample.benchmarkPrice().divide(baseline.benchmarkPrice(), PRECISION))
              .multiply(BASIS_POINTS);
      if (abnormal.abs().compareTo(thresholdBps) >= 0) {
        Long lead =
            recommendationPublishedAt == null
                ? null
                : Duration.between(recommendationPublishedAt, at).toMillis();
        return new Result(traceId, Outcome.MATERIAL_MOVE, at, abnormal.stripTrailingZeros(), lead);
      }
    }
    return new Result(
        traceId,
        observed ? Outcome.BELOW_THRESHOLD : Outcome.NO_POST_EVENT_OBSERVATION,
        null,
        null,
        null);
  }
}
