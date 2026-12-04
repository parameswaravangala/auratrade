package com.auratrade.strategy;

import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * How a strategy uses the market regime (ADR 0086, design section 2.8).
 *
 * <ul>
 *   <li>{@link Internal}: the strategy handles the regime inside its own rules, as the built-ins do
 *       through their {@code regimeFilter} parameter (ADR 0048). No external gate is applied.
 *   <li>{@link Pinned}: the strategy names one versioned regime methodology and what to do in each
 *       of its states. Methodologies arrive in slice 2; until then {@link StrategyRegistry} refuses
 *       pinned policies, so nothing can rely on a methodology that does not exist.
 * </ul>
 */
public sealed interface RegimePolicy {

  /** What happens to an evaluation in a given regime state. */
  enum Action {
    ALLOW,
    WARN,
    BLOCK
  }

  /**
   * @param reason where the strategy applies the regime itself, for example a parameter
   */
  record Internal(String reason) implements RegimePolicy {
    public Internal {
      Objects.requireNonNull(reason, "reason");
      if (reason.isBlank()) {
        throw new IllegalArgumentException("say how the strategy handles the regime");
      }
    }
  }

  /**
   * @param methodologyId the methodology's id, for example {@code nifty-trend}
   * @param methodologyVersion its exact version; a different version is a different policy
   * @param stateActions the action for each state the methodology can return
   * @param onUnknown the action when the methodology cannot classify (too little data)
   * @param onStale the action when the snapshot does not belong to the evaluated session or time
   */
  record Pinned(
      String methodologyId,
      String methodologyVersion,
      Map<String, Action> stateActions,
      Action onUnknown,
      Action onStale)
      implements RegimePolicy {

    private static final Pattern SEMVER = Pattern.compile("\\d{1,4}\\.\\d{1,4}\\.\\d{1,4}");

    public Pinned {
      Objects.requireNonNull(methodologyId, "methodologyId");
      Objects.requireNonNull(methodologyVersion, "methodologyVersion");
      if (!SEMVER.matcher(methodologyVersion).matches()) {
        throw new IllegalArgumentException(
            "methodology version must look like 1.0.0: " + methodologyVersion);
      }
      Objects.requireNonNull(onUnknown, "onUnknown");
      Objects.requireNonNull(onStale, "onStale");
      if (stateActions.isEmpty()) {
        throw new IllegalArgumentException("map at least one regime state to an action");
      }
      stateActions = java.util.Collections.unmodifiableMap(new TreeMap<>(stateActions));
    }

    /** Pinned with the safe defaults: unknown and stale regimes block. */
    public static Pinned blockingWhenUnsure(
        String methodologyId, String methodologyVersion, Map<String, Action> stateActions) {
      return new Pinned(
          methodologyId, methodologyVersion, stateActions, Action.BLOCK, Action.BLOCK);
    }
  }
}
