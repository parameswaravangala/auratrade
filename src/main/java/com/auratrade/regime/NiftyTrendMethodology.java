package com.auratrade.regime;

import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.MarketRegimeClassifier;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** ADR 0048 regime over the most recent 1,000 expected NIFTY sessions (D5 strict). */
public final class NiftyTrendMethodology implements RegimeMethodology {
  public static final String ID = "nifty-trend";
  public static final String VERSION = "1.0.0";
  public static final int MAX_BARS = 1000;
  private static final RegimeInputs INPUTS =
      new RegimeInputs("NIFTY", Interval.DAY, MarketRegimeClassifier.MIN_HISTORY, MAX_BARS);

  @Override
  public String id() {
    return ID;
  }

  @Override
  public String version() {
    return VERSION;
  }

  @Override
  public Set<String> states() {
    return Set.of("BULLISH", "SIDEWAYS", "BEARISH", "UNKNOWN");
  }

  @Override
  public RegimeInputs inputs() {
    return INPUTS;
  }

  @Override
  public RegimeReading read(RegimeData data) {
    data.validateAsOf();
    if (!data.asOf()
        .equals(
            data.candles().isEmpty()
                ? null
                : data.candles().get(data.candles().size() - 1).tradingDate())) {
      return RegimeReading.unknown("no bar dated " + data.asOf(), data);
    }
    if (!data.missingSessions().isEmpty()) {
      return RegimeReading.unknown("missing expected bars", data);
    }
    if (data.candles().size() < INPUTS.minBars()) {
      return RegimeReading.unknown("fewer than 201 expected bars", data);
    }
    List<BigDecimal> closes = data.candles().stream().map(c -> c.close()).toList();
    var classified = MarketRegimeClassifier.classify(closes).orElseThrow();
    Map<String, Object> features = new LinkedHashMap<>();
    features.put("score", classified.score());
    features.put("evidence", classified.evidence());
    features.put(
        "ema200SeedWeight",
        BigDecimal.valueOf(Math.pow(1.0 - 2.0 / 201.0, Math.max(0, data.candles().size() - 200))));
    features.put("lastBarDate", data.asOf());
    return new RegimeReading(
        classified.regime().name(),
        null,
        null,
        "UNCALIBRATED",
        data.candles().size(),
        data.asOf(),
        true,
        List.of(),
        features);
  }
}
