package com.auratrade.platform.time;

import java.time.Instant;

/** Market decision time, independent of authentication and infrastructure wall-clock time. */
public interface MarketClock {
  Instant instant();
}
