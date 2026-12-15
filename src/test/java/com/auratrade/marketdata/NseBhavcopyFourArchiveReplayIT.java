package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.NseBhavcopyImporter.FileResult;
import com.auratrade.marketdata.NseBhavcopyImporter.Source;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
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

/**
 * Synthetic equivalent of the four founder archives (OM-27 10746): four trading dates, three
 * instruments each, twelve EQ rows, in an isolated test database. The values are invented; the
 * dates match the four special sessions and the layout matches the bhavcopy format. Checks archive
 * and selection counts, exact stored values, a zero-row replay, and an unchanged digest of the
 * pre-existing UPSTOX rows.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class NseBhavcopyFourArchiveReplayIT extends PostgresIntegrationTest {

  private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
  private static final String[] ISINS = {"INE000T00021", "INE000T00022", "INE000T00023"};
  private static final String[] SYMBOLS = {"SYNTHA", "SYNTHB", "SYNTHC"};
  private static final List<LocalDate> DATES =
      List.of(
          LocalDate.of(2014, 3, 22),
          LocalDate.of(2015, 2, 28),
          LocalDate.of(2016, 10, 30),
          LocalDate.of(2017, 10, 19));

  @Autowired JdbcClient jdbc;
  @Autowired PlatformTransactionManager transactions;
  @Autowired TradingCalendar calendar;

  @TempDir Path dir;

  private final Clock clock = Clock.fixed(Instant.parse("2026-12-13T00:00:00Z"), ZoneOffset.UTC);

  @BeforeEach
  void setUp() {
    jdbc.sql(
            """
            truncate historical_identity_extraction, historical_identity_observation, nse_bhavcopy_absence, nse_bhavcopy_import_selection, nse_bhavcopy_archive, candle_quality, candle,
                     instrument_provider_key, instrument restart identity cascade
            """)
        .update();
    for (int i = 0; i < ISINS.length; i++) {
      jdbc.sql(
              """
              insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                                      name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
              values ('NSE', 'EQ', :symbol, 'EQ', 'EQ', 'SYNTHETIC', :isin, 0.05, 1,
                      '2014-01-01', '2026-12-13')
              """)
          .param("symbol", SYMBOLS[i])
          .param("isin", ISINS[i])
          .update();
    }
  }

  private static String row(String symbol, String isin, String date, int seed) {
    int open = 100 + seed;
    return String.join(
        ",",
        symbol,
        "EQ",
        open + ".00",
        (open + 5) + ".00",
        (open - 1) + ".00",
        (open + 2) + ".50",
        (open + 2) + ".50",
        (open + 2) + ".50",
        String.valueOf(1000 + seed),
        "5000",
        date,
        "10",
        isin,
        "");
  }

  /** Bhavcopy trade-date text, e.g. 22-MAR-2014. */
  static String bhavDate(LocalDate date) {
    return date.format(
            java.time.format.DateTimeFormatter.ofPattern("dd-MMM-uuuu", java.util.Locale.ENGLISH))
        .toUpperCase(java.util.Locale.ROOT);
  }

  private static byte[] archive(String date, int dayIndex) throws IOException {
    List<String> lines = new ArrayList<>();
    lines.add(NseBhavcopyParser.HEADER);
    for (int i = 0; i < ISINS.length; i++) {
      lines.add(row(SYMBOLS[i], ISINS[i], date, dayIndex * 10 + i));
    }
    lines.add(row("SYNTHX", "INE000T00099", date, 99));
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream out = new ZipOutputStream(bytes)) {
      out.putNextEntry(new ZipEntry("synthetic.csv"));
      out.write((String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
      out.closeEntry();
    }
    return bytes.toByteArray();
  }

  private String digestUpstox() {
    return jdbc.sql(
            """
            select coalesce(md5(string_agg(concat_ws('|', instrument_id, ts::text, open, high, low,
                   close, volume), E'\\n' order by instrument_id, ts)), 'none')
            from candle where source = 'UPSTOX'
            """)
        .query(String.class)
        .single();
  }

  private long count(String sql) {
    return jdbc.sql(sql).query(Long.class).single();
  }

  @Test
  void fourArchivesReplayWithExactCountsValuesAndUnchangedUpstoxRows() throws IOException {
    long isinA =
        jdbc.sql("select id from instrument where isin = :isin")
            .param("isin", ISINS[0])
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into candle (instrument_id, bar_interval, source, ts, open, high, low, close,
                                volume, ingested_at)
            values (:id, 'DAY', 'UPSTOX', :ts, 10, 12, 9, 11, 5, now())
            """)
        .param("id", isinA)
        .param("ts", Timestamp.from(DATES.get(0).atStartOfDay(IST).toInstant()))
        .update();
    String before = digestUpstox();

    List<Source> sources = new ArrayList<>();
    for (int d = 0; d < DATES.size(); d++) {
      String date = bhavDate(DATES.get(d));
      byte[] bytes = archive(date, d);
      Path path = Files.write(dir.resolve("archive-" + DATES.get(d) + ".zip"), bytes);
      sources.add(new Source(path, DATES.get(d), NseBhavcopyImporter.sha256Hex(bytes)));
    }
    Set<String> isins = Set.of(ISINS);
    NseBhavcopyImporter importer = new NseBhavcopyImporter(jdbc, transactions, calendar, clock);

    List<FileResult> first = importer.importFiles(sources, isins);
    assertThat(first).extracting(FileResult::outcome).containsOnly("IMPORTED");
    assertThat(first).extracting(FileResult::dataRows).containsOnly(4);
    assertThat(count("select count(*) from nse_bhavcopy_archive")).isEqualTo(4);
    assertThat(count("select count(*) from nse_bhavcopy_import_selection")).isEqualTo(12);
    assertThat(count("select count(*) from candle where source = 'NSE_BHAVCOPY_RAW'"))
        .isEqualTo(12);
    assertThat(
            count("select count(*) from nse_bhavcopy_import_selection where origin = 'INSERTED'"))
        .isEqualTo(12);

    // Exact stored close for the first instrument on the first date: seed 0 gives close 102.50.
    java.math.BigDecimal close =
        jdbc.sql(
                """
                select c.close from candle c join instrument i on i.id = c.instrument_id
                where i.isin = :isin and c.source = 'NSE_BHAVCOPY_RAW' and c.ts = :ts
                """)
            .param("isin", ISINS[0])
            .param("ts", Timestamp.from(DATES.get(0).atStartOfDay(IST).toInstant()))
            .query(java.math.BigDecimal.class)
            .single();
    assertThat(close).isEqualByComparingTo("102.50");

    List<FileResult> replay = importer.importFiles(sources, isins);
    assertThat(replay).extracting(FileResult::outcome).containsOnly("REPLAYED");
    assertThat(count("select count(*) from nse_bhavcopy_archive")).isEqualTo(4);
    assertThat(count("select count(*) from nse_bhavcopy_import_selection")).isEqualTo(12);
    assertThat(count("select count(*) from candle where source = 'NSE_BHAVCOPY_RAW'"))
        .isEqualTo(12);

    assertThat(digestUpstox()).isEqualTo(before);
  }
}
