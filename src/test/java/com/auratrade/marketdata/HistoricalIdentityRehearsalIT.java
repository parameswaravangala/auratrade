package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.marketdata.HistoricalIdentityLoader.ArchiveCheck;
import com.auratrade.marketdata.HistoricalIdentityLoader.Report;
import com.auratrade.marketdata.NseBhavcopyImporter.FileResult;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Date;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * OM-27 rehearsal (review corrections 2 and 4): the real loader and importer on a restored scratch
 * database, with exact expectations that are derived independently of the importer. Never run
 * against master.
 *
 * <p>Off unless {@code OM27_REHEARSAL=true}. Before the Spring context exists, before any migration
 * and before any write, a static guard refuses (the class fails) unless all of these hold:
 *
 * <ul>
 *   <li>{@code SPRING_DATASOURCE_URL} is localhost or 127.0.0.1 and names exactly database {@value
 *       #SCRATCH_DATABASE}, and {@code OM27_EXPECTED_DATABASE} says the same;
 *   <li>the database holds the sentinel row written by the launcher, whose token equals {@code
 *       OM27_SENTINEL};
 *   <li>the baseline is pristine: 10,153 instruments, none historical, 10,153 provider keys, no
 *       archive, import, observation, extraction, absence or raw candle rows, 1,478 registered
 *       hashes, and Flyway at version 84.
 * </ul>
 *
 * <p>Flyway, the scheduled jobs and the live feed are off for this context. The evidence (a summary
 * and a per-file CSV) goes to {@code OM27_EVIDENCE_DIR}.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
      "spring.datasource.url=" + Om27RehearsalGuard.ISOLATED_URL,
      "spring.datasource.username=${OM27_DB_USER}",
      "spring.datasource.password=${OM27_DB_PASSWORD}",
      "spring.flyway.enabled=false",
      "auratrade.jobs.enabled=false",
      "auratrade.marketdata.upstox.stream.enabled=false",
      "auratrade.marketdata.historical-identity.enabled=true",
    })
@EnabledIfEnvironmentVariable(named = "OM27_REHEARSAL", matches = "true")
class HistoricalIdentityRehearsalIT {

  static final String SCRATCH_DATABASE = "auratrade_om27_rehearsal";

  private static final List<Om27RehearsalGuard.Check> ISOLATED_BASELINE =
      List.of(
          new Om27RehearsalGuard.Check(
              "select count(*)::text from instrument", "10153", "baseline instruments"),
          new Om27RehearsalGuard.Check(
              "select count(*)::text from instrument where identity_scope = 'HISTORICAL_ONLY'",
              "0",
              "baseline historical instruments"),
          new Om27RehearsalGuard.Check(
              "select count(*)::text from instrument_provider_key",
              "10153",
              "baseline provider keys"),
          new Om27RehearsalGuard.Check(
              "select count(*)::text from nse_bhavcopy_archive", "0", "baseline archives"),
          new Om27RehearsalGuard.Check(
              "select count(*)::text from nse_bhavcopy_import_selection",
              "0",
              "baseline selections"),
          new Om27RehearsalGuard.Check(
              "select count(*)::text from nse_bhavcopy_absence", "0", "baseline absences"),
          new Om27RehearsalGuard.Check(
              "select count(*)::text from historical_identity_observation",
              "0",
              "baseline observations"),
          new Om27RehearsalGuard.Check(
              "select count(*)::text from historical_identity_extraction",
              "0",
              "baseline extractions"),
          new Om27RehearsalGuard.Check(
              "select count(*)::text from candle where source = 'NSE_BHAVCOPY_RAW'",
              "0",
              "baseline raw candles"),
          new Om27RehearsalGuard.Check(
              "select count(*)::text from nse_bhavcopy_expected_hash",
              "0",
              "baseline registrations (the master state: none)"),
          new Om27RehearsalGuard.Check(
              "select max(version::int)::text from flyway_schema_history where success",
              "84",
              "Flyway version"));

