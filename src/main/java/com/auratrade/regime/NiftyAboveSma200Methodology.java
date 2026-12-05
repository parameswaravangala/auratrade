package com.auratrade.regime;

import com.auratrade.indicators.Indicators;
import com.auratrade.marketdata.Interval;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Strict paper-trading benchmark gate: exactly 200 expected bars ending on the as-of session. */
public final class NiftyAboveSma200Methodology implements RegimeMethodology {
  public static final String ID = "nifty-above-sma200";
  public static final String VERSION = "1.0.0";
  private static final RegimeInputs INPUTS = new RegimeInputs("NIFTY", Interval.DAY, 200, 200);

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
    return Set.of("ABOVE", "NOT_ABOVE", "UNKNOWN");
  }

  @Override
  public RegimeInputs inputs() {
    return INPUTS;
  }

  @Override
  public RegimeReading read(RegimeData data) {
    data.validateAsOf();
    if (!data.missingSessions().isEmpty()) {
      return RegimeReading.unknown("missing expected bars", data);
    }
    if (data.expectedSessions().size() < 200 || data.candles().size() < 200) {
      return RegimeReading.unknown("fewer than 200 expected bars", data);
    }
    if (!data.asOf().equals(data.candles().get(data.candles().size() - 1).tradingDate())) {
      return RegimeReading.unknown("no bar dated " + data.asOf(), data);
    }
    List<BigDecimal> closes = data.candles().stream().map(c -> c.close()).toList();
    BigDecimal sma = Indicators.sma(closes, 200).orElseThrow();
    BigDecimal close = closes.get(closes.size() - 1);
    String state = close.compareTo(sma) > 0 ? "ABOVE" : "NOT_ABOVE";
    return new RegimeReading(
        state,
        null,
        null,
        "UNCALIBRATED",
        data.candles().size(),
        data.asOf(),
        true,
        List.of(),
        Map.of("close", close, "sma200", sma, "lastBarDate", data.asOf()));
  }
}
