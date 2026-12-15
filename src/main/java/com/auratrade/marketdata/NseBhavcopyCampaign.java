package com.auratrade.marketdata;

import com.auratrade.marketdata.NseBhavcopyImporter.FileResult;
import com.auratrade.marketdata.NseBhavcopyImporter.Source;
import com.auratrade.marketdata.NseBhavcopyParser.NseBhavcopyException;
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
 * <p>{@link #seed} records the trading sessions in the window, from the calendar (fails closed for
 * uncovered years). {@link #run} takes an ISIN allowlist, its <em>scope</em>, and processes a
 * bounded batch of that scope's due sessions, least recently touched first. Every (session, scope)
 * has its own status and retry count, so a larger allowlist imports only what it adds, a failed
 * expansion is retried at most {@link #MAX_ATTEMPTS} times, and the scope already imported is never
 * reprocessed or downgraded.
 *
 * <p>The campaign does not read the file for its hash. The importer reads it once and checks that
 * read against the hash registered for the date, under the same per-date lock that registration
 * takes. Verification is derived from the archive and the registered hash ({@link
 * #verificationOf}), never stored separately.
 */
@Component
public class NseBhavcopyCampaign {

  /** Most sessions one run may touch, so one call has a bounded cost. */
  public static final int MAX_BATCH = 100;

  /** Failures after which a session stops being retried automatically for its scope. */
  public static final int MAX_ATTEMPTS = 3;

  private static final DateTimeFormatter FILE_DATE =
      DateTimeFormatter.ofPattern("ddMMMuuuu", Locale.ENGLISH);

  /** Result of one run; {@code skipped} counts dates no longer due under their lock. */
  public record RunReport(
      int selected, int imported, int missing, int failed, int busy, int skipped) {}

  /**
   * Counts of (session, scope) rows per status. {@code exhausted} counts FAILED rows that reached
   * {@link #MAX_ATTEMPTS} and are no longer retried until {@link #retryFailed} resets them.
   */
  public record StatusSummary(
      long pending,
      long imported,
      long missing,
      long failed,
      long exhausted,
      long noEqObservations) {}

  /** Whether a session's file is verified against an independent hash. */
  public enum Verification {
    /** No archive for the session yet, and no hash registered. */
    NOT_IMPORTED,
    /** Imported, but no independent hash is registered for it. */
    UNVERIFIED,
    /** A hash is registered and no archive exists yet; the importer will enforce it. */
    REGISTERED_NOT_IMPORTED,
    /** Imported, and the archive hash equals the registered hash. */
    VERIFIED,
    /** Imported, and the archive hash differs from the registered hash. Quarantine for review. */
    MISMATCH
  }

  /**
   * Result of registering a hash. {@code newlyRegistered} is false when the same value was already
   * registered; {@code verification} is the state after registration.
   */
  public record Registration(boolean newlyRegistered, Verification verification) {}

  /** Number of (session, scope) rows reset from FAILED back to PENDING. */
  public record RetryReport(int reset) {}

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

  /** Canonical form of an allowlist: sorted, one ISIN per line. */
  static String canonicalList(Set<String> isins) {
    return isins.stream().sorted().collect(Collectors.joining("\n"));
  }

  /** Scope key of an allowlist; the same set always gives the same value. */
  static String scopeHash(Set<String> isins) {
    return NseBhavcopyImporter.sha256Hex(canonicalList(isins).getBytes(StandardCharsets.UTF_8))
        .toLowerCase(Locale.ROOT);
  }

  /** Records the sessions of the range that are not recorded yet. Returns sessions added. */
  public int seed(LocalDate from, LocalDate toInclusive) {
    requireWindow(from, toInclusive);
    List<LocalDate> sessions = calendar.tradingDaysBetween(from, toInclusive);
    Integer added =
        transactions.execute(status -> {
          int count = 0;
          for (LocalDate day : sessions) {
            count +=
                jdbc.sql(
                        """
                        insert into nse_bhavcopy_campaign_session (trading_date)
                        values (:day)
                        on conflict (trading_date) do nothing
                        """)
                    .param("day", day)
                    .update();
          }
          return count;
        });
    return added == null ? 0 : added;
  }

  /**
   * Registers the expected SHA-256 of one session's file, from an independent source. Taken under
   * the date lock, so an import cannot run between the check and the registration. The same value
   * again changes nothing; a different value is refused, never overwritten.
   */
  public Registration registerExpectedHash(LocalDate date, String sha256, String sourceRef) {
    requireWindow(date, date);
    if (sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
      throw new IllegalArgumentException("sha256 must be 64 lowercase hex characters");
    }
    if (sourceRef == null || sourceRef.isBlank() || sourceRef.length() > 300) {
      throw new IllegalArgumentException("sourceRef must be 1 to 300 characters");
    }
    return transactions.execute(status -> {
      lockBlocking(date);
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
      boolean newly = rows == 1;
      if (!newly) {
        String existing = expectedHash(date).orElseThrow();
        if (!existing.equals(sha256)) {
          throw new IllegalArgumentException(
              "a different expected hash is already registered for " + date);
        }
      }
      return new Registration(newly, verificationOf(date));
    });
  }

  /**
   * Verification of one session, derived from the stored archive and the registered hash. Nothing
   * is cached, so a late registration is reflected at once.
   */
  public Verification verificationOf(LocalDate date) {
    Optional<String> expected = expectedHash(date);
    Optional<String> archive =
        jdbc.sql("select file_sha256 from nse_bhavcopy_archive where trading_date = :day")
            .param("day", date)
            .query(String.class)
            .optional();
    if (expected.isEmpty()) {
      return archive.isEmpty() ? Verification.NOT_IMPORTED : Verification.UNVERIFIED;
    }
    if (archive.isEmpty()) {
      return Verification.REGISTERED_NOT_IMPORTED;
    }
    return expected.get().equals(archive.get()) ? Verification.VERIFIED : Verification.MISMATCH;
  }

  /** Counts of (session, scope) rows per status, read-only. */
  public StatusSummary summary() {
    return jdbc.sql(
            """
            select
              count(*) filter (where status = 'PENDING') as pending,
              count(*) filter (where status = 'IMPORTED') as imported,
              count(*) filter (where status = 'MISSING') as missing,
              count(*) filter (where status = 'FAILED') as failed,
              count(*) filter (where status = 'FAILED' and failed_attempts >= :max) as exhausted,
              (select count(*) from nse_bhavcopy_absence) as no_eq_observations
            from nse_bhavcopy_campaign_day
            """)
        .param("max", MAX_ATTEMPTS)
        .query((rs, row) ->
            new StatusSummary(
                rs.getLong("pending"),
                rs.getLong("imported"),
                rs.getLong("missing"),
                rs.getLong("failed"),
                rs.getLong("exhausted"),
                rs.getLong("no_eq_observations")))
        .single();
  }

  /**
   * Resets the exhausted or failed sessions of one scope so they are retried. The explicit owner
   * action; nothing retries them automatically after the limit.
   */
  public RetryReport retryFailed(Set<String> isins) {
    requireAllowlist(isins);
    int reset =
        jdbc.sql(
                """
                update nse_bhavcopy_campaign_day
                   set status = 'PENDING', failed_attempts = 0, last_error = null,
                       touch_seq = nextval('nse_bhavcopy_campaign_touch_seq'), updated_at = :now
                 where scope_sha256 = :scope and status = 'FAILED'
                """)
            .param("scope", scopeHash(isins))
            .param("now", Timestamp.from(clock.instant()))
            .update();
    return new RetryReport(reset);
  }

  /** Processes at most {@code maxDates} due sessions of this allowlist's scope. */
  public RunReport run(Path root, Set<String> isins, int maxDates) {
    if (maxDates < 1 || maxDates > MAX_BATCH) {
      throw new IllegalArgumentException("maxDates must be between 1 and " + MAX_BATCH);
    }
    if (root == null || !Files.isDirectory(root)) {
      throw new IllegalArgumentException("import root is not a directory");
    }
    requireAllowlist(isins);
    try {
      importer.validateAllowlist(isins);
    } catch (NseBhavcopyException e) {
      // A configuration error: refused before any session is touched, so no attempt is counted.
      throw new IllegalArgumentException(e.getMessage());
    }
    String scope = scopeHash(isins);
    Timestamp now = Timestamp.from(clock.instant());
    jdbc.sql(
            """
            insert into nse_bhavcopy_campaign_scope (scope_sha256, isin_list, created_at)
            values (:scope, :list, :now)
            on conflict (scope_sha256) do nothing
            """)
        .param("scope", scope)
        .param("list", canonicalList(isins))
        .param("now", now)
        .update();
    jdbc.sql(
            """
            insert into nse_bhavcopy_campaign_day
              (trading_date, scope_sha256, status, failed_attempts, touch_seq, updated_at)
            select trading_date, :scope, 'PENDING', 0, 0, :now
              from nse_bhavcopy_campaign_session
            on conflict (trading_date, scope_sha256) do nothing
            """)
        .param("scope", scope)
        .param("now", now)
        .update();
    List<LocalDate> due =
        jdbc.sql(
                """
                select trading_date from nse_bhavcopy_campaign_day
                where scope_sha256 = :scope
                  and (status in ('PENDING', 'MISSING')
                       or (status = 'FAILED' and failed_attempts < :max))
                order by touch_seq, trading_date
                limit :limit
                """)
            .param("scope", scope)
            .param("max", MAX_ATTEMPTS)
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
    long generation = generation(day, scope);
    try {
      Outcome result =
          transactions.execute(status -> {
            if (!lock(day)) {
              return Outcome.BUSY;
            }
            if (!stillDue(day, scope, generation)) {
              return Outcome.SKIPPED;
            }
            Path file = root.resolve(fileName(day)).normalize();
            if (!regularFileNoLink(file)) {
              markMissing(day, scope);
              return Outcome.MISSING;
            }
            // The importer reads the file once and enforces any registered hash on that read.
            List<FileResult> results =
                importer.importFiles(List.of(new Source(file, day, null)), isins);
            markImported(day, scope, results.get(0).sha256());
            return Outcome.IMPORTED;
          });
      return result == null ? Outcome.FAILED : result;
    } catch (RuntimeException e) {
      // The transaction above rolled back, so no bars or archive rows from this attempt survive.
      String error = truncate(e.getClass().getSimpleName() + ": " + e.getMessage(), 300);
      recordFailureIfCurrent(day, scope, generation, error);
      return Outcome.FAILED;
    }
  }

  /**
   * Records a failure under the date lock, only if nothing touched the row since the attempt began
   * ({@code generation} still matches) and the row is not IMPORTED. Returns false when the failure
   * was stale or the date is held by another run. Package-private so the race can be tested.
   */
  boolean recordFailureIfCurrent(LocalDate day, String scope, long generation, String error) {
    Boolean recorded =
        transactions.execute(status -> {
          if (!lock(day)) {
            return false;
          }
          int rows =
              jdbc.sql(
                      """
                      update nse_bhavcopy_campaign_day
                         set status = 'FAILED', failed_attempts = failed_attempts + 1,
                             last_error = :error,
                             touch_seq = nextval('nse_bhavcopy_campaign_touch_seq'),
                             updated_at = :now
                       where trading_date = :day and scope_sha256 = :scope
                         and touch_seq = :generation and status <> 'IMPORTED'
                      """)
                  .param("error", error)
                  .param("now", Timestamp.from(clock.instant()))
                  .param("day", day)
                  .param("scope", scope)
                  .param("generation", generation)
                  .update();
          return rows == 1;
        });
    return Boolean.TRUE.equals(recorded);
  }

  private long generation(LocalDate day, String scope) {
    return jdbc.sql(
            "select touch_seq from nse_bhavcopy_campaign_day where trading_date = :day and scope_sha256 = :scope")
        .param("day", day)
        .param("scope", scope)
        .query(Long.class)
        .single();
  }

  /** Rechecks, under the lock, that the row is still due and nothing touched it since. */
  private boolean stillDue(LocalDate day, String scope, long generation) {
    Long due =
        jdbc.sql(
                """
                select count(*) from nse_bhavcopy_campaign_day
                where trading_date = :day and scope_sha256 = :scope and touch_seq = :generation
                  and (status in ('PENDING', 'MISSING')
                       or (status = 'FAILED' and failed_attempts < :max))
                """)
            .param("day", day)
            .param("scope", scope)
            .param("generation", generation)
            .param("max", MAX_ATTEMPTS)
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

  private void lockBlocking(LocalDate day) {
    jdbc.sql("select count(*) from (select pg_advisory_xact_lock(hashtextextended(:key, 0))) l")
        .param("key", NseBhavcopyImporter.dateLockKey(day))
        .query(Long.class)
        .single();
  }

  private void markImported(LocalDate day, String scope, String sha) {
    jdbc.sql(
            """
            update nse_bhavcopy_campaign_day
               set status = 'IMPORTED', file_sha256 = :sha, last_error = null,
                   touch_seq = nextval('nse_bhavcopy_campaign_touch_seq'), updated_at = :now
             where trading_date = :day and scope_sha256 = :scope
            """)
        .param("sha", sha)
        .param("now", Timestamp.from(clock.instant()))
        .param("day", day)
        .param("scope", scope)
        .update();
  }

  private void markMissing(LocalDate day, String scope) {
    jdbc.sql(
            """
            update nse_bhavcopy_campaign_day
               set status = 'MISSING', last_error = null,
                   touch_seq = nextval('nse_bhavcopy_campaign_touch_seq'), updated_at = :now
             where trading_date = :day and scope_sha256 = :scope
            """)
        .param("now", Timestamp.from(clock.instant()))
        .param("day", day)
        .param("scope", scope)
        .update();
  }

  private static void requireAllowlist(Set<String> isins) {
    if (isins == null || isins.isEmpty()) {
      throw new IllegalArgumentException("an explicit ISIN allowlist is required");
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
