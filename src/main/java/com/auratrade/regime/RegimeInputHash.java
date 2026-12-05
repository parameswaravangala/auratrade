package com.auratrade.regime;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader.RegimeBar;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Canonical logical-input digest, independent of database ids, clocks and ingestion ordering. */
public final class RegimeInputHash {
  public static final String SCHEMA = "regime-input-v2";

  private RegimeInputHash() {}

  public static String calculate(
      RegimeMethodology methodology, RegimeData data, String segment, Iterable<RegimeBar> bars) {
    StringBuilder canonical =
        new StringBuilder()
            .append("hash_schema=")
            .append(SCHEMA)
            .append('\n')
            .append("methodology=")
            .append(methodology.id())
            .append('@')
            .append(methodology.version())
            .append('\n')
            .append("params=")
            .append(methodology.inputs().maxBars() == 200 ? "bars:200" : "maxBars:1000,minBars:201")
            .append('\n')
            .append("index=")
            .append(segment)
            .append(':')
            .append(data.indexSymbol())
            .append('\n')
            .append("interval=DAY\nsource=")
            .append(data.candleSource())
            .append('\n')
            .append("adjustment_policy=adjusted-active-factors-v1\n");
    data.expectedSessions().forEach(d -> canonical.append("expected=").append(d).append('\n'));
    canonical.append("as_of=").append(data.asOf()).append('\n');
    java.util.stream.StreamSupport.stream(bars.spliterator(), false)
        .sorted(java.util.Comparator.comparing(b -> b.candle().tradingDate()))
        .forEach(row -> {
          Candle c = row.candle();
          canonical
              .append("bar=")
              .append(c.tradingDate())
              .append(',')
              .append(number(c.open()))
              .append(',')
              .append(number(c.high()))
              .append(',')
              .append(number(c.low()))
              .append(',')
              .append(number(c.close()))
              .append(',')
              .append(c.volume())
              .append('\n');
        });
    data.missingSessions().forEach(d -> canonical.append("missing=").append(d).append('\n'));
    return digest(canonical.toString());
  }

  public static String digest(String canonical) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(canonical.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException("SHA-256 is not available", impossible);
    }
  }

  public static String number(java.math.BigDecimal value) {
    return value.stripTrailingZeros().toPlainString();
  }
}
