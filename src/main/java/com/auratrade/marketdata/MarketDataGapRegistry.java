package com.auratrade.marketdata;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Tracks instruments whose live candle stream needs authoritative REST reconciliation. */
@Component
public final class MarketDataGapRegistry {
  public record Claim(long instrumentId, long generation) {}

  private final Map<Long, Long> pending = new LinkedHashMap<>();
  private long generation;

  public synchronized void mark(long instrumentId) {
    if (instrumentId > 0) pending.put(instrumentId, ++generation);
  }

  public void markAll(Iterable<Long> ids) {
    ids.forEach(this::mark);
  }

  public synchronized Set<Long> snapshot() {
    return Set.copyOf(pending.keySet());
  }

  /** Rotate attempted instruments to the tail, so failures cannot starve the rest of the queue. */
  public synchronized List<Claim> nextBatch(int limit) {
    if (limit <= 0) throw new IllegalArgumentException("positive recovery limit required");
    List<Claim> claims =
        pending.entrySet().stream()
            .limit(limit)
            .map(e -> new Claim(e.getKey(), e.getValue()))
            .toList();
    for (Claim claim : claims) {
      pending.remove(claim.instrumentId());
      pending.put(claim.instrumentId(), claim.generation());
    }
    return claims;
  }

  /** A recovery may acknowledge only the generation it actually attempted. */
  public synchronized boolean clear(Claim claim) {
    return pending.remove(claim.instrumentId(), claim.generation());
  }

  public synchronized boolean clear(long instrumentId) {
    return pending.remove(instrumentId) != null;
  }

  public synchronized int size() {
    return pending.size();
  }
}
