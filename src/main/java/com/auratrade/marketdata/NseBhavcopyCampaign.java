package com.auratrade.marketdata;

import com.auratrade.marketdata.NseBhavcopyImporter.Source;
import com.auratrade.marketdata.NseBhavcopyParser.NseBhavcopyException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Date-wise NSE bhavcopy campaign over a local folder (OM-27 item 2). It never touches the network.
 *
 * <p>{@link #seed} creates one status row per trading session in the window, from the calendar
 * (fails closed for uncovered years). {@link #run} takes a bounded batch of due dates and, for
 * each, runs the existing importer inside one transaction together with the status update, so a
 * failed date leaves no partial bars. Same-date runs are excluded by a transaction-scoped advisory
 * lock. A date with no file is MISSING and retried later; a failing file is FAILED and retried
 * until {@link #MAX_ATTEMPTS} failures, then left for review. Restarting is safe: nothing is
 * re-read once IMPORTED, and the importer refuses any changed file for a date it has already
 * stored.
 */
@Component
public class NseBhavcopyCampaign {

  /** Most dates one run may touch, so one call has a bounded cost. */
  public static final int MAX_BATCH = 100;

  /** Failures after which a date stops being retried automatically. */
  public static final int MAX_ATTEMPTS = 3;

  private static final String LOCK_NAMESPACE = "nse-bhavcopy-campaign:";
  private static final DateTimeFormatter FILE_DATE =
      DateTimeFormatter.ofPattern("ddMMMuuuu", Locale.ENGLISH);

  public record RunReport(int selected, int imported, int missing, int failed, int busy) {}

  enum Outcome {
    IMPORTED,
    MISSING,
    FAILED,
    BUSY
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
                          (trading_date, status, failed_attempts, updated_at)
                        values (:day, 'PENDING', 0, :now)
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

  /** Processes at most {@code maxDates} due dates from the folder, oldest first. */
  public RunReport run(Path root, Set<String> isins, int maxDates) {
    if (maxDates < 1 || maxDates > MAX_BATCH) {
      throw new IllegalArgumentException("maxDates must be between 1 and " + MAX_BATCH);
    }
    if (root == null || !Files.isDirectory(root)) {
      throw new IllegalArgumentException("import root is not a directory");
    }
    List<LocalDate> due =
        jdbc.sql(
                """
                select trading_date from nse_bhavcopy_campaign_day
                where status in ('PENDING', 'MISSING')
                   or (status = 'FAILED' and failed_attempts < :max)
                order by trading_date
                limit :limit
                """)
            .param("max", MAX_ATTEMPTS)
            .param("limit", maxDates)
            .query(LocalDate.class)
            .list();
    int imported = 0;
    int missing = 0;
    int failed = 0;
    int busy = 0;
    for (LocalDate day : due) {
      switch (attempt(root, day, isins)) {
        case IMPORTED -> imported++;
        case MISSING -> missing++;
        case FAILED -> failed++;
        case BUSY -> busy++;
      }
    }
    return new RunReport(due.size(), imported, missing, failed, busy);
  }

  private Outcome attempt(Path root, LocalDate day, Set<String> isins) {
    try {
      Outcome result =
          transactions.execute(status -> {
            if (!lock(day)) {
              return Outcome.BUSY;
            }
            Path file = root.resolve(fileName(day)).normalize();
            if (!regularFileNoLink(file)) {
              mark(day, "MISSING", null, null);
              return Outcome.MISSING;
            }
            byte[] bytes = readBounded(file);
            String sha = NseBhavcopyImporter.sha256Hex(bytes);
            importer.importFiles(List.of(new Source(file, day, sha)), isins);
            mark(day, "IMPORTED", sha, null);
            return Outcome.IMPORTED;
          });
      return result == null ? Outcome.FAILED : result;
    } catch (RuntimeException e) {
      // The transaction above rolled back, so no bars or archive rows from this date survive.
      recordFailure(day, e);
      return Outcome.FAILED;
    }
  }

  private boolean lock(LocalDate day) {
    Boolean acquired =
        jdbc.sql("select pg_try_advisory_xact_lock(hashtextextended(:key, 0))")
            .param("key", LOCK_NAMESPACE + day)
            .query(Boolean.class)
            .single();
    return Boolean.TRUE.equals(acquired);
  }

  private void mark(LocalDate day, String status, String sha, String error) {
    jdbc.sql(
            """
            update nse_bhavcopy_campaign_day
               set status = :status, file_sha256 = :sha, last_error = :error, updated_at = :now
             where trading_date = :day
            """)
        .param("status", status)
        .param("sha", sha)
        .param("error", error)
        .param("now", Timestamp.from(clock.instant()))
        .param("day", day)
        .update();
  }

  private void recordFailure(LocalDate day, RuntimeException e) {
    String error = truncate(e.getClass().getSimpleName() + ": " + e.getMessage(), 300);
    transactions.executeWithoutResult(status ->
        jdbc.sql(
                """
                update nse_bhavcopy_campaign_day
                   set status = 'FAILED', failed_attempts = failed_attempts + 1,
                       last_error = :error, updated_at = :now
                 where trading_date = :day
                """)
            .param("error", error)
            .param("now", Timestamp.from(clock.instant()))
            .param("day", day)
            .update());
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
