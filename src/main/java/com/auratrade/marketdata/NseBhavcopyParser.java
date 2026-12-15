package com.auratrade.marketdata;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Parses one NSE capital-market daily bhavcopy ZIP (EQ bars) into daily candles. Pure: no I/O
 * beyond the bytes given, no database. Strict: any structural surprise, a wrong trade date, a
 * duplicate EQ row for an allowlisted ISIN, an OHLC violation, a file with no data rows, or a price
 * that the candle column cannot store exactly rejects the whole file. An allowlisted ISIN with no
 * EQ row in the file is reported as NO_EQ_OBSERVATION, not rejected. ZIP CRCs are checked as the
 * entry is read.
 */
public final class NseBhavcopyParser {

  /** Source key for exchange-raw bars; distinct from every provider source. */
  public static final String SOURCE = "NSE_BHAVCOPY_RAW";

  /** Upper bound for the archive and for its decompressed CSV, in bytes. */
  static final int MAX_BYTES = 8 * 1024 * 1024;

  /** candle.open/high/low/close are NUMERIC(18,4): at most 4 decimals, 14 integer digits. */
  static final int PRICE_SCALE = 4;

  static final int PRICE_INTEGER_DIGITS = 14;

  static final String HEADER =
      "SYMBOL,SERIES,OPEN,HIGH,LOW,CLOSE,LAST,PREVCLOSE,TOTTRDQTY,TOTTRDVAL,TIMESTAMP,TOTALTRADES,ISIN,";

  /**
   * Second accepted layout, seen in the 2017-07-10 archive: the same columns with no terminal empty
   * field. Only this exact header is accepted; no other column set or order is.
   */
  static final String HEADER_WITHOUT_TRAILING_COMMA =
      "SYMBOL,SERIES,OPEN,HIGH,LOW,CLOSE,LAST,PREVCLOSE,TOTTRDQTY,TOTTRDVAL,TIMESTAMP,TOTALTRADES,ISIN";

  private static final int FIELDS = 14;
  private static final DateTimeFormatter TRADE_DATE =
      new DateTimeFormatterBuilder()
          .parseCaseInsensitive()
          .appendPattern("dd-MMM-uuuu")
          .toFormatter(Locale.ENGLISH)
          .withResolverStyle(ResolverStyle.STRICT);

  private NseBhavcopyParser() {}

  /** One allowlisted EQ bar from the file. */
  public record Row(String isin, String symbol, Candle candle) {}

  /**
   * Parsed file: the allowlisted rows, the number of data rows in the whole file, and the
   * allowlisted ISINs with no EQ observation that day. An absent ISIN is NO_EQ_OBSERVATION: it is
   * not evidence that the share was not listed, and it never certifies completeness.
   */
  public record Parsed(
      List<Row> rows, int dataRows, List<String> noEqObservation, List<Observation> observations) {}

  /**
   * Every row an allowlisted ISIN has in the file, in any series: one observation per (ISIN,
   * series, symbol) with its row count. Kept as evidence for historical identities; never imported
   * as candles unless it is an EQ row.
   */
  public record Observation(String isin, String series, String symbol, int rowCount) {}

  /** Any reason to refuse a file. The message names the rule, never a price. */
  public static final class NseBhavcopyException extends RuntimeException {
    NseBhavcopyException(String message) {
      super(message);
    }
  }

  public static Parsed parse(byte[] zip, LocalDate tradingDate, Set<String> isins) {
    if (zip.length > MAX_BYTES) {
      throw new NseBhavcopyException("archive exceeds the size limit");
    }
    String csv = readSingleCsv(zip);
    List<String> lines = csv.lines().toList();
    String header = lines.isEmpty() ? "" : lines.get(0);
    boolean trailingComma;
    if (header.equals(HEADER)) {
      trailingComma = true;
    } else if (header.equals(HEADER_WITHOUT_TRAILING_COMMA)) {
      trailingComma = false;
    } else {
      throw new NseBhavcopyException("header does not match the expected bhavcopy layout");
    }
    int fields = trailingComma ? FIELDS : FIELDS - 1;
    Map<String, List<Row>> matches = new HashMap<>();
    Map<Observation, Integer> observed = new HashMap<>();
    int dataRows = 0;
    for (int i = 1; i < lines.size(); i++) {
      String line = lines.get(i);
      if (line.isBlank()) {
        continue;
      }
      dataRows++;
      String[] f = line.split(",", -1);
      if (f.length != fields || (trailingComma && !f[FIELDS - 1].isEmpty())) {
        throw new NseBhavcopyException("row " + i + " has an unexpected field count");
      }
      LocalDate rowDate = parseTradeDate(f[10], i);
      if (!rowDate.equals(tradingDate)) {
        throw new NseBhavcopyException("row " + i + " trade date differs from the expected date");
      }
      String isin = f[12];
      if (isins.contains(isin)) {
        observed.merge(new Observation(isin, f[1], f[0], 1), 1, Integer::sum);
      }
      if (!isins.contains(isin) || !"EQ".equals(f[1])) {
        continue;
      }
      matches.computeIfAbsent(isin, k -> new ArrayList<>()).add(toRow(f, isin, i));
    }
    if (dataRows == 0) {
      // A header-only archive would otherwise mark every allowlisted ISIN absent and succeed.
      throw new NseBhavcopyException("archive has no data rows");
    }
    List<Row> rows = new ArrayList<>();
    List<String> noEqObservation = new ArrayList<>();
    for (String isin : isins) {
      // Zero rows is NO_EQ_OBSERVATION: no EQ row for this ISIN in this file. It is not evidence
      // that the share was unlisted or that the day is complete. Two or more EQ rows is refused.
      List<Row> found = matches.getOrDefault(isin, List.of());
      if (found.size() > 1) {
        throw new NseBhavcopyException(
            "ISIN in allowlist must match at most one EQ row, matched " + found.size());
      }
      if (found.size() == 1) {
        rows.add(found.get(0));
      } else {
        noEqObservation.add(isin);
      }
    }
    List<Observation> observations =
        observed.entrySet().stream()
            .map(e ->
                new Observation(
                    e.getKey().isin(), e.getKey().series(), e.getKey().symbol(), e.getValue()))
            .sorted(
                java.util.Comparator.comparing(Observation::isin)
                    .thenComparing(Observation::series)
                    .thenComparing(Observation::symbol))
            .toList();
    return new Parsed(rows, dataRows, List.copyOf(noEqObservation), observations);
  }