  private static final DateTimeFormatter NSE_DATE =
      new DateTimeFormatterBuilder()
          .parseCaseInsensitive()
          .appendPattern("dd-MMM-uuuu")
          .toFormatter(Locale.ENGLISH)
          .withResolverStyle(ResolverStyle.STRICT);

  static {
    // Runs when JUnit loads the class, before any Spring context. Declared after the fields it uses
    // so they are initialised first. Off unless the flag is set, so an ordinary build that
    // discovers
    // this class does not touch a database.
    if ("true".equals(System.getenv("OM27_REHEARSAL"))) {
      try {
        Om27RehearsalGuard.check(
            Om27RehearsalGuard.ISOLATED_URL, SCRATCH_DATABASE, ISOLATED_BASELINE);
      } catch (SQLException | RuntimeException e) {
        throw new ExceptionInInitializerError("rehearsal refused: " + e.getMessage());
      }
    }
  }

  @Autowired JdbcClient jdbc;
  @Autowired HistoricalIdentityLoader loader;
  @Autowired NseBhavcopyImporter importer;
  @Autowired NseBhavcopyCampaign campaign;

  @Test
  void rehearsalMatchesTheDesignExactlyAndLeavesExistingRowsUnchanged() throws Exception {
    Path root = Path.of(System.getenv("OM27_ARCHIVE_ROOT"));
    Path isinFile = Path.of(System.getenv("OM27_ISIN_FILE"));
    Path evidence = Path.of(System.getenv("OM27_EVIDENCE_DIR"));
    Files.createDirectories(evidence);
    StringBuilder summary = new StringBuilder("OM-27 rehearsal, scratch database only\n");

    // Digests of every row this migration must not change, taken before the first write.
    String liveBefore =
        digest("select t::text from instrument t where identity_scope = 'LIVE_MASTER'");
    String keysBefore = digest("select t::text from instrument_provider_key t");
    String otherCandlesBefore =
        digest("select t::text from candle t where source <> 'NSE_BHAVCOPY_RAW'");
    summary
        .append("before live_master=")
        .append(liveBefore)
        .append(" provider_keys=")
        .append(keysBefore)
        .append(" other_candles=")
        .append(otherCandlesBefore)
        .append('\n');

    // Register the 1,478 pinned archive hashes, as runbook Step 2b does on master. The importer
    // refuses any archive without exactly one registration.
    int registered = 0;
    for (Map.Entry<String, String> entry :
        HistoricalIdentityLoader.loadProductionManifest().entrySet()) {
      LocalDate date = HistoricalIdentityLoader.archiveDate(entry.getKey());
      if (campaign
          .registerExpectedHash(date, entry.getValue(), "nse-archive-manifest")
          .newlyRegistered()) {
        registered++;
      }
    }
    assertThat(registered).isEqualTo(1478);
    assertThat(count("nse_bhavcopy_expected_hash")).isEqualTo(1478);

    // Archive check, then a dry run, then the write.
    ArchiveCheck archives = loader.verifyArchives(root);
    assertThat(archives.files()).isEqualTo(1478);
    assertThat(archives.first()).isEqualTo(LocalDate.of(2014, 1, 1));
    assertThat(archives.last()).isEqualTo(LocalDate.of(2019, 12, 31));

    Report dry = loader.provision(root, isinFile, false);
    assertThat(dry.dryRun()).isTrue();
    assertThat(dry.isins()).isEqualTo(942);
    assertThat(dry.liveRows()).isEqualTo(106);
    assertThat(dry.alreadyHistorical()).isZero();
    assertThat(dry.newHistorical()).isEqualTo(836);

    long instrumentsBefore = count("instrument");
    Report write = loader.provision(root, isinFile, true);
    assertThat(write.dryRun()).isFalse();
    assertThat(write.liveRows()).isEqualTo(106);
    assertThat(write.alreadyHistorical()).isZero();
    assertThat(write.newHistorical()).isEqualTo(836);
    assertThat(write.historicalAfter()).isEqualTo(836);
    assertThat(count("instrument")).isEqualTo(instrumentsBefore + 836);
    summary.append("provision dry-run isins=942 live=106 new=836; write new=836 after=836\n");

    // The import, through the manifest-bound path. Every file IMPORTED; exact totals.
    List<FileResult> first = importThroughLoader();
    assertThat(first).hasSize(1478);
    assertThat(first).allMatch(r -> r.outcome().equals("IMPORTED"));
    long inserted = sum(first, FileResult::inserted);
    assertThat(sum(first, FileResult::alreadyPresent)).isZero();
    assertThat(sum(first, FileResult::noEqObservations)).isEqualTo(613340);
    assertThat(inserted).isEqualTo(778936);
    writeFileEvidence(evidence.resolve("per-file.csv"), first);
    summary
        .append("import files=1478 IMPORTED inserted=")
        .append(inserted)
        .append(" absences=613340\n");

    // Database-side counts, each fixed by the design.
    assertThat(count("nse_bhavcopy_import_selection")).isEqualTo(778936);
    assertThat(count("candle where source = 'NSE_BHAVCOPY_RAW' and bar_interval = 'DAY'"))
        .isEqualTo(778936);
    assertThat(count("nse_bhavcopy_absence")).isEqualTo(613340);
    assertThat(count("historical_identity_extraction")).isEqualTo(1392276);
    assertThat(
            jdbc.sql("select coalesce(sum(row_count), 0) from historical_identity_observation")
                .query(Long.class)
                .single())
        .isEqualTo(882074);

    // Independent reconciliation: the zip files are read here, not by the importer.
    Independent expected = Independent.from(root, isinFile);
    assertThat(expected.eqPairs()).isEqualTo(778936);
    assertThat(expected.seriesRows()).containsEntry("EQ", 778936L);
    assertThat(expected.seriesRows().values().stream().mapToLong(Long::longValue).sum())
        .isEqualTo(882074);
    assertThat(expected.absences()).isEqualTo(613340);
    assertThat(seriesObservationCounts()).isEqualTo(expected.seriesRows());
    assertThat(absenceCountsByDate()).isEqualTo(expected.absencesByDate());
    assertThat(ohlcvDigest()).isEqualTo(expected.ohlcvDigest());
    assertThat(
            sortedDigest(
                "select s.isin || '|' || a.trading_date::text from nse_bhavcopy_import_selection s"
                    + " join nse_bhavcopy_archive a on a.id = s.archive_id where s.bar_interval = 'DAY'"))
        .isEqualTo(expected.eqKeyDigest());
    assertThat(
            sortedDigest(
                "select b.isin || '|' || a.trading_date::text from nse_bhavcopy_absence b"
                    + " join nse_bhavcopy_archive a on a.id = b.archive_id"))
        .isEqualTo(expected.absenceKeyDigest());
    assertThat(
            sortedDigest(
                "select e.isin || '|' || a.trading_date::text from historical_identity_extraction e"
                    + " join nse_bhavcopy_archive a on a.id = e.archive_id"))
        .isEqualTo(expected.extractionKeyDigest());
    assertThat(count("historical_identity_extraction")).isEqualTo(expected.extractionKeys());
    assertThat(
            sortedDigest(
                "select o.isin || '|' || a.trading_date::text || '|' || o.series || '|' || o.symbol"
                    + " || '|' || o.row_count::text from historical_identity_observation o"
                    + " join nse_bhavcopy_archive a on a.id = o.archive_id"))
        .isEqualTo(expected.observationKeyDigest());
    assertThat(count("historical_identity_observation")).isEqualTo(expected.observationKeys());
    summary
        .append("independent eq_pairs=")
        .append(expected.eqPairs())
        .append(" series=")
        .append(expected.seriesRows())
        .append(" absences=")
        .append(expected.absences())
        .append(" ohlcv=")
        .append(expected.ohlcvDigest())
        .append('\n');

    // Replay: a second run changes nothing, and every file says so.
    List<FileResult> again = importThroughLoader();
    assertThat(again).hasSize(1478);
    assertThat(again).allMatch(r -> r.outcome().equals("REPLAYED"));
    assertThat(sum(again, FileResult::inserted)).isZero();
    Report replay = loader.provision(root, isinFile, true);
    assertThat(replay.newHistorical()).isZero();
    assertThat(replay.alreadyHistorical()).isEqualTo(836);
    summary.append("replay files=1478 REPLAYED inserted=0; provision new=0 already=836\n");

    // Nothing that existed before the window moved, and no historical exposure exists.
    assertThat(digest("select t::text from instrument t where identity_scope = 'LIVE_MASTER'"))
        .isEqualTo(liveBefore);
    assertThat(digest("select t::text from instrument_provider_key t")).isEqualTo(keysBefore);
    assertThat(digest("select t::text from candle t where source <> 'NSE_BHAVCOPY_RAW'"))
        .isEqualTo(otherCandlesBefore);
    assertThat(
            jdbc.sql(
                    """
                    select (select count(*) from instrument_provider_key k join instrument i
                             on i.id = k.instrument_id where i.identity_scope = 'HISTORICAL_ONLY')
                         + (select count(*) from watchlist_item w join instrument i
                             on i.id = w.instrument_id where i.identity_scope = 'HISTORICAL_ONLY')
                         + (select count(*) from paper_position p join instrument i
                             on i.id = p.instrument_id where i.identity_scope = 'HISTORICAL_ONLY')
                         + (select count(*) from paper_order o join instrument i
                             on i.id = o.instrument_id where i.identity_scope = 'HISTORICAL_ONLY')
                    """)
                .query(Long.class)
                .single())
        .isZero();
    summary.append("unchanged live_master, provider_keys, other_candles; historical exposure 0\n");
    Files.writeString(evidence.resolve("summary.txt"), summary.toString(), StandardCharsets.UTF_8);
  }

