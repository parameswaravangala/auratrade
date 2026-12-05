package com.auratrade.regime;

import java.util.Set;

/** Pure, versioned classifier contract; persistence and scheduling live outside this interface. */
public interface RegimeMethodology {
  String id();

  String version();

  Set<String> states();

  RegimeInputs inputs();

  RegimeReading read(RegimeData data);
}
