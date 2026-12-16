package com.auratrade.marketdata;

import com.auratrade.marketdata.NseBhavcopyParser.NseBhavcopyException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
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
 * <p>Fail closed, in this order, before any write:
 *
 * <ol>
 *   <li>the ISIN file matches its pinned SHA-256 and parses to exactly the expected number of
 *       ISINs, each format- and check-digit-valid, none repeated, each with the quarantine reason;
 *   <li>the archive folder holds exactly the expected number of bhavcopy files, each named for a
 *       2014 to 2019 trading date, no two for one date, each registered in {@code
 *       nse_bhavcopy_expected_hash} under the same SHA-256;
 *   <li>the live instrument rows under those ISINs number exactly the pinned count, so a master
 *       that changed since the design refuses the run.
 * </ol>
 *
 * <p>Writes run in one transaction under an advisory lock. After inserting, the transaction checks
 * the counts again and rolls back if they differ. A second run inserts nothing (idempotent).
 *
 * <p>Nothing here calls a provider or the network. The caller decides whether the command runs at
 * all (see {@code auratrade.marketdata.historical-identity.enabled}, default off).
 */
@Component
public class HistoricalIdentityLoader {

  /** SHA-256 of the pinned quarantine list ({@code quarantine-unresolved-isin-2026-12-15.txt}). */
  public static final String QUARANTINE_SHA256 =
      "30640a0ec318e586520c778bbd6078074c29acb4657576b7cbdf2f838b73e863";

  /** The one reason the quarantine list may carry. */
  static final String QUARANTINE_REASON = "NO_NSE_EQ_INSTRUMENT_ROW";

  /** Pinned expectations from the design (revision 3, measured 2026-12-15). */
  public static final Expectation PINNED = new Expectation(942, 1478, 106, 836);

  private static final Pattern ARCHIVE_NAME =
      Pattern.compile("cm(\\d{2}[A-Za-z]{3}\\d{4})bhav\\.csv\\.zip");
  private static final DateTimeFormatter ARCHIVE_DATE =
      new DateTimeFormatterBuilder()
          .parseCaseInsensitive()
          .appendPattern("ddMMMyyyy")
          .toFormatter(Locale.ENGLISH);

  /**
   * Expected counts: ISINs in the list, archive files, live rows among those ISINs, and new
   * historical rows. {@code isins} must equal {@code liveRows + newHistorical}.
   */
  public record Expectation(int isins, int archives, int liveRows, int newHistorical) {

    public Expectation {
      if (isins != liveRows + newHistorical || isins < 1 || archives < 1 || liveRows < 0) {
        throw new IllegalArgumentException("expectation counts do not add up");
      }
    }
  }

  /** Result of the archive check. */
  public record ArchiveCheck(int files, LocalDate first, LocalDate last) {}

  /**
   * Result of a provisioning run. {@code newHistorical} is how many rows this run inserted (or
   * would insert, on a dry run); {@code alreadyHistorical} were there from an earlier run.
   */
  public record Report(
      boolean dryRun,
      int isins,
      int liveRows,
      int alreadyHistorical,
      int newHistorical,
      int historicalAfter) {}

  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;

  public HistoricalIdentityLoader(JdbcClient jdbc, PlatformTransactionManager transactions) {
    this.jdbc = jdbc;
    this.transactions = new TransactionTemplate(transactions);
  }

  /**
   * Checks the archive folder. Every bhavcopy file must be named for a 2014 to 2019 trading date,
   * be unique by date, and be registered with the same SHA-256. Refuses otherwise.
   */
  public ArchiveCheck verifyArchives(Path root, int expectedFiles) {
    List<Path> files;
    try (Stream<Path> listing = Files.list(root)) {
      files = listing.filter(Files::isRegularFile).sorted().toList();
    } catch (IOException e) {
      throw new NseBhavcopyException("archive folder cannot be listed");
    }
    if (files.size() != expectedFiles) {
      throw new NseBhavcopyException(
          "archive folder holds " + files.size() + " files, expected " + expectedFiles);
    }
    Set<LocalDate> dates = new HashSet<>();
    LocalDate first = null;
    LocalDate last = null;
    for (Path file : files) {
      String name = file.getFileName().toString();
      Matcher m = ARCHIVE_NAME.matcher(name);
      if (!m.matches()) {
        throw new NseBhavcopyException("archive file name is not a bhavcopy name: " + name);
      }
      LocalDate date;
      try {
        date = LocalDate.parse(m.group(1), ARCHIVE_DATE);
      } catch (RuntimeException e) {
        throw new NseBhavcopyException("archive file name has no valid date: " + name);
      }
      if (date.isBefore(NseBhavcopyImporter.WINDOW_START)
          || date.isAfter(NseBhavcopyImporter.WINDOW_END)) {
        throw new NseBhavcopyException("archive date is outside the 2014-2019 window: " + name);
      }
      if (!dates.add(date)) {
        throw new NseBhavcopyException("two archive files for one trading date: " + date);
      }
      String sha = NseBhavcopyImporter.sha256Hex(read(file));
      List<String> registered =
          jdbc.sql("select file_sha256 from nse_bhavcopy_expected_hash where trading_date = :d")
              .param("d", date)
              .query(String.class)
              .list();
      if (registered.isEmpty()) {
        throw new NseBhavcopyException("archive is not registered for its date: " + date);
      }
      if (!registered.get(0).equalsIgnoreCase(sha)) {
        throw new NseBhavcopyException("archive SHA-256 differs from its registered hash: " + date);
      }
      if (first == null || date.isBefore(first)) {
        first = date;
      }
      if (last == null || date.isAfter(last)) {
        last = date;
      }
    }
    return new ArchiveCheck(files.size(), first, last);
  }

  /**
   * Provisions the historical identities. {@code write} false is a dry run: it runs every check and
   * reports what a write would do, and changes nothing.
   */
  public Report provision(Path isinFile, String expectedSha256, Expectation expect, boolean write) {
    Set<String> isins = readQuarantine(isinFile, expectedSha256, expect);
    return transactions.execute(status -> {
      jdbc.sql(
              "select count(*) from (select pg_advisory_xact_lock(hashtextextended('historical-identity-provision', 0))) l")
          .query(Long.class)
          .single();
      Set<String> live = new TreeSet<>();
      Set<String> historical = new TreeSet<>();
      Set<String> missing = new TreeSet<>();
      for (String isin : isins) {
        List<String> scopes =
            jdbc.sql(
                    "select identity_scope from instrument where exchange = 'NSE' and isin = :isin")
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
      if (!write) {
        return new Report(
            true,
            isins.size(),
            live.size(),
            historical.size(),
            missing.size(),
            historical.size() + missing.size());
      }
      for (String isin : missing) {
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
      return new Report(
          false, isins.size(), live.size(), historical.size(), missing.size(), historicalAfter);
    });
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
