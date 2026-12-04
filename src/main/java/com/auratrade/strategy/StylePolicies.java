package com.auratrade.strategy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The styles the platform supports, each with its {@link StylePolicy} (ADR 0086, Issue #157). A
 * style without a policy here is not supported, whatever {@link TradingStyle} lists: a strategy of
 * that style is refused.
 */
public final class StylePolicies {

  private final Map<TradingStyle, StylePolicy> byStyle;

  public StylePolicies(Collection<StylePolicy> policies) {
    Map<TradingStyle, StylePolicy> map = new EnumMap<>(TradingStyle.class);
    for (StylePolicy p : policies) {
      if (map.putIfAbsent(p.style(), p) != null) {
        throw new IllegalArgumentException("two policies for style " + p.style());
      }
    }
    this.byStyle = Collections.unmodifiableMap(map);
  }

  /** The supported styles today: SWING and INTRADAY (ADR 0086 Q5). */
  public static StylePolicies standard() {
    return new StylePolicies(List.of(StylePolicy.swing(), StylePolicy.intraday()));
  }

  public Optional<StylePolicy> find(TradingStyle style) {
    return Optional.ofNullable(byStyle.get(style));
  }

  public boolean supports(TradingStyle style) {
    return byStyle.containsKey(style);
  }

  /** What is wrong with {@code d}; empty when its style is supported and it conforms. */
  public List<String> violations(StrategyDescriptor d) {
    StylePolicy p = byStyle.get(d.style());
    if (p == null) {
      List<String> out = new ArrayList<>();
      out.add("style " + d.style() + " is not supported (supported: " + byStyle.keySet() + ")");
      return out;
    }
    return p.violations(d);
  }
}
