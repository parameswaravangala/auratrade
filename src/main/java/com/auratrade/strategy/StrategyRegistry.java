package com.auratrade.strategy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The code-based strategies the application knows, by id. Duplicate or malformed ids fail at
 * construction, so a misconfigured application does not start. Stored versions (plan slice 9) are
 * matched against this registry; a version whose strategy is missing fails closed.
 */
public final class StrategyRegistry {

  private final Map<String, Strategy> byId;

  public StrategyRegistry(Collection<? extends Strategy> strategies) {
    this(strategies, StylePolicies.standard());
  }

  /**
   * @param styles the supported styles; a strategy whose descriptor does not conform fails here, so
   *     a misdescribed strategy stops the application from starting (ADR 0086)
   */
  public StrategyRegistry(Collection<? extends Strategy> strategies, StylePolicies styles) {
    Map<String, Strategy> map = new LinkedHashMap<>();
    for (Strategy s : strategies) {
      if (!Strategy.ID.matcher(s.id()).matches()) {
        throw new IllegalArgumentException("malformed strategy id: " + s.id());
      }
      if (map.putIfAbsent(s.id(), s) != null) {
        throw new IllegalArgumentException("duplicate strategy id: " + s.id());
      }
      checkDescriptor(s.id() + "@" + s.version(), s.descriptor(), styles);
    }
    this.byId = java.util.Collections.unmodifiableMap(map);
  }

  /**
   * Refuses a missing descriptor, an unsupported style, a descriptor that breaks its style's
   * policy, and (until slice 2 adds regime methodologies) a pinned regime policy.
   *
   * @throws IllegalArgumentException with every problem found
   */
  public static void checkDescriptor(String ref, StrategyDescriptor d, StylePolicies styles) {
    if (d == null) {
      throw new IllegalArgumentException(ref + ": no descriptor");
    }
    List<String> problems = new ArrayList<>(styles.violations(d));
    if (d.regimePolicy() instanceof RegimePolicy.Pinned p) {
      problems.add(
          "regime methodology "
              + p.methodologyId()
              + "@"
              + p.methodologyVersion()
              + " is not registered (no methodologies exist before slice 2)");
    }
    if (!problems.isEmpty()) {
      throw new IllegalArgumentException(ref + ": " + String.join("; ", problems));
    }
  }

  public Optional<Strategy> find(String id) {
    return Optional.ofNullable(byId.get(id));
  }

  /**
   * @throws IllegalArgumentException if no strategy has this id
   */
  public Strategy get(String id) {
    return find(id).orElseThrow(() -> new IllegalArgumentException("unknown strategy: " + id));
  }

  public List<Strategy> all() {
    return List.copyOf(byId.values());
  }
}