  private List<FileResult> importThroughLoader() {
    return loader.importArchives(
        Path.of(System.getenv("OM27_ARCHIVE_ROOT")),
        Path.of(System.getenv("OM27_ISIN_FILE")),
        importer);
  }

  private static long sum(
      List<FileResult> results, java.util.function.ToIntFunction<FileResult> f) {
    long total = 0;
    for (FileResult r : results) {
      total += f.applyAsInt(r);
    }
    return total;
  }

  private long count(String fromAndWhere) {
    return jdbc.sql("select count(*) from " + fromAndWhere).query(Long.class).single();
  }

  /** SHA-256 of the rows of a one-column text query, sorted in the database. */
  private String digest(String rowsSql) {
    return jdbc.sql(
            "select encode(sha256(convert_to(coalesce(string_agg(x, E'\\n' order by x), ''), 'UTF8')),"
                + " 'hex') from ("
                + rowsSql
                + ") s(x)")
        .query(String.class)
        .single();
  }

  /** Digest of one text column, sorted in Java so it matches {@link Independent#digest}. */
  private String sortedDigest(String sql) {
    List<String> rows = new ArrayList<>(jdbc.sql(sql).query(String.class).list());
    Collections.sort(rows);
    return Independent.digest(rows);
  }

  /**
   * Every EQ candle written from the archives: ISIN, IST trading day and OHLCV, sorted, digested.
   */
  private String ohlcvDigest() {
    List<String> rows =
        jdbc.sql(
                """
                select i.isin || '|' || to_char((c.ts at time zone 'Asia/Kolkata')::date, 'YYYY-MM-DD')
                       || '|' || c.open::text || '|' || c.high::text || '|' || c.low::text
                       || '|' || c.close::text || '|' || c.volume::text
                  from candle c join instrument i on i.id = c.instrument_id
                 where c.source = 'NSE_BHAVCOPY_RAW' and c.bar_interval = 'DAY' and i.exchange = 'NSE'
                """)
            .query(String.class)
            .list();
    List<String> normalised = new ArrayList<>(rows.size());
    for (String row : rows) {
      normalised.add(Independent.normaliseCandleLine(row));
    }
    Collections.sort(normalised);
    return Independent.digest(normalised);
  }

