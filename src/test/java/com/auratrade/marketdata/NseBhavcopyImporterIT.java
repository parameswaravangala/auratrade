package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.NseBhavcopyImporter.FileResult;
import com.auratrade.marketdata.NseBhavcopyImporter.Source;
import com.auratrade.marketdata.NseBhavcopyParser.NseBhavcopyException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class NseBhavcopyImporterIT extends PostgresIntegrationTest {

  private static final LocalDate DAY = LocalDate.of(2014, 3, 22);
  private static final String ISIN_A = "INE000T00011";
  private static final String ISIN_B = "INE000T00012";
  private static final String DATE_TEXT = "22-MAR-2014";
  private static final String HEADER = NseBhavcopyParser.HEADER;

  @Autowired JdbcClient jdbc;
  @Autowired PlatformTransactionManager transactions;

  @TempDir Path dir;

  private final Clock clock = Clock.fixed(Instant.parse("2026-12-13T00:00:00Z"), ZoneOffset.UTC);

  @BeforeEach
  void setUp() {
    jdbc.sql(
            "truncate candle_quality, candle, instrument_provider_key, instrument restart identity cascade")
        .update();
    insertInstrument(ISIN_A, "SYNTHA");
    insertInstrument(ISIN_B, "SYNTHB");
  }

  private void insertInstrument(String isin, String symbol) {
    jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'EQ', :symbol, 'EQ', 'EQ', 'SYNTHETIC', :isin, 0.05, 1,
                    '2014-01-01', '2026-12-13')
            """)
        .param("symbol", symbol)
        .param("isin", isin)
        .update();
  }

  private static String line(
      String symbol,
      String open,
      String high,
      String low,
      String close,
      String volume,
      String isin) {
    return String.join(
        ",", symbol, "EQ", open, high, low, close, close, close, volume, "1000", DATE_TEXT, "10",
        isin, "");
  }

  private static byte[] zip(String csvBody) throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream out = new ZipOutputStream(bytes)) {
      out.putNextEntry(new ZipEntry("synthetic.csv"));
      out.write((HEADER + "\n" + csvBody + "\n").getBytes(StandardCharsets.UTF_8));
      out.closeEntry();
    }
    return bytes.toByteArray();
  }

  private Path write(String name, byte[] bytes) throws IOException {
    Path path = dir.resolve(name);
    Files.write(path, bytes);
    return path;
  }

  private NseBhavcopyImporter importer() {
    return new NseBhavcopyImporter(jdbc, transactions, clock);
  }

  private long nseRows() {
    return jdbc.sql("select count(*) from candle where source = 'NSE_BHAVCOPY_RAW'")
        .query(Long.class)
        .single();
  }

  @Test
  void storesVerifiedRowsAndIsIdempotentOnReplay() throws IOException {
    byte[] file =
        zip(
            line("SYNTHA", "100", "105", "99", "104", "5000", ISIN_A)
                + "\n"
                + line("SYNTHB", "50", "52", "49", "51", "7000", ISIN_B));
    Path path = write("day.zip", file);
    List<Source> sources = List.of(new Source(path, DAY, NseBhavcopyImporter.sha256Hex(file)));

    List<FileResult> first = importer().importFiles(sources, Set.of(ISIN_A, ISIN_B));
    assertThat(first.get(0).inserted()).isEqualTo(2);
    assertThat(first.get(0).alreadyPresent()).isZero();
    assertThat(nseRows()).isEqualTo(2);

    List<FileResult> replay = importer().importFiles(sources, Set.of(ISIN_A, ISIN_B));
    assertThat(replay.get(0).inserted()).isZero();
    assertThat(replay.get(0).alreadyPresent()).isEqualTo(2);
    assertThat(nseRows()).isEqualTo(2);
  }

  @Test
  void refusesWhenHashDoesNotMatch() throws IOException {
    byte[] file = zip(line("SYNTHA", "100", "105", "99", "104", "5000", ISIN_A));
    Path path = write("day.zip", file);
    List<Source> sources = List.of(new Source(path, DAY, "0".repeat(64)));

    assertThatThrownBy(() -> importer().importFiles(sources, Set.of(ISIN_A)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("SHA256");
    assertThat(nseRows()).isZero();
  }

  @Test
  void refusesFileWhoseExistingNseBarDiffers_andStoresNothingFromIt() throws IOException {
    long instrumentA =
        jdbc.sql("select id from instrument where isin = :isin")
            .param("isin", ISIN_A)
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into candle (instrument_id, bar_interval, source, ts, open, high, low, close,
                                volume, ingested_at)
            values (:id, 'DAY', 'NSE_BHAVCOPY_RAW', :ts, 99, 110, 98, 100, 1, now())
            """)
        .param("id", instrumentA)
        .param(
            "ts",
            java.sql.Timestamp.from(
                DAY.atStartOfDay(java.time.ZoneId.of("Asia/Kolkata")).toInstant()))
        .update();

    byte[] file =
        zip(
            line("SYNTHA", "100", "105", "99", "104", "5000", ISIN_A)
                + "\n"
                + line("SYNTHB", "50", "52", "49", "51", "7000", ISIN_B));
    Path path = write("day.zip", file);
    List<Source> sources = List.of(new Source(path, DAY, NseBhavcopyImporter.sha256Hex(file)));

    assertThatThrownBy(() -> importer().importFiles(sources, Set.of(ISIN_A, ISIN_B)))
        .isInstanceOf(NseBhavcopyException.class)
        .hasMessageContaining("differs");
    assertThat(nseRows()).isEqualTo(1);
    BigDecimal close =
        jdbc.sql("select close from candle where source = 'NSE_BHAVCOPY_RAW'")
            .query(BigDecimal.class)
            .single();
    assertThat(close).isEqualByComparingTo("100");
  }

  @Test
  void leavesUpstoxRowsUntouched() throws IOException {
    long instrumentA =
        jdbc.sql("select id from instrument where isin = :isin")
            .param("isin", ISIN_A)
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into candle (instrument_id, bar_interval, source, ts, open, high, low, close,
                                volume, ingested_at)
            values (:id, 'DAY', 'UPSTOX', :ts, 10, 12, 9, 11, 5, now())
            """)
        .param("id", instrumentA)
        .param(
            "ts",
            java.sql.Timestamp.from(
                DAY.atStartOfDay(java.time.ZoneId.of("Asia/Kolkata")).toInstant()))
        .update();

    byte[] file = zip(line("SYNTHA", "100", "105", "99", "104", "5000", ISIN_A));
    Path path = write("day.zip", file);
    List<Source> sources = List.of(new Source(path, DAY, NseBhavcopyImporter.sha256Hex(file)));
    importer().importFiles(sources, Set.of(ISIN_A));

    BigDecimal upstoxClose =
        jdbc.sql("select close from candle where source = 'UPSTOX'")
            .query(BigDecimal.class)
            .single();
    assertThat(upstoxClose).isEqualByComparingTo("11");
    assertThat(nseRows()).isEqualTo(1);
  }
}
