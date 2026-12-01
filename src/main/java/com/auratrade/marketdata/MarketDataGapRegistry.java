package com.auratrade.marketdata;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** Tracks instruments whose live candle stream needs authoritative REST reconciliation. */
@Component
public final class MarketDataGapRegistry {
  private final Set<Long> instrumentIds = ConcurrentHashMap.newKeySet();

  public void mark(long instrumentId) {
    if (instrumentId > 0) instrumentIds.add(instrumentId);
  }

  public void markAll(Iterable<Long> ids) {
    ids.forEach(this::mark);
  }

  public Set<Long> snapshot() {
    return Set.copyOf(instrumentIds);
  }

  public boolean clear(long instrumentId) {
    return instrumentIds.remove(instrumentId);
  }

  public int size() {
    return instrumentIds.size();
  }
}