  private Map<String, Long> seriesObservationCounts() {
    Map<String, Long> counts = new TreeMap<>();
    for (Map<String, Object> row :
        jdbc.sql(
                "select series, sum(row_count) as n from historical_identity_observation group by series")
            .query()
            .listOfRows()) {
      counts.put(String.valueOf(row.get("series")), ((Number) row.get("n")).longValue());
    }
    return counts;
  }

  private Map<LocalDate, Long> absenceCountsByDate() {
    Map<LocalDate, Long> counts = new TreeMap<>();
    for (Map<String, Object> row :
        jdbc.sql(
                """
                select a.trading_date as d, count(*) as n
                  from nse_bhavcopy_absence b join nse_bhavcopy_archive a on a.id = b.archive_id
                 group by a.trading_date
                """)
            .query()
            .listOfRows()) {
      counts.put(((Date) row.get("d")).toLocalDate(), ((Number) row.get("n")).longValue());
    }
    return counts;
  }

  private static void writeFileEvidence(Path out, List<FileResult> results) throws IOException {
    StringBuilder csv =
        new StringBuilder(
            "file,trading_date,sha256,data_rows,inserted,already_present,outcome,no_eq\n");
    for (FileResult r : results) {
      csv.append(r.fileName())
          .append(',')
          .append(r.tradingDate())
          .append(',')
          .append(r.sha256())
          .append(',')
          .append(r.dataRows())
          .append(',')
          .append(r.inserted())
          .append(',')
          .append(r.alreadyPresent())
          .append(',')
          .append(r.outcome())
          .append(',')
          .append(r.noEqObservations())
          .append('\n');
    }
    Files.writeString(out, csv.toString(), StandardCharsets.UTF_8);
  }

