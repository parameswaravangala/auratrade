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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Opt-in harness for the four staged bhavcopy archives (OM-27 10787, 10789, 10794 review).
 *
 * <p>Gate: an absent {@code -Dom27.dataDir} skips; a blank or missing folder, a missing file or a
 * digest mismatch fails. Digests are pinned to OM-27 10728. Expected rows are read from the zip
 * entries directly and keyed by ISIN, date and interval, so the importer's own comparison is not
 * the check. A synthetic UPSTOX bar is seeded on a control instrument and archive date before the
 * import; the UPSTOX rows must be unchanged, and both sources must coexist for that key. Source
 * data is never written into the repository.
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

  /** Original control (RELIANCE, TCS, INFY) and the extra control (ASIANPAINT, OM-27 10786). */
  private static final String[][] INSTRUMENTS = {
    {"RELIANCE", "INE002A01018"},
    {"TCS", "INE467B01029"},
    {"INFY", "INE009A01021"},
    {"ASIANPAINT", "INE021A01026"}
  };

  /** Control cell for the coexistence check: an invented UPSTOX bar on a real archive key. */
  private static final String CONTROL_SYMBOL = "RELIANCE";

  private static final LocalDate CONTROL_DATE = LocalDate.of(2015, 2, 28);

  @Autowired JdbcClient jdbc;
  @Autowired NseBhavcopyImporter importer;

  @Test
  void importsPinnedArchivesReplaysAndKeepsOtherSourcesUnchanged() throws Exception {
    Path root = CorporateActionReconciliationTest.stagedRoot();
    Path archives = root.resolve("nse-historical").resolve("bhavcopy-samples");
    assertThat(archives).as("staged bhavcopy folder").isDirectory();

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
    Map<String, String> expected = expectedFromZips(archives);
    assertThat(expected).hasSize(16);

    truncateAll();
    insertInstruments();
    seedInventedUpstoxControl();
    String upstoxBefore = digest("UPSTOX");
    long upstoxRowsBefore = count("select count(*) from candle where source = 'UPSTOX'");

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
    assertThat(count("select count(*) from nse_bhavcopy_archive")).isEqualTo(4);
    assertThat(count("select count(*) from nse_bhavcopy_import_selection")).isEqualTo(16);

    String archiveDigest = digestArchives();
    String selectionDigest = digestSelections();

    List<FileResult> replay = importer.importFiles(sources, isins);
    assertThat(replay).hasSize(4);
    for (FileResult r : replay) {
      assertThat(r.outcome()).isEqualTo("REPLAYED");
      assertThat(r.inserted()).isZero();
      assertThat(r.alreadyPresent()).isEqualTo(4);
    }
    assertThat(count("select count(*) from nse_bhavcopy_archive")).isEqualTo(4);
    assertThat(count("select count(*) from nse_bhavcopy_import_selection")).isEqualTo(16);
    assertThat(digestArchives()).isEqualTo(archiveDigest);
    assertThat(digestSelections()).isEqualTo(selectionDigest);

    assertArchiveMappingIsExact();
    assertSelectionLinkageIsExact(expected);
    assertStoredRowsMatchTheZipKeys(expected);
    assertThat(countBySymbol("RELIANCE", "TCS", "INFY")).isEqualTo(12L);
    assertThat(countBySymbol("ASIANPAINT")).isEqualTo(4L);

    assertThat(count("select count(*) from candle where source = 'UPSTOX'"))
        .isEqualTo(upstoxRowsBefore);
    assertThat(digest("UPSTOX")).isEqualTo(upstoxBefore);
    assertThat(coexistingRows(CONTROL_SYMBOL, CONTROL_DATE))
        .containsExactlyInAnyOrder("UPSTOX", "NSE_BHAVCOPY_RAW");
  }

  // ---------- expected values, read from the zips without the importer ----------

  /** Keyed by ISIN|date. Rejects duplicate keys and rows whose ISIN does not match the symbol. */
  private static Map<String, String> expectedFromZips(Path archives) throws IOException {
    Map<String, String> out = new HashMap<>();
    for (Archive a : ARCHIVES) {
      int rows = 0;
      for (String[] row : readBhavcopy(archives.resolve(a.file()))) {
        rows++;
        // every row carries the trading date of its own file, read from the TIMESTAMP field
        assertThat(LocalDate.parse(row[10].trim(), ZIP_DATE))
            .as("TIMESTAMP in " + a.file())
            .isEqualTo(a.date());
        String symbol = row[0];
        String isin = row[12];
        if (!"EQ".equals(row[1]) || !isTracked(symbol)) {
          continue;
        }
        assertThat(isin).as("ISIN for " + symbol + " on " + a.date()).isEqualTo(isinOf(symbol));
        String key = isin + "|" + a.date() + "|DAY";
        assertThat(out.put(key, String.join(",", row[2], row[3], row[4], row[5], row[8])))
            .as("duplicate key " + key)
            .isNull();
      }
      assertThat(rows).as("data rows in " + a.file()).isEqualTo(a.dataRows());
    }
    return out;
  }

  private static final java.time.format.DateTimeFormatter ZIP_DATE =
      new java.time.format.DateTimeFormatterBuilder()
          .parseCaseInsensitive()
          .appendPattern("dd-MMM-uuuu")
          .toFormatter(java.util.Locale.ENGLISH);

  /** The archive table maps each pinned date to exactly the pinned file name and digest. */
  private void assertArchiveMappingIsExact() {
    List<Map<String, Object>> rows =
        jdbc.sql(
                "select trading_date::text as d, file_name as f, file_sha256 as h from nse_bhavcopy_archive")
            .query()
            .listOfRows();
    assertThat(rows).hasSize(4);
    Map<String, String> stored = new HashMap<>();
    for (Map<String, Object> r : rows) {
      stored.put(r.get("d").toString(), r.get("f") + "|" + r.get("h"));
    }
    for (Archive a : ARCHIVES) {
      assertThat(stored.get(a.date().toString()))
          .as("archive for " + a.date())
          .isEqualTo(a.file() + "|" + a.sha256());
    }
  }

  /** Each selection links an archive date to the instrument and bar it claims, nothing else. */
  private void assertSelectionLinkageIsExact(Map<String, String> expected) {
    List<Map<String, Object>> rows =
        jdbc.sql(
                """
                select a.trading_date::text as d, s.isin as isin, s.instrument_id as iid, s.ts::text as ts,
                       s.bar_interval as bi, s.source as src
                from nse_bhavcopy_import_selection s
                join nse_bhavcopy_archive a on a.id = s.archive_id
                """)
            .query()
            .listOfRows();
    assertThat(rows).hasSize(16);
    Set<String> keys = new java.util.HashSet<>();
    for (Map<String, Object> r : rows) {
      keys.add(r.get("isin") + "|" + r.get("d") + "|" + r.get("bi"));
      assertThat(r.get("src")).isEqualTo("NSE_BHAVCOPY_RAW");
      long joined =
          jdbc.sql(
                  """
                  select count(*) from candle c join instrument i on i.id = c.instrument_id
                  where c.instrument_id = :iid and i.isin = :isin and c.source = 'NSE_BHAVCOPY_RAW'
                    and c.bar_interval = :bi and c.ts = cast(:ts as timestamptz)
                  """)
              .param("iid", r.get("iid"))
              .param("isin", r.get("isin"))
              .param("bi", r.get("bi"))
              .param("ts", r.get("ts"))
              .query(Long.class)
              .single();
      assertThat(joined).isEqualTo(1L);
    }
    assertThat(keys).containsExactlyInAnyOrderElementsOf(expected.keySet());
  }

  private void assertStoredRowsMatchTheZipKeys(Map<String, String> expected) {
    List<Map<String, Object>> stored =
        jdbc.sql(
                """
                select i.isin as isin, (c.ts at time zone 'Asia/Kolkata')::date::text as d, c.bar_interval as bi,
                       c.open::text as o, c.high::text as h, c.low::text as l, c.close::text as c, c.volume as v
                from candle c join instrument i on i.id = c.instrument_id
                where c.source = 'NSE_BHAVCOPY_RAW'
                """)
            .query()
            .listOfRows();
    assertThat(stored).hasSize(16);
    Set<String> keys = new java.util.HashSet<>();
    for (Map<String, Object> row : stored) {
      String key = row.get("isin") + "|" + row.get("d") + "|" + row.get("bi");
      assertThat(keys.add(key)).as("distinct stored key " + key).isTrue();
      String exp = expected.get(key);
      assertThat(exp).as("zip entry for " + key).isNotNull();
      String[] e = exp.split(",");
      assertThat(new BigDecimal(row.get("o").toString()))
          .isEqualByComparingTo(new BigDecimal(e[0]));
      assertThat(new BigDecimal(row.get("h").toString()))
          .isEqualByComparingTo(new BigDecimal(e[1]));
      assertThat(new BigDecimal(row.get("l").toString()))
          .isEqualByComparingTo(new BigDecimal(e[2]));
      assertThat(new BigDecimal(row.get("c").toString()))
          .isEqualByComparingTo(new BigDecimal(e[3]));
      assertThat(((Number) row.get("v")).longValue()).isEqualTo(Long.parseLong(e[4]));
    }
    assertThat(keys).containsExactlyInAnyOrderElementsOf(expected.keySet());
  }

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
          out.add(f);
        }
      }
    }
    return out;
  }

  private static boolean isTracked(String symbol) {
    return isinOf(symbol) != null;
  }

  private static String isinOf(String symbol) {
    for (String[] i : INSTRUMENTS) {
      if (i[0].equals(symbol)) {
        return i[1];
      }
    }
    return null;
  }

  // ---------- database helpers ----------

  private void truncateAll() {
    jdbc.sql(
            """
            truncate historical_identity_extraction, historical_identity_observation, nse_bhavcopy_absence, nse_bhavcopy_import_selection, nse_bhavcopy_archive, candle_quality, candle,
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

  /** Invented UPSTOX DAY bar on a real archive key. Values are not market data. */
  private void seedInventedUpstoxControl() {
    jdbc.sql(
            """
            insert into candle (instrument_id, bar_interval, ts, open, high, low, close, volume, source, ingested_at)
            select id, 'DAY', timestamptz '2015-02-27 18:30:00+00', 1.0000, 2.0000, 0.5000, 1.5000, 1, 'UPSTOX', now()
            from instrument where trading_symbol = :s
            """)
        .param("s", CONTROL_SYMBOL)
        .update();
  }

  private List<String> coexistingRows(String symbol, LocalDate date) {
    return jdbc.sql(
            """
            select c.source from candle c join instrument i on i.id = c.instrument_id
            where i.trading_symbol = :s and c.bar_interval = 'DAY'
              and (c.ts at time zone 'Asia/Kolkata')::date = :d
            """)
        .param("s", symbol)
        .param("d", date)
        .query(String.class)
        .list();
  }

  private String digest(String source) {
    return jdbc.sql(
            """
            select coalesce(md5(string_agg(instrument_id || ':' || bar_interval || ':' || ts::text || ':' || open::text
                     || ':' || high::text || ':' || low::text || ':' || close::text || ':' || volume::text || ':' || source,
                     '|' order by instrument_id, bar_interval, ts)), '')
            from candle where source = :src
            """)
        .param("src", source)
        .query(String.class)
        .single();
  }

  private String digestArchives() {
    return jdbc.sql(
            """
            select coalesce(md5(string_agg(trading_date::text || ':' || file_name || ':' || file_sha256 || ':'
                     || file_bytes::text || ':' || data_rows::text, '|' order by trading_date)), '')
            from nse_bhavcopy_archive
            """)
        .query(String.class)
        .single();
  }

  private String digestSelections() {
    return jdbc.sql(
            """
            select coalesce(md5(string_agg(a.trading_date::text || ':' || s.instrument_id::text || ':' || s.isin
                     || ':' || s.bar_interval || ':' || s.source || ':' || s.ts::text || ':' || s.origin,
                     '|' order by a.trading_date, s.instrument_id)), '')
            from nse_bhavcopy_import_selection s join nse_bhavcopy_archive a on a.id = s.archive_id
            """)
        .query(String.class)
        .single();
  }

  private long countBySymbol(String... symbols) {
    return jdbc.sql(
            """
            select count(*) from candle c join instrument i on i.id = c.instrument_id
            where c.source = 'NSE_BHAVCOPY_RAW' and i.trading_symbol in (:s)
            """)
        .param("s", List.of(symbols))
        .query(Long.class)
        .single();
  }

  private long count(String sql) {
    return jdbc.sql(sql).query(Long.class).single();
  }
}
