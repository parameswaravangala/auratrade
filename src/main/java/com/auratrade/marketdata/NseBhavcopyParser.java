package com.auratrade.marketdata;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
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
 * missing or duplicate allowlisted ISIN, or an OHLC violation rejects the whole file. ZIP CRCs are
 * checked as the entry is read.
 */
public final class NseBhavcopyParser {

  /** Source key for exchange-raw bars; distinct from every provider source. */
  public static final String SOURCE = "NSE_BHAVCOPY_RAW";

  static final String HEADER =
      "SYMBOL,SERIES,OPEN,HIGH,LOW,CLOSE,LAST,PREVCLOSE,TOTTRDQTY,TOTTRDVAL,TIMESTAMP,TOTALTRADES,ISIN,";
  private static final int FIELDS = 14;
  private static final DateTimeFormatter TRADE_DATE =
      new DateTimeFormatterBuilder()
          .parseCaseInsensitive()
          .appendPattern("dd-MMM-uuuu")
          .toFormatter(Locale.ENGLISH);

  private NseBhavcopyParser() {}

  /** One allowlisted EQ bar from the file. */
  public record Row(String isin, String symbol, Candle candle) {}

  /** Parsed file: the allowlisted rows, and the number of data rows in the whole file. */
  public record Parsed(List<Row> rows, int dataRows) {}

  /** Any reason to refuse a file. The message names the rule, never a price. */
  public static final class NseBhavcopyException extends RuntimeException {
    NseBhavcopyException(String message) {
      super(message);
    }
  }

  public static Parsed parse(byte[] zip, LocalDate tradingDate, Set<String> isins) {
    String csv = readSingleCsv(zip);
    List<String> lines = csv.lines().toList();
    if (lines.isEmpty() || !lines.get(0).equals(HEADER)) {
      throw new NseBhavcopyException("header does not match the expected bhavcopy layout");
    }
    Map<String, List<Row>> matches = new HashMap<>();
    int dataRows = 0;
    for (int i = 1; i < lines.size(); i++) {
      String line = lines.get(i);
      if (line.isBlank()) {
        continue;
      }
      dataRows++;
      String[] f = line.split(",", -1);
      if (f.length != FIELDS || !f[FIELDS - 1].isEmpty()) {
        throw new NseBhavcopyException("row " + i + " has an unexpected field count");
      }
      LocalDate rowDate = parseTradeDate(f[10], i);
      if (!rowDate.equals(tradingDate)) {
        throw new NseBhavcopyException("row " + i + " trade date differs from the expected date");
      }
      String isin = f[12];
      if (!isins.contains(isin) || !"EQ".equals(f[1])) {
        continue;
      }
      matches.computeIfAbsent(isin, k -> new ArrayList<>()).add(toRow(f, isin, i));
    }
    List<Row> rows = new ArrayList<>();
    for (String isin : isins) {
      List<Row> found = matches.getOrDefault(isin, List.of());
      if (found.size() != 1) {
        throw new NseBhavcopyException(
            "ISIN in allowlist must match exactly one EQ row, matched " + found.size());
      }
      rows.add(found.get(0));
    }
    return new Parsed(rows, dataRows);
  }

  private static String readSingleCsv(byte[] zip) {
    try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
      ZipEntry entry = in.getNextEntry();
      if (entry == null || entry.isDirectory() || !entry.getName().endsWith(".csv")) {
        throw new NseBhavcopyException("archive must contain one CSV file");
      }
      byte[] data = in.readAllBytes();
      if (in.getNextEntry() != null) {
        throw new NseBhavcopyException("archive must contain exactly one entry");
      }
      return new String(data, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new NseBhavcopyException("archive cannot be read: " + e.getClass().getSimpleName());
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
    return new Row(
        isin, f[0].trim(), Candle.daily(tradeDate(f[10]), open, high, low, close, volume));
  }

  private static LocalDate tradeDate(String text) {
    return LocalDate.parse(text.trim(), TRADE_DATE);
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
    return value;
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