  private static String readSingleCsv(byte[] zip) {
    try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
      ZipEntry entry = in.getNextEntry();
      if (entry == null || entry.isDirectory() || !entry.getName().endsWith(".csv")) {
        throw new NseBhavcopyException("archive must contain one CSV file");
      }
      byte[] data = readBounded(in);
      if (in.getNextEntry() != null) {
        throw new NseBhavcopyException("archive must contain exactly one entry");
      }
      return strictUtf8(data);
    } catch (IOException e) {
      throw new NseBhavcopyException("archive cannot be read: " + e.getClass().getSimpleName());
    }
  }

  /** Reads the entry to its end (which verifies the CRC) but never more than the size limit. */
  private static byte[] readBounded(ZipInputStream in) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buffer = new byte[8192];
    int n;
    while ((n = in.read(buffer)) != -1) {
      out.write(buffer, 0, n);
      if (out.size() > MAX_BYTES) {
        throw new NseBhavcopyException("decompressed CSV exceeds the size limit");
      }
    }
    return out.toByteArray();
  }

  private static String strictUtf8(byte[] data) {
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(data))
          .toString();
    } catch (CharacterCodingException e) {
      throw new NseBhavcopyException("CSV is not valid UTF-8");
    }
  }

  private static LocalDate parseTradeDate(String text, int line) {
    try {
      return LocalDate.parse(text.trim(), TRADE_DATE);
    } catch (RuntimeException e) {
      throw new NseBhavcopyException("row " + line + " has an unreadable trade date");
    }
  }

  private static Row toRow(String[] f, String isin, int line) {
    BigDecimal open = price(f[2], "OPEN", line);
    BigDecimal high = price(f[3], "HIGH", line);
    BigDecimal low = price(f[4], "LOW", line);
    BigDecimal close = price(f[5], "CLOSE", line);
    if (high.compareTo(open) < 0
        || high.compareTo(close) < 0
        || low.compareTo(open) > 0
        || low.compareTo(close) > 0
        || high.compareTo(low) < 0) {
      throw new NseBhavcopyException("row " + line + " violates OHLC rules");
    }
    long volume = volume(f[8], line);
    LocalDate date = LocalDate.parse(f[10].trim(), TRADE_DATE);
    return new Row(isin, f[0].trim(), Candle.daily(date, open, high, low, close, volume));
  }

  private static BigDecimal price(String text, String name, int line) {
    BigDecimal value;
    try {
      value = new BigDecimal(text.trim());
    } catch (NumberFormatException e) {
      throw new NseBhavcopyException("row " + line + " " + name + " is not a number");
    }
    if (value.signum() <= 0) {
      throw new NseBhavcopyException("row " + line + " " + name + " must be positive");
    }
    if (value.stripTrailingZeros().scale() > PRICE_SCALE) {
      throw new NseBhavcopyException(
          "row " + line + " " + name + " has more decimals than the candle column stores");
    }
    if (value.precision() - value.scale() > PRICE_INTEGER_DIGITS) {
      throw new NseBhavcopyException(
          "row " + line + " " + name + " is too large for the candle column");
    }
    return value.setScale(PRICE_SCALE);
  }

  private static long volume(String text, int line) {
    try {
      BigInteger v = new BigInteger(text.trim());
      if (v.signum() < 0) {
        throw new NseBhavcopyException("row " + line + " volume is negative");
      }
      return v.longValueExact();
    } catch (NumberFormatException | ArithmeticException e) {
      throw new NseBhavcopyException("row " + line + " volume is not a whole number");
    }
  }
}
