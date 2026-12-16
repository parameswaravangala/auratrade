package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.marketdata.NseBhavcopyParser.NseBhavcopyException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

/** Synthetic bhavcopy fixtures only; no licensed NSE data in source control. */
class NseBhavcopyParserTest {

  private static final LocalDate DAY = LocalDate.of(2014, 3, 22);
  private static final String ISIN_A = "INE000T00001";
  private static final String ISIN_B = "INE000T00002";
  private static final String HEADER = NseBhavcopyParser.HEADER;

  private static String line(
      String symbol,
      String series,
      String open,
      String high,
      String low,
      String close,
      String volume,
      String date,
      String isin) {
    return String.join(
        ",", symbol, series, open, high, low, close, close, close, volume, "1000", date, "10", isin,
        "");
  }

  private static byte[] zip(String... csvLines) throws IOException {
    String csv = HEADER + "\n" + String.join("\n", csvLines) + "\n";
    return zipEntries(new String[] {"synthetic.csv"}, new String[] {csv});
  }

  private static byte[] zipEntries(String[] names, String[] bodies) throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream out = new ZipOutputStream(bytes)) {
      for (int i = 0; i < names.length; i++) {
        out.putNextEntry(new ZipEntry(names[i]));
        out.write(bodies[i].getBytes(StandardCharsets.UTF_8));
        out.closeEntry();
      }
    }
    return bytes.toByteArray();
  }

  private static final String DATE_TEXT = "22-MAR-2014";

  @Test
  void acceptsAllowlistedEqRowsAndIgnoresOthers() throws IOException {
    byte[] file =
        zip(
            line("SYNTHA", "EQ", "100", "105", "99", "104", "5000", DATE_TEXT, ISIN_A),
            line("SYNTHB", "EQ", "50", "52", "49", "51", "7000", DATE_TEXT, ISIN_B),
            line("SYNTHX", "EQ", "10", "11", "9", "10", "100", DATE_TEXT, "INE000T00099"),
            line("SYNTHA", "BE", "100", "105", "99", "104", "300", DATE_TEXT, ISIN_A));

    NseBhavcopyParser.Parsed parsed = NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A, ISIN_B));

    assertThat(parsed.dataRows()).isEqualTo(4);
    assertThat(parsed.rows()).hasSize(2);
    NseBhavcopyParser.Row a =
        parsed.rows().stream().filter(r -> r.isin().equals(ISIN_A)).findFirst().orElseThrow();
    assertThat(a.symbol()).isEqualTo("SYNTHA");
    assertThat(a.candle().tradingDate()).isEqualTo(DAY);
    assertThat(a.candle().volume()).isEqualTo(5000L);
    assertThat(a.candle().open().toPlainString()).isEqualTo("100.0000");
    assertThat(a.candle().high().toPlainString()).isEqualTo("105.0000");
    assertThat(a.candle().low().toPlainString()).isEqualTo("99.0000");
    assertThat(a.candle().close().toPlainString()).isEqualTo("104.0000");
  }

  @Test
  void refusesWrongTradeDate() throws IOException {
    byte[] file =
        zip(line("SYNTHA", "EQ", "100", "105", "99", "104", "5000", "23-MAR-2014", ISIN_A));
    assertThatThrownBy(() -> NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("trade date");
  }

  @Test
  void acceptsAllowlistedIsinAbsentFromTheDay() throws IOException {
    byte[] file = zip(line("SYNTHA", "EQ", "100", "105", "99", "104", "5000", DATE_TEXT, ISIN_A));
    NseBhavcopyParser.Parsed parsed = NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A, ISIN_B));
    assertThat(parsed.rows()).extracting(NseBhavcopyParser.Row::isin).containsExactly(ISIN_A);
    assertThat(parsed.noEqObservation()).containsExactly(ISIN_B);
  }

  @Test
  void acceptsTheHeaderLayoutWithoutTrailingComma() throws IOException {
    String row =
        String.join(
            ",", "SYNTHA", "EQ", "100", "105", "99", "104", "104", "104", "5000", "1000", DATE_TEXT,
            "10", ISIN_A);
    String csv = NseBhavcopyParser.HEADER_WITHOUT_TRAILING_COMMA + "\n" + row + "\n";
    byte[] file = zipEntries(new String[] {"synthetic.csv"}, new String[] {csv});

    NseBhavcopyParser.Parsed parsed = NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A));

    assertThat(parsed.dataRows()).isEqualTo(1);
    assertThat(parsed.rows()).extracting(NseBhavcopyParser.Row::isin).containsExactly(ISIN_A);
    NseBhavcopyParser.Row a = parsed.rows().get(0);
    assertThat(a.candle().open().toPlainString()).isEqualTo("100.0000");
    assertThat(a.candle().high().toPlainString()).isEqualTo("105.0000");
    assertThat(a.candle().low().toPlainString()).isEqualTo("99.0000");
    assertThat(a.candle().close().toPlainString()).isEqualTo("104.0000");
    assertThat(a.candle().volume()).isEqualTo(5000L);
    assertThat(parsed.noEqObservation()).isEmpty();
  }

  @Test
  void refusesTrailingFieldUnderTheLayoutWithoutTrailingComma() throws IOException {
    String row = line("SYNTHA", "EQ", "100", "105", "99", "104", "5000", DATE_TEXT, ISIN_A);
    String csv = NseBhavcopyParser.HEADER_WITHOUT_TRAILING_COMMA + "\n" + row + "\n";
    byte[] file = zipEntries(new String[] {"synthetic.csv"}, new String[] {csv});
    assertThatThrownBy(() -> NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("unexpected field count");
  }

  @Test
  void refusesHeaderOnlyArchiveUnderEitherLayout() throws IOException {
    for (String header : List.of(HEADER, NseBhavcopyParser.HEADER_WITHOUT_TRAILING_COMMA)) {
      byte[] file = zipEntries(new String[] {"synthetic.csv"}, new String[] {header + "\n"});
      assertThatThrownBy(() -> NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A)))
          .isInstanceOf(NseBhavcopyException.class)
          .hasMessageContaining("no data rows");
    }
  }

  @Test
  void refusesReorderedColumns() throws IOException {
    String reordered = HEADER.replace("OPEN,HIGH", "HIGH,OPEN");
    String row = line("SYNTHA", "EQ", "100", "105", "99", "104", "5000", DATE_TEXT, ISIN_A);
    byte[] file =
        zipEntries(new String[] {"synthetic.csv"}, new String[] {reordered + "\n" + row + "\n"});
    assertThatThrownBy(() -> NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("header does not match");
  }

  @Test
  void refusesMissingColumnUnderTheLayoutWithoutTrailingComma() throws IOException {
    String missing = NseBhavcopyParser.HEADER_WITHOUT_TRAILING_COMMA.replace(",TOTALTRADES", "");
    byte[] file = zipEntries(new String[] {"synthetic.csv"}, new String[] {missing + "\n"});
    assertThatThrownBy(() -> NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("header does not match");
  }

  @Test
  void refusesDuplicateEqRowForAllowlistedIsin() throws IOException {
    byte[] file =
        zip(
            line("SYNTHA", "EQ", "100", "105", "99", "104", "5000", DATE_TEXT, ISIN_A),
            line("SYNTHA2", "EQ", "100", "105", "99", "104", "5000", DATE_TEXT, ISIN_A));
    assertThatThrownBy(() -> NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("matched 2");
  }

  @Test
  void refusesDuplicateEqRowWhenTheIsinIsOtherwiseAbsent() throws IOException {
    byte[] file =
        zip(
            line("SYNTHA", "EQ", "100", "105", "99", "104", "5000", DATE_TEXT, ISIN_A),
            line("SYNTHA2", "EQ", "100", "105", "99", "104", "5000", DATE_TEXT, ISIN_A));
    assertThatThrownBy(() -> NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A, ISIN_B)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("matched 2");
  }

  @Test
  void refusesNonPositivePrice() throws IOException {
    byte[] file = zip(line("SYNTHA", "EQ", "0", "105", "99", "104", "5000", DATE_TEXT, ISIN_A));
    assertThatThrownBy(() -> NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("must be positive");
  }

  @Test
  void refusesOhlcViolation() throws IOException {
    byte[] file = zip(line("SYNTHA", "EQ", "100", "101", "99", "104", "5000", DATE_TEXT, ISIN_A));
    assertThatThrownBy(() -> NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("OHLC");
  }

  @Test
  void refusesNegativeVolume() throws IOException {
    byte[] file = zip(line("SYNTHA", "EQ", "100", "105", "99", "104", "-1", DATE_TEXT, ISIN_A));
    assertThatThrownBy(() -> NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("volume is negative");
  }

  @Test
  void refusesWrongHeader() throws IOException {
    String csv =
        "SYMBOL,SERIES,OPEN\n"
            + line("SYNTHA", "EQ", "100", "105", "99", "104", "5000", DATE_TEXT, ISIN_A)
            + "\n";
    byte[] file = zipEntries(new String[] {"synthetic.csv"}, new String[] {csv});
    assertThatThrownBy(() -> NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("header");
  }

  @Test
  void refusesMoreThanOneEntry() throws IOException {
    String csv =
        HEADER
            + "\n"
            + line("SYNTHA", "EQ", "100", "105", "99", "104", "5000", DATE_TEXT, ISIN_A)
            + "\n";
    byte[] file = zipEntries(new String[] {"a.csv", "b.csv"}, new String[] {csv, csv});
    assertThatThrownBy(() -> NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("exactly one entry");
  }

  @Test
  void refusesNonCsvEntry() throws IOException {
    byte[] file = zipEntries(new String[] {"readme.txt"}, new String[] {"hello"});
    assertThatThrownBy(() -> NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("one CSV file");
  }

  @Test
  void refusesNotAZip() {
    assertThatThrownBy(() -> NseBhavcopyParser.parse("not a zip".getBytes(), DAY, Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class);
  }

  @Test
  void refusesPriceWithMoreDecimalsThanTheColumnStores() throws IOException {
    byte[] file =
        zip(line("SYNTHA", "EQ", "100.12345", "105", "99", "104", "5000", DATE_TEXT, ISIN_A));
    assertThatThrownBy(() -> NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("more decimals");
  }

  @Test
  void acceptsPriceWithTrailingZerosBeyondFourDecimals() throws IOException {
    byte[] file =
        zip(line("SYNTHA", "EQ", "100.1200000", "105", "99", "104", "5000", DATE_TEXT, ISIN_A));
    NseBhavcopyParser.Parsed parsed = NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A));
    assertThat(parsed.rows().get(0).candle().open().toPlainString()).isEqualTo("100.1200");
  }

  @Test
  void refusesPriceTooLargeForTheColumn() throws IOException {
    byte[] file =
        zip(
            line(
                "SYNTHA",
                "EQ",
                "123456789012345",
                "123456789012345",
                "99",
                "104",
                "5000",
                DATE_TEXT,
                ISIN_A));
    assertThatThrownBy(() -> NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("too large");
  }

  @Test
  void refusesImpossibleCalendarDate() throws IOException {
    byte[] file =
        zip(line("SYNTHA", "EQ", "100", "105", "99", "104", "5000", "31-FEB-2014", ISIN_A));
    assertThatThrownBy(() -> NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("trade date");
  }

  @Test
  void refusesInvalidUtf8() throws IOException {
    byte[] body =
        ("SYNTHA,EQ,100,105,99,104,104,104,5000,1000,22-MAR-2014,10," + ISIN_A + ",\n")
            .getBytes(StandardCharsets.ISO_8859_1);
    body[0] = (byte) 0xFF;
    String csv = HEADER + "\n";
    byte[] raw = new byte[csv.length() + body.length];
    System.arraycopy(csv.getBytes(StandardCharsets.UTF_8), 0, raw, 0, csv.length());
    System.arraycopy(body, 0, raw, csv.length(), body.length);
    byte[] file = zipBytes("synthetic.csv", raw);
    assertThatThrownBy(() -> NseBhavcopyParser.parse(file, DAY, Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("UTF-8");
  }

  @Test
  void refusesArchiveOverSizeLimit() {
    byte[] huge = new byte[NseBhavcopyParser.MAX_BYTES + 1];
    assertThatThrownBy(() -> NseBhavcopyParser.parse(huge, DAY, Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("size limit");
  }

  private static byte[] zipBytes(String name, byte[] content) throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream out = new ZipOutputStream(bytes)) {
      out.putNextEntry(new ZipEntry(name));
      out.write(content);
      out.closeEntry();
    }
    return bytes.toByteArray();
  }

  @Test
  void sourceKeyIsDistinctFromProviders() {
    assertThat(NseBhavcopyParser.SOURCE).isEqualTo("NSE_BHAVCOPY_RAW").isNotEqualTo("UPSTOX");
    assertThat(List.of(NseBhavcopyParser.SOURCE)).doesNotContain("UPSTOX");
  }
}
