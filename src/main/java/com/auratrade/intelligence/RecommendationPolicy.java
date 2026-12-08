package com.auratrade.intelligence;

import com.auratrade.strategy.TradingStyle;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Pure research revision policy for ADR 0086; no persistence, alerts or account actions. */
final class RecommendationPolicy {
  enum State {
    PUBLISHED,
    CANDIDATE,
    CONFIRMED,
    TRIGGERED,
    EXPIRED,
    WITHDRAWN,
    INVALIDATED,
    STALE
  }

  enum Decision {
    REVISE,
    UNCHANGED,
    THROTTLED,
    REJECTED
  }

  record Observation(
      State state,
      Instant observedAt,
      BigDecimal trigger,
      BigDecimal stop,
      List<BigDecimal> targets,
      Integer rank,
      Set<String> warnings) {
    Observation {
      Objects.requireNonNull(state);
      Objects.requireNonNull(observedAt);
      Objects.requireNonNull(trigger);
      Objects.requireNonNull(stop);
      targets = List.copyOf(targets);
      warnings = Set.copyOf(warnings);
      if (stop.signum() <= 0 || trigger.compareTo(stop) <= 0) {
        throw new IllegalArgumentException("invalid long plan");
      }
      if (rank != null && rank < 1) {
        throw new IllegalArgumentException("rank must be positive");
      }
      if (targets.stream().anyMatch(target -> target.compareTo(trigger) <= 0)) {
        throw new IllegalArgumentException("target must exceed trigger");
      }
    }
  }

  private RecommendationPolicy() {}

  static boolean initialState(TradingStyle style, State state) {
    return switch (style) {
      case SWING -> state == State.PUBLISHED;
      case INTRADAY -> state == State.CANDIDATE;
      default -> false;
    };
  }

  static Decision decide(
      TradingStyle style,
      Observation previous,
      Observation next,
      BigDecimal fractionOfRisk,
      int topN,
      Duration intradayInterval) {
    Objects.requireNonNull(style);
    Objects.requireNonNull(previous);
    Objects.requireNonNull(next);
    Objects.requireNonNull(fractionOfRisk);
    Objects.requireNonNull(intradayInterval);
    if (fractionOfRisk.signum() <= 0 || topN < 1 || intradayInterval.isNegative()) {
      throw new IllegalArgumentException("invalid revision policy");
    }
    if (next.observedAt().isBefore(previous.observedAt()) || !active(style, previous.state())) {
      return Decision.REJECTED;
    }
    if (previous.state() != next.state()) {
      return allowedTransition(style, previous.state(), next.state())
          ? Decision.REVISE
          : Decision.REJECTED;
    }
    BigDecimal threshold = previous.trigger().subtract(previous.stop()).multiply(fractionOfRisk);
    boolean material =
        moved(previous.trigger(), next.trigger(), threshold)
            || moved(previous.stop(), next.stop(), threshold)
            || targetsMoved(previous.targets(), next.targets(), threshold)
            || inTop(previous.rank(), topN) != inTop(next.rank(), topN)
            || !previous.warnings().containsAll(next.warnings());
    if (!material) {
      return Decision.UNCHANGED;
    }
    if (style == TradingStyle.INTRADAY
        && Duration.between(previous.observedAt(), next.observedAt())
                .compareTo(intradayInterval)
            < 0) {
      return Decision.THROTTLED;
    }
    return Decision.REVISE;
  }

  private static boolean active(TradingStyle style, State state) {
    return switch (style) {
      case SWING -> state == State.PUBLISHED;
      case INTRADAY -> state == State.CANDIDATE || state == State.CONFIRMED;
      default -> false;
    };
  }

  private static boolean allowedTransition(TradingStyle style, State from, State to) {
    if (to == State.EXPIRED
        || to == State.WITHDRAWN
        || to == State.INVALIDATED
        || to == State.STALE) {
      return true;
    }
    return switch (style) {
      case SWING -> from == State.PUBLISHED && to == State.TRIGGERED;
      case INTRADAY ->
          (from == State.CANDIDATE && to == State.CONFIRMED)
              || (from == State.CONFIRMED && to == State.TRIGGERED);
      default -> false;
    };
  }

  private static boolean inTop(Integer rank, int topN) {
    return rank != null && rank <= topN;
  }

  private static boolean moved(BigDecimal before, BigDecimal after, BigDecimal threshold) {
    return before.subtract(after).abs().compareTo(threshold) >= 0;
  }

  private static boolean targetsMoved(
      List<BigDecimal> before, List<BigDecimal> after, BigDecimal threshold) {
    if (before.size() != after.size()) {
      return true;
    }
    for (int i = 0; i < before.size(); i++) {
      if (moved(before.get(i), after.get(i), threshold)) {
        return true;
      }
    }
    return false;
  }
}
