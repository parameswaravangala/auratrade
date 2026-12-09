package com.auratrade.marketdata;

import java.time.LocalDate;

/** Dependency inversion boundary: market playback does not depend on intelligence internals. */
public interface FullMarketReplayPort {
  int MINUTES = 375;

  interface Session {}

  record Step(int published, int expired, int invalidated) {}

  Session prepare(LocalDate date);

  Step evaluate(Session session, int minute);
}
