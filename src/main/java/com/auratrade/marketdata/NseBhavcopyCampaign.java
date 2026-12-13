package com.auratrade.marketdata;

import com.auratrade.marketdata.NseBhavcopyImporter.Source;
import com.auratrade.marketdata.NseBhavcopyParser.NseBhavcopyException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Date-wise NSE bhavcopy campaign over a local folder (OM-27 item 2). It never touches the network.
 *
 * <p>{@link #seed} creates one status row per trading session in the window, from the calendar
 * (fails closed for uncovered years). {@link #run} takes a bounded batch of due dates, least
 * recently touched first, and for each runs the existing importer inside one transaction together
 * with the status update, so a failed date leaves no partial bars.
 *
 * <p>A date is bound to the ISIN allowlist it was imported for. A larger allowlist makes an
 * imported date due again; the importer adds the new selections from the same file. A file is
 * checked against a hash registered beforehand ({@link #registerExpectedHash}) when one exists;
 * otherwise the row is marked UNVERIFIED, because the hash is then only the file's own fingerprint.
 *
 * <p>The per-date advisory lock is shared with the direct importer. Due status is rechecked under
 * the lock, and a failure is recorded under the lock without downgrading a date already imported.
 */
@Component
public class NseBhavcopyCampaign {

  /** Most dates one run may touch, so one call has a bounded cost. */
  public static final int MAX_BATCH = 100;

  /** Failures after which a date stops being retried automatically. */
  public static final int MAX_ATTEMPTS = 3;

  private static final DateTimeFormatter FILE_DATE =
      DateTimeFormatter.ofPattern("ddMMMuuuu", Locale.ENGLISH);

  /**
   * Result of one run. {@code skipped} counts dates that were no longer due when their lock was
   * taken, so a concurrent run had already handled them.
   */
  public record RunReport(
      int selected, int imported, int missing, int failed, int busy, int skipped) {}

  enum Outcome {
    IMPORTED,
    MISSING,
    FAILED,
    BUSY,
    SKIPPED
  }

  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final TradingCalendar calendar;
  private final NseBhavcopyImporter importer;
  private final Clock clock;

  public NseBhavcopyCampaign(
      JdbcClient jdbc,
      PlatformTransactionManager transactions,
      TradingCalendar calendar,
      NseBhavcopyImporter importer,
      Clock clock) {
    this.jdbc = jdbc;
    this.transactions = new TransactionTemplate(transactions);
    this.calendar = calendar;
    this.importer = importer;
    this.clock = clock;
  }

  /**
   * Expected local file name for a session, as the NSE archive names it, e.g.
   * cm22MAR2014bhav.csv.zip.
   */
  static String fileName(LocalDate date) {
    return "cm" + date.format(FILE_DATE).toUpperCase(Locale.ROOT) + "bhav.csv.zip";
  }

  /** Canonical SHA-256 of an ISIN allowlist; the same set always gives the same value. */
  static String scopeHash(Set<String> isins) {
    String canonical = isins.stream().sorted().collect(Collectors.joining("\n"));
    return NseBhavcopyImporter.sha256Hex(canonical.getBytes(StandardCharsets.UTF_8))
        .toLowerCase(Locale.ROOT);
  }

  /**
   * Adds a PENDING row for every trading session in the range that has none yet. Returns rows
   * added.
   */
  public int seed(LocalDate from, LocalDate toInclusive) {
    requireWindow(from, toInclusive);
    List<LocalDate> sessions = calendar.tradingDaysBetween(from, toInclusive);
    Integer added =
        transactions.execute(status -> {
          int count = 0;
          Timestamp now = Timestamp.from(clock.instant());
          for (LocalDate day : sessions) {
            count +=
                jdbc.sql(
                        """
                        insert into nse_bhavcopy_campaign_day
                          (trading_date, status, failed_attempts, touch_seq, updated_at)
                        values (:day, 'PENDING', 0, 0, :now)
                        on conflict (trading_date) do nothing
                        """)
                    .param("day", day)
                    .param("now", now)
                    .update();
          }
          return count;
        });
    return added == null ? 0 : added;
  }

  /**
   * Registers the expected SHA-256 of one session's file, from an independent source. Registering
   * the same value again changes nothing (returns false); a different value is refused.
   */
  public boolean registerExpectedHash(LocalDate date, String sha256, String sourceRef) {
    requireWindow(date, date);
    if (sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
      throw new IllegalArgumentException("sha256 must be 64 lowercase hex characters");
    }
    if (sourceRef == null || sourceRef.isBlank() || sourceRef.length() > 300) {
      throw new IllegalArgumentException("sourceRef must be 1 to 300 characters");
    }
    Boolean inserted =
        transactions.execute(status -> {
          int rows =
              jdbc.sql(
                      """
                      insert into nse_bhavcopy_expected_hash
                        (trading_date, file_sha256, source_ref, registered_at)
                      values (:day, :sha, :ref, :now)
                      on conflict (trading_date) do nothing
                      """)
                  .param("day", date)
                  .param("sha", sha256)
                  .param("ref", sourceRef)
                  .param("now", Timestamp.from(clock.instant()))
                  .update();
          if (rows == 1) {
            return true;
          }
          String existing = expectedHash(date).orElseThrow();
          if (!existing.equals(sha256)) {
            throw new IllegalArgumentException(
                "a different expected hash is already registered for " + date);
          }
          return false;
        });
    return Boolean.TRUE.equals(inserted);
  }

  /**
   * Number of sessions per status, read-only. {@code exhausted} counts FAILED dates that have
   * reached {@link #MAX_ATTEMPTS} and are no longer retried automatically.
   */
  public record StatusSummary(
      long pending, long imported, long missing, long failed, long exhausted) {}

  public StatusSummary summary() {
    return jdbc.sql(
            """
            select
              count(*) filter (where status = 'PENDING') as pending,
              count(*) filter (where status = 'IMPORTED') as imported,
              count(*) filter (where status = 'MISSING') as missing,
              count(*) filter (where status = 'FAILED') as failed,
              count(*) filter (where status = 'FAILED' and failed_attempts >= :max) as exhausted
            from nse_bhavcopy_campaign_day
            """)
        .param("max", MAX_ATTEMPTS)
        .query((rs, row) ->
            new StatusSummary(
                rs.getLong("pending"),
                rs.getLong("imported"),
                rs.getLong("missing"),
                rs.getLong("failed"),
                rs.getLong("exhausted")))
        .single();
  }

  /** Processes at most {@code maxDates} due dates from the folder, least recently touched first. */
  public RunReport run(Path root, Set<String> isins, int maxDates) {
    if (maxDates < 1 || maxDates > MAX_BATCH) {
      throw new IllegalArgumentException("maxDates must be between 1 and " + MAX_BATCH);
    }
    if (root == null || !Files.isDirectory(root)) {
      throw new IllegalArgumentException("import root is not a directory");
    }
    if (isins == null || isins.isEmpty()) {
      throw new IllegalArgumentException("an explicit ISIN allowlist is required");
    }
    String scope = scopeHash(isins);
    List<LocalDate> due =
        jdbc.sql(
                """
                select trading_date from nse_bhavcopy_campaign_day
                where status in ('PENDING', 'MISSING')
                   or (status = 'FAILED' and failed_attempts < :max)
                   or (status = 'IMPORTED' and isin_scope_sha256 <> :scope)
                order by touch_seq, trading_date
                limit :limit
                """)
            .param("max", MAX_ATTEMPTS)
            .param("scope", scope)
            .param("limit", maxDates)
            .query(LocalDate.class)
            .list();
    int imported = 0;
    int missing = 0;
    int failed = 0;
    int busy = 0;
    int skipped = 0;
    for (LocalDate day : due) {
      switch (attempt(root, day, isins, scope)) {
        case IMPORTED -> imported++;
        case MISSING -> missing++;
        case FAILED -> failed++;
        case BUSY -> busy++;
        case SKIPPED -> skipped++;
      }
    }
    return new RunReport(due.size(), imported, missing, failed, busy, skipped);
  }

  private Outcome attempt(Path root, LocalDate day, Set<String> isins, String scope) {
    try {
      Outcome result =
          transactions.execute(status -> {
            if (!lock(day)) {
              return Outcome.BUSY;
            }
            if (!stillDue(day, scope)) {
              return Outcome.SKIPPED;
            }
            Path file = root.resolve(fileName(day)).normalize();
            if (!regularFileNoLink(file)) {
              markNotFound(day);
              return Outcome.MISSING;
            }
            byte[] bytes = readBounded(file);
            String actual = NseBhavcopyImporter.sha256Hex(bytes).toLowerCase(Locale.ROOT);
            Optional<String> expected = expectedHash(day);
            // A registered hash makes the importer refuse any other file. Without one the file is
            // only fingerprinted, and the row says UNVERIFIED.
            importer.importFiles(List.of(new Source(file, day, expected.orElse(actual))), isins);
            markImported(day, actual, expected.isPresent() ? "VERIFIED" : "UNVERIFIED", scope);
            return Outcome.IMPORTED;
          });
      return result == null ? Outcome.FAILED : result;
    } catch (RuntimeException e) {
      // The transaction above rolled back, so no bars or archive rows from this date survive.
      recordFailure(day, e);
      return Outcome.FAILED;
    }
  }

  /** Rechecks, under the lock, that the date is still due for this allowlist. */
  private boolean stillDue(LocalDate day, String scope) {
    Long due =
        jdbc.sql(
                """
                select count(*) from nse_bhavcopy_campaign_day
                where trading_date = :day and (
                      status in ('PENDING', 'MISSING')
                   or (status = 'FAILED' and failed_attempts < :max)
                   or (status = 'IMPORTED' and isin_scope_sha256 <> :scope))
                """)
            .param("day", day)
            .param("max", MAX_ATTEMPTS)
            .param("scope", scope)
            .query(Long.class)
            .single();
    return due > 0;
  }

  private Optional<String> expectedHash(LocalDate day) {
    return jdbc.sql("select file_sha256 from nse_bhavcopy_expected_hash where trading_date = :day")
        .param("day", day)
        .query(String.class)
        .optional();
  }

  private boolean lock(LocalDate day) {
    Boolean acquired =
        jdbc.sql("select pg_try_advisory_xact_lock(hashtextextended(:key, 0))")
            .param("key", NseBhavcopyImporter.dateLockKey(day))
            .query(Boolean.class)
            .single();
    return Boolean.TRUE.equals(acquired);
  }

  private void markImported(LocalDate day, String sha, String verification, String scope) {
    jdbc.sql(
            """
            update nse_bhavcopy_campaign_day
               set status = 'IMPORTED', file_sha256 = :sha, hash_verification = :verification,
                   isin_scope_sha256 = :scope, last_error = null,
                   touch_seq = nextval('nse_bhavcopy_campaign_touch_seq'), updated_at = :now
             where trading_date = :day
            """)
        .param("sha", sha)
        .param("verification", verification)
        .param("scope", scope)
        .param("now", Timestamp.from(clock.instant()))
        .param("day", day)
        .update();
  }

  /** A missing file leaves an IMPORTED date imported; only its scope-expansion is retried. */
  private void markNotFound(LocalDate day) {
    jdbc.sql(
            """
            update nse_bhavcopy_campaign_day
               set status = case when status = 'IMPORTED' then status else 'MISSING' end,
                   last_error = case when status = 'IMPORTED'
                                     then 'file missing for the expanded ISIN scope' end,
                   touch_seq = nextval('nse_bhavcopy_campaign_touch_seq'), updated_at = :now
             where trading_date = :day
            """)
        .param("now", Timestamp.from(clock.instant()))
        .param("day", day)
        .update();
  }

  /**
   * Records a failure under the same lock. If another run holds the date, that run records its own
   * outcome. An IMPORTED date keeps its status; only the error and its retry position change.
   */
  private void recordFailure(LocalDate day, RuntimeException e) {
    String error = truncate(e.getClass().getSimpleName() + ": " + e.getMessage(), 300);
    transactions.executeWithoutResult(status -> {
      if (!lock(day)) {
        return;
      }
      jdbc.sql(
              """
              update nse_bhavcopy_campaign_day
                 set status = case when status = 'IMPORTED' then status else 'FAILED' end,
                     failed_attempts = case when status = 'IMPORTED' then failed_attempts
                                            else failed_attempts + 1 end,
                     last_error = :error,
                     touch_seq = nextval('nse_bhavcopy_campaign_touch_seq'),
                     updated_at = :now
               where trading_date = :day
              """)
          .param("error", error)
          .param("now", Timestamp.from(clock.instant()))
          .param("day", day)
          .update();
    });
  }

  private static byte[] readBounded(Path file) {
    try {
      if (Files.size(file) > NseBhavcopyParser.MAX_BYTES) {
        throw new NseBhavcopyException("archive exceeds the size limit");
      }
      return Files.readAllBytes(file);
    } catch (IOException e) {
      throw new NseBhavcopyException("archive could not be read");
    }
  }

  private static boolean regularFileNoLink(Path file) {
    return Files.isRegularFile(file) && !Files.isSymbolicLink(file);
  }

  private static void requireWindow(LocalDate from, LocalDate toInclusive) {
    if (from.isAfter(toInclusive)
        || from.isBefore(NseBhavcopyImporter.WINDOW_START)
        || toInclusive.isAfter(NseBhavcopyImporter.WINDOW_END)) {
      throw new IllegalArgumentException(
          "range must be ordered and inside "
              + NseBhavcopyImporter.WINDOW_START
              + ".."
              + NseBhavcopyImporter.WINDOW_END);
    }
  }

  private static String truncate(String text, int max) {
    return text.length() <= max ? text : text.substring(0, max);
  }
}
