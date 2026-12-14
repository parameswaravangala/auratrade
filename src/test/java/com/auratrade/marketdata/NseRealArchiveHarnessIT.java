package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.NseBhavcopyImporter.FileResult;
import com.auratrade.marketdata.NseBhavcopyImporter.Source;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Opt-in harness for the four staged bhavcopy archives (OM-27 10787, 10789, 10792 review).
 *
 * <p>Skips only when {@code -Dom27.dataDir} is absent. When it is set, a missing folder, missing
 * file or digest mismatch fails the test. Digests are pinned to the values recorded in OM-27 10728
 * from the founder-downloaded files. The expected OHLCV is read from the zip entries directly, not
 * from the importer, and compared to the stored decimals. A synthetic UPSTOX control is digested
 * before and after the import, to show the import leaves other sources unchanged. Source data is
 * never written into the repository.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class NseRealArchiveHarnessIT extends PostgresIntegrationTest {

  private record Archive(String file, LocalDate date, String sha256, int dataRows) {}

  /** Digests and row counts recorded in OM-27 10728. */
  private static final List<Archive> ARCHIVES =
      List.of(
          new Archive(
              "cm22MAR2014bhav.csv.zip",
              LocalDate.of(2014, 3, 22),
              "a83a1b9924ccc4b2c396fca69235027fced18f210f6c009dc5f22a324f7e9410",
              1375),
          new Archive(
              "cm28FEB2015bhav.csv.zip",
              LocalDate.of(2015, 2, 28),
              "17741347f64e1ec11d188da503f5aa8ee48ebd45661b383e560f68519f08fb55",
              1534),
          new Archive(
              "cm30OCT2016bhav.csv.zip",
              LocalDate.of(2016, 10, 30),
              "c2c0d671d8d4bbc8d20dbd5e18ebcb57267c603c3db8c8c69746fc73e86c624c",
              1626),
          new Archive(
              "cm19OCT2017bhav.csv.zip",
              LocalDate.of(2017, 10, 19),
              "6d7e502b7abe4e3cb39d52eed41e14515bf7e09db28cf2774d6ffbdfca307d86",
              1694));

  /** Control (12 cells from 10787) and the extra control added in 10786 (4 cells). */
  private static final String[][] INSTRUMENTS = {
    {"RELIANCE", "INE002A01018"},
    {"TCS", "INE467B01029"},
    {"INFY", "INE009A01021"},
    {"ASIANPAINT", "INE021A01026"}
  };

  @Autowired JdbcClient jdbc;
  @Autowired NseBhavcopyImporter importer;

  @Test
  void importsPinnedArchivesOnceReplaysAndMatchesTheZipValues() throws Exception {
    String dir = System.getProperty("om27.dataDir");
    Assumptions.assumeTrue(dir != null && !dir.isBlank(), "om27.dataDir not set; opt-in harness");
    Path archives = Path.of(dir, "nse-historical", "bhavcopy-samples");
    assertThat(archives).as("staged bhavcopy folder when om27.dataDir is set").isDirectory();

    truncateAll();
    insertInstruments();
    insertSyntheticUpstoxControl();
    String controlBefore = controlDigest();
    long controlRowsBefore = controlRows();

    List<Source> sources = new ArrayList<>();
    for (Archive a : ARCHIVES) {
      Path p = archives.resolve(a.file());
      assertThat(p).as("archive " + a.file()).isRegularFile();
      byte[] bytes = Files.readAllBytes(p);
      assertThat(NseBhavcopyImporter.sha256Hex(bytes))
          .as("pinned digest " + a.file())
          .isEqualTo(a.sha256());
      sources.add(new Source(p, a.date(), a.sha256()));
    }
    Set<String> isins =
        Set.of(INSTRUMENTS[0][1], INSTRUMENTS[1][1], INSTRUMENTS[2][1], INSTRUMENTS[3][1]);

    List<FileResult> first = importer.importFiles(sources, isins);
    assertThat(first).hasSize(4);
    for (int k = 0; k < 4; k++) {
      FileResult r = first.get(k);
      assertThat(r.outcome()).isEqualTo("IMPORTED");
      assertThat(r.inserted()).isEqualTo(4);
      assertThat(r.alreadyPresent()).isZero();
      assertThat(r.dataRows()).isEqualTo(ARCHIVES.get(k).dataRows());
    }

    List<FileResult> replay = importer.importFiles(sources, isins);
    for (FileResult r : replay) {
      assertThat(r.outcome()).isEqualTo("REPLAYED");
      assertThat(r.inserted()).isZero();
      assertThat(r.alreadyPresent()).isEqualTo(4);
    }

    assertThat(count("select count(*) from nse_bhavcopy_archive")).isEqualTo(4);
    assertThat(count("select count(*) from nse_bhavcopy_import_selection")).isEqualTo(16);
    assertThat(count("select count(*) from candle where source = 'NSE_BHAVCOPY_RAW'"))
        .isEqualTo(16);
    assertThat(countBySymbol("RELIANCE", "TCS", "INFY")).isEqualTo(12); // original control scope
    assertThat(countBySymbol("ASIANPAINT")).isEqualTo(4); // extra control, reported separately

    assertStoredValuesMatchTheZipEntries(archives);

    assertThat(controlRows()).isEqualTo(controlRowsBefore);
    assertThat(controlDigest()).isEqualTo(controlBefore);
  }

  // ---------- independent check of stored values against the zip entries ----------

  private void assertStoredValuesMatchTheZipEntries(Path archives) throws IOException {
    Map<String, String[]> expected = new HashMap<>();
    for (Archive a : ARCHIVES) {
      for (String[] row : readBhavcopy(archives.resolve(a.file()))) {
        String symbol = row[0];
        if (!isTracked(symbol) || !"EQ".equals(row[1])) {
          continue;
        }
        expected.put(symbol + "|" + a.date(), row);
      }
    }
    assertThat(expected).hasSize(16);

    List<Map<String, Object>> stored =
        jdbc.sql(
                """
                select i.trading_symbol as sym, (c.ts at time zone 'Asia/Kolkata')::date::text as d,
                       c.open::text as o, c.high::text as h, c.low::text as l, c.close::text as c,
                       c.volume as v
                from candle c join instrument i on i.id = c.instrument_id
                where c.source = 'NSE_BHAVCOPY_RAW'
                """)
            .query()
            .listOfRows();
    assertThat(stored).hasSize(16);
    for (Map<String, Object> row : stored) {
      String key = row.get("sym") + "|" + row.get("d");
      String[] exp = expected.get(key);
      assertThat(exp).as("zip entry for " + key).isNotNull();
      assertThat(new BigDecimal(row.get("o").toString()))
          .isEqualByComparingTo(new BigDecimal(exp[2]));
      assertThat(new BigDecimal(row.get("h").toString()))
          .isEqualByComparingTo(new BigDecimal(exp[3]));
      assertThat(new BigDecimal(row.get("l").toString()))
          .isEqualByComparingTo(new BigDecimal(exp[4]));
      assertThat(new BigDecimal(row.get("c").toString()))
          .isEqualByComparingTo(new BigDecimal(exp[5]));
      assertThat(((Number) row.get("v")).longValue()).isEqualTo(Long.parseLong(exp[6]));
    }
  }

  /**
   * Reads one bhavcopy zip without the importer: returns {symbol, series, open, high, low, close,
   * volume}.
   */
  private static List<String[]> readBhavcopy(Path zip) throws IOException {
    List<String[]> out = new ArrayList<>();
    try (ZipInputStream zin = new ZipInputStream(Files.newInputStream(zip))) {
      ZipEntry e;
      while ((e = zin.getNextEntry()) != null) {
        if (!e.getName().endsWith(".csv")) {
          continue;
        }
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        zin.transferTo(buf);
        String[] lines = buf.toString(StandardCharsets.UTF_8).split("\r?\n");
        for (int i = 1; i < lines.length; i++) {
          String[] f = lines[i].split(",", -1);
          out.add(new String[] {f[0], f[1], f[2], f[3], f[4], f[5], f[8]});
        }
      }
    }
    return out;
  }

  private static boolean isTracked(String symbol) {
    for (String[] i : INSTRUMENTS) {
      if (i[0].equals(symbol)) {
        return true;
      }
    }
    return false;
  }

  // ---------- database helpers ----------

  private void truncateAll() {
    jdbc.sql(
            """
            truncate nse_bhavcopy_import_selection, nse_bhavcopy_archive, candle_quality, candle,
                     instrument_provider_key, instrument restart identity cascade
            """)
        .update();
  }

  private void insertInstruments() {
    for (String[] i : INSTRUMENTS) {
      jdbc.sql(
              """
              insert into instrument (exchange, segment, trading_symbol, series, instrument_type, name, isin,
                                      tick_size, lot_size, first_seen_on, last_seen_on)
              values ('NSE', 'EQ', :s, 'EQ', 'EQ', :s, :isin, 0.05, 1, '2014-01-01', '2026-12-13')
              """)
          .param("s", i[0])
          .param("isin", i[1])
          .update();
    }
  }

  /** Synthetic UPSTOX control: a separate instrument with invented values, never real data. */
  private void insertSyntheticUpstoxControl() {
    jdbc.sql(
            """
            insert into instrument (exchange, segment, trading_symbol, series, instrument_type, name, isin,
                                    tick_size, lot_size, first_seen_on, last_seen_on)
            values ('NSE', 'EQ', 'SYNTHCTRL', 'EQ', 'EQ', 'SYNTHETIC CONTROL', 'INE000T00099', 0.05, 1,
                    '2014-01-01', '2026-12-13')
            """)
        .update();
    jdbc.sql(
            """
            insert into candle (instrument_id, bar_interval, ts, open, high, low, close, volume, source, ingested_at)
            select id, 'DAY', timestamptz '2014-03-23 18:30:00+00', 100, 101, 99, 100.5, 1000, 'UPSTOX', now()
            from instrument where trading_symbol = 'SYNTHCTRL'
            """)
        .update();
    jdbc.sql(
            """
            insert into candle (instrument_id, bar_interval, ts, open, high, low, close, volume, source, ingested_at)
            select id, 'DAY', timestamptz '2014-03-24 18:30:00+00', 102, 103, 101, 102.5, 2000, 'UPSTOX', now()
            from instrument where trading_symbol = 'SYNTHCTRL'
            """)
        .update();
  }

  private String controlDigest() {
    return jdbc.sql(
            """
            select coalesce(md5(string_agg(instrument_id || ':' || ts::text || ':' || open::text || ':' || high::text
                     || ':' || low::text || ':' || close::text || ':' || volume::text, '|' order by instrument_id, ts)), '')
            from candle where source = 'UPSTOX'
            """)
        .query(String.class)
        .single();
  }

  private long controlRows() {
    return count("select count(*) from candle where source = 'UPSTOX'");
  }

  private long countBySymbol(String... symbols) {
    return jdbc.sql(
            """
            select count(*) from candle c join instrument i on i.id = c.instrument_id
            where c.source = 'NSE_BHAVCOPY_RAW' and i.trading_symbol = any(:s)
            """)
        .param("s", List.of(symbols))
        .query(Long.class)
        .single();
  }

  private long count(String sql) {
    return jdbc.sql(sql).query(Long.class).single();
  }
}
