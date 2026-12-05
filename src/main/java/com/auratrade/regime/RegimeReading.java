package com.auratrade.regime;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Deterministic methodology output. Confidence remains uncalibrated in Slice 2. */
public record RegimeReading(
    String state,
    String unknownReason,
    BigDecimal confidence,
    String calibration,
    int barsUsed,
    LocalDate dataAsOf,
    boolean complete,
    List<LocalDate> missingSessions,
    Map<String, Object> features) {
  public RegimeReading {
    missingSessions = List.copyOf(missingSessions);
    features = Map.copyOf(features);
    if (("UNKNOWN".equals(state)) != (unknownReason != null)) {
      throw new IllegalArgumentException("UNKNOWN must have exactly one reason");
    }
    if (confidence != null || !"UNCALIBRATED".equals(calibration)) {
      throw new IllegalArgumentException("regime confidence is uncalibrated in Slice 2");
    }
  }

  public static RegimeReading unknown(String reason, RegimeData data) {
    return new RegimeReading(
        "UNKNOWN",
        reason,
        null,
        "UNCALIBRATED",
        data.candles().size(),
        lastDate(data),
        data.missingSessions().isEmpty() && data.asOf().equals(lastDate(data)),
        data.missingSessions(),
        Map.of("expectedSessions", data.expectedSessions().size()));
  }

  private static LocalDate lastDate(RegimeData data) {
    return data.candles().isEmpty()
        ? null
        : data.candles().get(data.candles().size() - 1).tradingDate();
  }
}