  /**
   * An independent reading of the archives. The zip files are read here and every expectation is
   * derived from the rows, not from the importer's own counts: the EQ rows of the quarantined ISINs
   * (ISIN, date, OHLCV), the rows of every series, and the absences per archive date.
   */
  record Independent(
      long eqPairs,
      Map<String, Long> seriesRows,
      long absences,
      Map<LocalDate, Long> absencesByDate,
      String ohlcvDigest,
      String eqKeyDigest,
      String absenceKeyDigest,
      long extractionKeys,
      String extractionKeyDigest,
      long observationKeys,
      String observationKeyDigest) {

    static Independent from(Path root, Path isinFile) throws IOException {
      Set<String> isins =
          HistoricalIdentityLoader.readQuarantine(
              isinFile,
              HistoricalIdentityLoader.QUARANTINE_SHA256,
              HistoricalIdentityLoader.PINNED);
      Map<String, Long> seriesRows = new TreeMap<>();
      Map<LocalDate, Long> absencesByDate = new TreeMap<>();
      List<String> eqLines = new ArrayList<>();
      long absences = 0;
      List<String> eqKeys = new ArrayList<>();
      List<String> absenceKeys = new ArrayList<>();
      List<String> extractionKeys = new ArrayList<>();
      // isin|date|series|symbol -> rows, the same key the observation table is unique on.
      Map<String, Long> observations = new TreeMap<>();
      for (String name : manifestNames()) {
        LocalDate date = HistoricalIdentityLoader.archiveDate(name);
        Set<String> eqPresent = new TreeSet<>();
        for (String[] row : rowsOf(root.resolve(name))) {
          String isin = row[12];
          if (!isins.contains(isin)) {
            continue;
          }
          String series = row[1];
          seriesRows.merge(series, 1L, Long::sum);
          observations.merge(isin + "|" + date + "|" + series + "|" + row[0].trim(), 1L, Long::sum);
          if (!"EQ".equals(series)) {
            continue;
          }
          if (!LocalDate.parse(row[10].trim(), NSE_DATE).equals(date)) {
            throw new IllegalStateException("EQ row dated away from its file: " + name);
          }
          if (!eqPresent.add(isin)) {
            throw new IllegalStateException("two EQ rows for one ISIN in " + name);
          }
          eqLines.add(
              normaliseCandleLine(
                  String.join("|", isin, date.toString(), row[2], row[3], row[4], row[5], row[8])));
        }
        long absentHere = isins.size() - eqPresent.size();
        absences += absentHere;
        absencesByDate.put(date, absentHere);
        for (String isin : eqPresent) {
          eqKeys.add(isin + "|" + date);
        }
        for (String isin : isins) {
          if (!eqPresent.contains(isin)) {
            absenceKeys.add(isin + "|" + date);
          }
          // Every allowlisted ISIN gets one extraction marker per archive, present or not.
          extractionKeys.add(isin + "|" + date);
        }
      }
      List<String> observationLines = new ArrayList<>(observations.size());
      for (Map.Entry<String, Long> e : observations.entrySet()) {
        observationLines.add(e.getKey() + "|" + e.getValue());
      }
      Collections.sort(eqLines);
      Collections.sort(eqKeys);
      Collections.sort(absenceKeys);
      Collections.sort(extractionKeys);
      Collections.sort(observationLines);
      return new Independent(
          eqLines.size(),
          seriesRows,
          absences,
          absencesByDate,
          digest(eqLines),
          digest(eqKeys),
          digest(absenceKeys),
          extractionKeys.size(),
          digest(extractionKeys),
          observationLines.size(),
          digest(observationLines));
    }

    /** Normalises a candle line so both sides compare at scale 4 for prices and integer volume. */
    static String normaliseCandleLine(String line) {
      String[] f = line.split("\\|", -1);
      if (f.length != 7) {
        throw new IllegalStateException("candle line has " + f.length + " fields");
      }
      StringBuilder out = new StringBuilder(f[0]).append('|').append(f[1]);
      for (int i = 2; i <= 5; i++) {
        out.append('|')
            .append(
                new BigDecimal(f[i].trim()).setScale(4, RoundingMode.UNNECESSARY).toPlainString());
      }
      return out.append('|').append(Long.parseLong(f[6].trim())).toString();
    }

    static String digest(List<String> sortedLines) {
      StringBuilder text = new StringBuilder();
      for (String line : sortedLines) {
        text.append(line).append('\n');
      }
      return NseBhavcopyImporter.sha256Hex(text.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** Rows of one archive: the first zip entry, the header checked, fields split on commas. */
    static List<String[]> rowsOf(Path file) throws IOException {
      List<String[]> rows = new ArrayList<>();
      try (ZipInputStream zin = new ZipInputStream(Files.newInputStream(file))) {
        ZipEntry entry = zin.getNextEntry();
        if (entry == null) {
          throw new IllegalStateException("archive has no entry: " + file.getFileName());
        }
        BufferedReader reader =
            new BufferedReader(new InputStreamReader(zin, StandardCharsets.UTF_8));
        String header = reader.readLine();
        if (header == null || !header.startsWith("SYMBOL,SERIES,")) {
          throw new IllegalStateException("unexpected header: " + file.getFileName());
        }
        String line;
        while ((line = reader.readLine()) != null) {
          if (line.isBlank()) {
            continue;
          }
          String[] f = line.split(",", -1);
          if (f.length < 13) {
            throw new IllegalStateException("short row in " + file.getFileName());
          }
          rows.add(f);
        }
      }
      return rows;
    }

    /** The manifest's file names, read from the same classpath resource the loader pins. */
    static List<String> manifestNames() throws IOException {
      List<String> names = new ArrayList<>();
      try (var in =
          HistoricalIdentityLoader.class.getResourceAsStream(
              HistoricalIdentityLoader.ARCHIVE_MANIFEST_RESOURCE)) {
        if (in == null) {
          throw new IOException("archive manifest is missing");
        }
        for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
          names.add(line.split("\t", -1)[0]);
        }
      }
      return names;
    }
  }
}
