package com.auratrade.marketdata;

import com.auratrade.marketdata.NseBhavcopyParser.NseBhavcopyException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Provisions the OM-27 historical identities (design PR #240, Option A; Jira execution order
 * comment 10955, step 1). It reads the pinned quarantine list of ISINs that the 2014 to 2019
 * bhavcopy import could not resolve, and inserts one {@code HISTORICAL_ONLY} instrument row for
 * each ISIN that has no NSE instrument row yet. It never changes a live row, merges identities by
 * symbol, infers continuity, or writes a provider key.
 *
 * <p>There is one write entry point, {@link #provision}. It runs the same checks for a dry run and
 * a write, and every check runs before any row is written:
 *
 * <ol>
 *   <li>the archive folder holds exactly the files of the pinned manifest ({@code
 *       om27/nse-archive-manifest.tsv}, whose own SHA-256 is pinned here); each file's SHA-256 is
 *       the manifest's, and its registration in {@code nse_bhavcopy_expected_hash} agrees (see
 *       {@link #verifyArchives});
 *   <li>the quarantine ISIN file matches its pinned SHA-256 and parses to exactly the expected
 *       number of ISINs, each format- and check-digit-valid, none repeated, each with the
 *       quarantine reason;
 *   <li>the live instrument rows under those ISINs number exactly the pinned count, and their
 *       (ISIN, id, series) mapping has the pinned digest, so a master that changed since the design
 *       refuses the run.
 * </ol>
 *
 * <p>Writes run in one transaction under an advisory lock. After inserting, the transaction checks
 * the counts and the reused-row digest again and rolls back if either differs. A second run inserts
 * nothing (idempotent).
 *
 * <p>Nothing here calls a provider or the network. The caller decides whether the command runs at
 * all (see {@code auratrade.marketdata.historical-identity.enabled}, default off). The quarantine
 * profile JSON is an operator record of the measurement; this code does not read it.
 */
@Component
public class HistoricalIdentityLoader {

  /** SHA-256 of the pinned quarantine list ({@code quarantine-unresolved-isin-2026-12-15.txt}). */
  static final String QUARANTINE_SHA256 =
      "30640a0ec318e586520c778bbd6078074c29acb4657576b7cbdf2f838b73e863";

  /** The one reason the quarantine list may carry. */
  static final String QUARANTINE_REASON = "NO_NSE_EQ_INSTRUMENT_ROW";

  /** Pinned expectations from the design (revision 3, measured 2026-12-15). */
  static final Expectation PINNED = new Expectation(942, 1478, 106, 836);

  /**
   * Classpath location of the archive manifest: one {@code file name TAB SHA-256} line per file.
   */
  static final String ARCHIVE_MANIFEST_RESOURCE = "/om27/nse-archive-manifest.tsv";

  /** SHA-256 of the manifest file itself. Changing the manifest changes this pin, on purpose. */
  static final String ARCHIVE_MANIFEST_SHA256 =
      "9af667e11de09d4b6142cde10108d61250a4c7d84cc600b1976a5bae10e0a2dd";

  /**
   * SHA-256 of the sorted lines {@code isin|instrument_id|series} for the live rows the quarantine
   * list reuses (the 106 G1 rows). Checks that the reused mapping, not only its count, is the one
   * the design measured.
   */
  static final String LIVE_REUSE_SHA256 =
      "591d6b596b6bdb665963497f4436290c9799a8fd6869e02ba7905b2cfb3645d5";

  private static final Set<String> REUSABLE_SERIES = Set.of("BE", "BZ");

  /** Files per importer call: keeps memory bounded and each call's transaction small. */
  static final int IMPORT_BATCH = 100;

  private static final Pattern ARCHIVE_NAME =
      Pattern.compile("cm(\\d{2}[A-Za-z]{3}\\d{4})bhav\\.csv\\.zip");
  private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-f]{64}");
  private static final DateTimeFormatter ARCHIVE_DATE =
      new DateTimeFormatterBuilder()
          .parseCaseInsensitive()
          .appendPattern("ddMMMuuuu")
          .toFormatter(Locale.ENGLISH)
          .withResolverStyle(ResolverStyle.STRICT);

  /**
   * Expected counts: ISINs in the list, archive files, live rows among those ISINs, and new
   * historical rows. {@code isins} must equal {@code liveRows + newHistorical}.
   */
  record Expectation(int isins, int archives, int liveRows, int newHistorical) {

    Expectation {
      if (isins != liveRows + newHistorical || isins < 1 || archives < 1 || liveRows < 0) {
        throw new IllegalArgumentException("expectation counts do not add up");
      }
    }
  }

  /**
   * The pins every check is made against. {@link #PRODUCTION} is what the bean uses. Tests inject
   * their own pins over temporary files; nothing else changes.
   *
   * @param archives file name to SHA-256 for every bhavcopy file the run may use
   * @param quarantineSha256 pinned SHA-256 of the quarantine ISIN file
   * @param expect the expected counts
   * @param liveReuseSha256 pinned digest of the reused (ISIN, id, series) lines
   */
  record Pins(
      Map<String, String> archives,
      String quarantineSha256,
      Expectation expect,
      String liveReuseSha256) {

    static final Pins PRODUCTION =
        new Pins(loadProductionManifest(), QUARANTINE_SHA256, PINNED, LIVE_REUSE_SHA256);
  }

  /** Result of the archive check: the files verified and their first and last trading dates. */
  public record ArchiveCheck(int files, LocalDate first, LocalDate last) {}

  /**
   * Result of a provisioning run. {@code newHistorical} is how many rows this run inserted (or
   * would insert, on a dry run); {@code alreadyHistorical} were there from an earlier run.
   */
  public record Report(
      boolean dryRun,
      ArchiveCheck archives,
      int isins,
      int liveRows,
      int alreadyHistorical,
      int newHistorical,
      int historicalAfter) {}

  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final Pins pins;

  @Autowired
  public HistoricalIdentityLoader(JdbcClient jdbc, PlatformTransactionManager transactions) {
    this(jdbc, transactions, Pins.PRODUCTION);
  }

  HistoricalIdentityLoader(JdbcClient jdbc, PlatformTransactionManager transactions, Pins pins) {
    this.jdbc = jdbc;
    this.transactions = new TransactionTemplate(transactions);
    this.pins = pins;
  }

  /**
   * Checks the archive folder against the pinned manifest. The folder must hold exactly the
   * manifest's files, no more and no fewer. Each file's SHA-256 must equal its manifest entry, and
   * its registration in {@code nse_bhavcopy_expected_hash} must be present, unique and equal. The
   * registration is a second, database-side witness; the manifest is the authority.
   */
  public ArchiveCheck verifyArchives(Path root) {
    Map<String, String> manifest = pins.archives();
    if (manifest.size() != pins.expect().archives()) {
      throw new NseBhavcopyException(
          "archive manifest holds "
              + manifest.size()
              + " files, expected "
              + pins.expect().archives());
    }
    Map<String, Path> onDisk = listArchives(root);
    if (!onDisk.keySet().equals(manifest.keySet())) {
      throw new NseBhavcopyException(
          "archive folder does not hold the manifest's files: "
              + onDisk.size()
              + " on disk, "
              + manifest.size()
              + " in the manifest");
    }
    LocalDate first = null;
    LocalDate last = null;
    for (Map.Entry<String, String> entry : manifest.entrySet()) {
      String name = entry.getKey();
      LocalDate date = archiveDate(name);
      String sha = NseBhavcopyImporter.sha256Hex(read(onDisk.get(name)));
      if (!sha.equals(entry.getValue())) {
        throw new NseBhavcopyException("archive SHA-256 differs from the manifest: " + date);
      }
      List<String> registered =
          jdbc.sql("select file_sha256 from nse_bhavcopy_expected_hash where trading_date = :d")
              .param("d", date)
              .query(String.class)
              .list();
      if (registered.size() != 1) {
        throw new NseBhavcopyException(
            "archive is not registered exactly once for its date: " + date);
      }
      if (!registered.get(0).equals(sha)) {
        throw new NseBhavcopyException("archive SHA-256 differs from its registered hash: " + date);
      }
      if (first == null || date.isBefore(first)) {
        first = date;
      }
      if (last == null || date.isAfter(last)) {
        last = date;
      }
    }
    return new ArchiveCheck(onDisk.size(), first, last);
  }

  /**
   * Provisions the historical identities. {@code write} false is a dry run: it runs every check and
   * reports what a write would do, and changes nothing. This is the only write entry point.
   */
  public Report provision(Path archiveRoot, Path isinFile, boolean write) {
    ArchiveCheck archives = verifyArchives(archiveRoot);
    Expectation expect = pins.expect();
    Set<String> isins = readQuarantine(isinFile, pins.quarantineSha256(), expect);
    return transactions.execute(status -> {
      jdbc.sql(
              "select count(*) from (select pg_advisory_xact_lock(hashtextextended('historical-identity-provision', 0))) l")
          .query(Long.class)
          .single();
      Preflight pre = preflight(isins, expect);
      if (!write) {
        return new Report(
            true,
            archives,
            isins.size(),
            pre.live().size(),
            pre.historical().size(),
            pre.missing().size(),
            pre.historical().size() + pre.missing().size());
      }
      for (String isin : pre.missing()) {
        jdbc.sql(
                """
                insert into instrument (exchange, isin, identity_scope)
                values ('NSE', :isin, 'HISTORICAL_ONLY')
                """)
            .param("isin", isin)
            .update();
      }
      int historicalAfter = countScope(isins, "HISTORICAL_ONLY");
      int liveAfter = countScope(isins, "LIVE_MASTER");
      if (historicalAfter != expect.newHistorical() || liveAfter != expect.liveRows()) {
        throw new NseBhavcopyException(
            "after provisioning the historical rows are "
                + historicalAfter
                + " and the live rows "
                + liveAfter
                + ", expected "
                + expect.newHistorical()
                + " and "
                + expect.liveRows()
                + "; rolled back");
      }
      checkReusedMapping(isins, expect);
      return new Report(
          false,
          archives,
          isins.size(),
          pre.live().size(),
          pre.historical().size(),
          pre.missing().size(),
          historicalAfter);
    });
  }

  /** Which quarantined ISINs are live, provisioned historical, or not yet in the master. */
  private record Preflight(Set<String> live, Set<String> historical, Set<String> missing) {}

  /**
   * The read-only checks shared by provisioning and import: each quarantined ISIN is live,
   * historical or missing; the live and historical counts match the design; the reused rows match
   * the pinned mapping. Throws on any mismatch. Run inside a transaction.
   */
  private Preflight preflight(Set<String> isins, Expectation expect) {
    Set<String> live = new TreeSet<>();
    Set<String> historical = new TreeSet<>();
    Set<String> missing = new TreeSet<>();
    for (String isin : isins) {
      List<String> scopes =
          jdbc.sql("select identity_scope from instrument where exchange = 'NSE' and isin = :isin")
              .param("isin", isin)
              .query(String.class)
              .list();
      if (scopes.isEmpty()) {
        missing.add(isin);
      } else if (scopes.get(0).equals("HISTORICAL_ONLY")) {
        historical.add(isin);
      } else {
        live.add(isin);
      }
    }
    if (live.size() != expect.liveRows()) {
      throw new NseBhavcopyException(
          "live rows under the quarantined ISINs are "
              + live.size()
              + ", expected "
              + expect.liveRows()
              + "; the master has changed since the design, refused");
    }
    if (historical.size() + missing.size() != expect.newHistorical()) {
      throw new NseBhavcopyException(
          "ISINs without a live row are "
              + (historical.size() + missing.size())
              + ", expected "
              + expect.newHistorical()
              + "; refused");
    }
    checkReusedMapping(isins, expect);
    return new Preflight(live, historical, missing);
  }

  /**
   * Imports the verified archives for the quarantined ISINs: the only import path for this
   * migration. It verifies the manifest and the registrations, then the master: every historical
   * identity must already be provisioned and the reused rows must match the pinned mapping. Only
   * then does it give the importer each file's hash from the manifest, and refuse any result whose
   * hash differs. Files go oldest first, in batches. The importer keeps its own per-file rules
   * (EQ-only selection, OHLC, duplicates).
   */
  public List<NseBhavcopyImporter.FileResult> importArchives(
      Path archiveRoot, Path isinFile, NseBhavcopyImporter importer) {
    verifyArchives(archiveRoot);
    Expectation expect = pins.expect();
    Set<String> isins = readQuarantine(isinFile, pins.quarantineSha256(), expect);
    Preflight pre = transactions.execute(status -> preflight(isins, expect));
    if (!pre.missing().isEmpty() || pre.historical().size() != expect.newHistorical()) {
      throw new NseBhavcopyException(
          "historical identities are not all provisioned: "
              + pre.missing().size()
              + " missing, expected 0; provision first, import refused");
    }
    TreeMap<LocalDate, NseBhavcopyImporter.Source> byDate = new TreeMap<>();
    Map<String, String> shaByName = new HashMap<>();
    for (Map.Entry<String, String> entry : pins.archives().entrySet()) {
      LocalDate date = archiveDate(entry.getKey());
      byDate.put(
          date,
          new NseBhavcopyImporter.Source(
              archiveRoot.resolve(entry.getKey()), date, entry.getValue()));
      shaByName.put(entry.getKey(), entry.getValue());
    }
    List<NseBhavcopyImporter.Source> sources = new ArrayList<>(byDate.values());
    List<NseBhavcopyImporter.FileResult> results = new ArrayList<>();
    for (int from = 0; from < sources.size(); from += IMPORT_BATCH) {
      List<NseBhavcopyImporter.Source> batch =
          sources.subList(from, Math.min(from + IMPORT_BATCH, sources.size()));
      for (NseBhavcopyImporter.FileResult result : importer.importFiles(batch, isins)) {
        String expected = shaByName.get(result.fileName());
        if (expected == null || !expected.equalsIgnoreCase(result.sha256())) {
          throw new NseBhavcopyException(
              "imported file is not the manifest's file: " + result.fileName());
        }
        results.add(result);
      }
    }
    if (results.size() != pins.archives().size()) {
      throw new NseBhavcopyException(
          "imported " + results.size() + " files, expected " + pins.archives().size());
    }
    return results;
  }

  /**
   * Checks the reused live rows: each is an NSE LIVE_MASTER row in series BE or BZ, and the sorted
   * (ISIN, id, series) lines hash to the pinned digest.
   */
  private void checkReusedMapping(Set<String> isins, Expectation expect) {
    List<String> lines = new ArrayList<>();
    for (String isin : isins) {
      List<Map<String, Object>> rows =
          jdbc.sql(
                  """
                  select id, series from instrument
                   where exchange = 'NSE' and isin = :isin and identity_scope = 'LIVE_MASTER'
                  """)
              .param("isin", isin)
              .query()
              .listOfRows();
      for (Map<String, Object> row : rows) {
        String series = String.valueOf(row.get("series"));
        if (!REUSABLE_SERIES.contains(series)) {
          throw new NseBhavcopyException("a reused live row is not in series BE or BZ");
        }
        lines.add(isin + "|" + row.get("id") + "|" + series);
      }
    }
    if (lines.size() != expect.liveRows()) {
      throw new NseBhavcopyException("reused live rows number " + lines.size() + "; refused");
    }
    lines.sort(null);
    StringBuilder text = new StringBuilder();
    for (String line : lines) {
      text.append(line).append('\n');
    }
    String digest = NseBhavcopyImporter.sha256Hex(text.toString().getBytes(StandardCharsets.UTF_8));
    if (!digest.equals(pins.liveReuseSha256())) {
      throw new NseBhavcopyException(
          "reused live rows do not match the pinned (ISIN, id, series) mapping; refused");
    }
  }

  /**
   * Reads and checks the quarantine file: pinned hash, header, format, reason, count, no repeats.
   */
  static Set<String> readQuarantine(Path file, String expectedSha256, Expectation expect) {
    byte[] bytes = read(file);
    if (!NseBhavcopyImporter.sha256Hex(bytes).equalsIgnoreCase(expectedSha256)) {
      throw new NseBhavcopyException("quarantine list does not match its pinned SHA-256");
    }
    String[] lines = new String(bytes, StandardCharsets.US_ASCII).split("\\R");
    if (lines.length == 0 || !lines[0].equals("isin\treason")) {
      throw new NseBhavcopyException("quarantine list has an unexpected header");
    }
    Set<String> isins = new TreeSet<>();
    for (int i = 1; i < lines.length; i++) {
      if (lines[i].isEmpty()) {
        continue;
      }
      String[] fields = lines[i].split("\t", -1);
      if (fields.length != 2 || !QUARANTINE_REASON.equals(fields[1])) {
        throw new NseBhavcopyException("quarantine list line " + (i + 1) + " is not valid");
      }
      if (!Isin.isValid(fields[0])) {
        throw new NseBhavcopyException("quarantine list has an invalid ISIN on line " + (i + 1));
      }
      if (!isins.add(fields[0])) {
        throw new NseBhavcopyException("quarantine list repeats an ISIN on line " + (i + 1));
      }
    }
    if (isins.size() != expect.isins()) {
      throw new NseBhavcopyException(
          "quarantine list holds " + isins.size() + " ISINs, expected " + expect.isins());
    }
    return isins;
  }

  /**
   * The production manifest. Refuses unless the manifest file is the pinned one, and every line is
   * a bhavcopy name in the window with a SHA-256, with unique names and dates.
   */
  static Map<String, String> loadProductionManifest() {
    byte[] bytes;
    try (InputStream in =
        HistoricalIdentityLoader.class.getResourceAsStream(ARCHIVE_MANIFEST_RESOURCE)) {
      if (in == null) {
        throw new NseBhavcopyException("archive manifest is missing from the build");
      }
      bytes = in.readAllBytes();
    } catch (IOException e) {
      throw new NseBhavcopyException("archive manifest cannot be read");
    }
    if (!NseBhavcopyImporter.sha256Hex(bytes).equals(ARCHIVE_MANIFEST_SHA256)) {
      throw new NseBhavcopyException("archive manifest does not match its pinned SHA-256");
    }
    return parseManifest(new String(bytes, StandardCharsets.US_ASCII));
  }

  static Map<String, String> parseManifest(String text) {
    Map<String, String> manifest = new LinkedHashMap<>();
    Set<LocalDate> dates = new HashSet<>();
    for (String line : text.split("\\R")) {
      String[] fields = line.split("\t", -1);
      if (fields.length != 2 || !SHA256_HEX.matcher(fields[1]).matches()) {
        throw new NseBhavcopyException("archive manifest has a malformed line");
      }
      LocalDate date = archiveDate(fields[0]);
      if (manifest.put(fields[0], fields[1]) != null || !dates.add(date)) {
        throw new NseBhavcopyException("archive manifest repeats a file or a date");
      }
    }
    return manifest;
  }

  /**
   * The trading date of a bhavcopy file name, strictly parsed and inside the 2014 to 2019 window.
   */
  static LocalDate archiveDate(String name) {
    Matcher m = ARCHIVE_NAME.matcher(name);
    if (!m.matches()) {
      throw new NseBhavcopyException("archive file name is not a bhavcopy name");
    }
    LocalDate date;
    try {
      date = LocalDate.parse(m.group(1), ARCHIVE_DATE);
    } catch (RuntimeException e) {
      throw new NseBhavcopyException("archive file name has no valid date");
    }
    if (date.isBefore(NseBhavcopyImporter.WINDOW_START)
        || date.isAfter(NseBhavcopyImporter.WINDOW_END)) {
      throw new NseBhavcopyException("archive date is outside the 2014-2019 window");
    }
    return date;
  }

  private static Map<String, Path> listArchives(Path root) {
    Map<String, Path> files = new LinkedHashMap<>();
    try (Stream<Path> listing = Files.list(root)) {
      for (Path file : listing.filter(Files::isRegularFile).sorted().toList()) {
        files.put(file.getFileName().toString(), file);
      }
    } catch (IOException e) {
      throw new NseBhavcopyException("archive folder cannot be listed");
    }
    return files;
  }

  private int countScope(Set<String> isins, String scope) {
    int count = 0;
    for (String isin : isins) {
      count +=
          jdbc.sql(
                  """
                  select count(*) from instrument
                  where exchange = 'NSE' and isin = :isin and identity_scope = :scope
                  """)
              .param("isin", isin)
              .param("scope", scope)
              .query(Long.class)
              .single()
              .intValue();
    }
    return count;
  }

  private static byte[] read(Path file) {
    try {
      return Files.readAllBytes(file);
    } catch (IOException e) {
      throw new NseBhavcopyException("file cannot be read: " + file.getFileName());
    }
  }
}
