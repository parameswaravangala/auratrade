package com.auratrade.regime;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/** Validated immutable registry keyed by methodology id and semantic version. */
public final class RegimeMethodologies {
  private final Map<String, RegimeMethodology> byKey;

  public RegimeMethodologies(Collection<RegimeMethodology> methodologies) {
    Map<String, RegimeMethodology> indexed = new LinkedHashMap<>();
    for (RegimeMethodology methodology : methodologies) {
      if (!methodology.id().matches("[a-z][a-z0-9]*(?:-[a-z0-9]+)*"))
        throw new IllegalArgumentException("invalid methodology id " + methodology.id());
      if (!methodology.version().matches("[0-9]{1,4}\\.[0-9]{1,4}\\.[0-9]{1,4}"))
        throw new IllegalArgumentException("invalid methodology version " + methodology.version());
      String key = key(methodology.id(), methodology.version());
      if (indexed.putIfAbsent(key, methodology) != null)
        throw new IllegalArgumentException("duplicate methodology " + key);
    }
    byKey = Map.copyOf(indexed);
  }

  public Collection<RegimeMethodology> all() {
    return byKey.values();
  }

  public RegimeMethodology get(String id, String version) {
    RegimeMethodology found = byKey.get(key(id, version));
    if (found == null)
      throw new IllegalArgumentException("unknown methodology " + id + "@" + version);
    return found;
  }

  public static String key(String id, String version) {
    return id + "@" + version;
  }
}
