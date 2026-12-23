package com.auratrade.paperbroker;

import com.auratrade.marketdata.CalendarNotCoveredException;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.autonomy.AutonomySwitches;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.time.MarketZones;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Transaction reset for one or all eligible paper accounts, as an owner operation (ADR 0090).
 *
 * <ol>
 *   <li>{@link #preview} counts what would go and returns a digest of the exact rows it counted.
 *   <li>{@link #start} checks the typed confirmation and that nothing changed since the preview,
 *       turns the accounts' autonomy off and puts them on hold. From here every writer is refused.
 *   <li>In the background: wait for the paper job to stop, write and re-read a backup, clear all
 *       accounts in one transaction ({@link AccountReset}), then reconcile.
 *   <li>The accounts stay on hold until an owner calls {@link #resume}. {@link #restore} puts the
 *       backup back instead.
 * </ol>
 *
 * <p>A failure at any step leaves the accounts on hold with their data either untouched or fully
 * reset, never in between; {@link #retry} continues from the failed step and {@link #release} ends
 * an operation that changed nothing. Accounts used by the paper-test rehearsal, or holding shares
 * outside the live master, are evidence and are never reset here. There is no live brokerage
 * account on this platform; only {@code paper_*} tables are touched.
 */
public class PortfolioResets {

  private static final Logger log = LoggerFactory.getLogger(PortfolioResets.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
  static final Duration LEASE = Duration.ofMinutes(5);

  /** Tables to back up, parents first (the order a restore inserts them), with their row filter. */
  private static final Map<String, String> TABLES = new LinkedHashMap<>();

  private static final String OF_ACCOUNT = "t.account_id = :account";
  private static final String OF_ENTRY =
      "t.entry_order_id in (select id from paper_order where account_id = :account)";

  static {
    TABLES.put("paper_order", OF_ACCOUNT);
    TABLES.put("paper_strategy_authorization", OF_ENTRY);
    TABLES.put("paper_position", OF_ACCOUNT);
    TABLES.put("paper_trade", OF_ACCOUNT);
    TABLES.put("paper_equity", OF_ACCOUNT);
    TABLES.put("paper_review", OF_ACCOUNT);
    TABLES.put("paper_signal_snapshot", OF_ACCOUNT);
    TABLES.put("paper_strategy_exit", OF_ENTRY);
  }

  /** What one account would lose. {@code excluded} says why it cannot be reset, or is null. */
  public record AccountPreview(
      long accountId,
      String name,
      String status,
      BigDecimal startingCapital,
      BigDecimal cash,
      LocalDate startedOn,
      LocalDate restartsOn,
      long resetEpoch,
      boolean autonomyOn,
      int openDecisions,
      Map<String, Integer> counts,
      String excluded) {}

  /**
   * @param confirmation the exact text the owner must type; it changes with the scope and the rows
   * @param blockers why no reset can start now
   */
  public record Preview(
      String scope,
      List<Long> accountIds,
      List<AccountPreview> accounts,
      String digest,
      String confirmation,
      String backupDirectory,
      List<String> blockers) {}

  /** One operation. {@code stopped} is true when the process running it has gone away. */
  public record Operation(
      long id,
      String scope,
      List<Long> accountIds,
      String reason,
      String requestedBy,
      String status,
      String phase,
      String detail,
      boolean stopped,
      String backupFile,
      String backupSha256,
      Instant resetAt,
      Map<String, Object> preview,
      Map<String, Object> reconciliation,
      Instant createdAt,
      Instant updatedAt,
      Instant finishedAt,
      String finishedBy,
      List<String> actions) {}

  /** The accounts changed after the preview: look at a new one. */
  public static final class StalePreviewException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    StalePreviewException() {
      super("The accounts changed after this preview. Check a new preview and confirm again.");
    }
  }

  private final JdbcClient jdbc;
  private final PaperRepository repo;
  private final AccountReset resets;
  private final JobRunRepository locks;
  private final TradingCalendar calendar;
  private final AutonomySwitches autonomy;
  private final PaperScopeGuard scopeGuard;
  private final AuditLog audit;
  private final TransactionTemplate tx;
  private final Clock clock;
  private final Path backupDir;
  private final Duration drainTimeout;
  private final Executor worker;

  PortfolioResets(
      JdbcClient jdbc,
      PaperRepository repo,
      AccountReset resets,
      JobRunRepository locks,
      TradingCalendar calendar,
      AutonomySwitches autonomy,
      PaperScopeGuard scopeGuard,
      AuditLog audit,
      TransactionTemplate tx,
      Clock clock,
      Path backupDir,
      Duration drainTimeout,
      Executor worker) {
    this.jdbc = jdbc;
    this.repo = repo;
    this.resets = resets;
    this.locks = locks;
    this.calendar = calendar;
    this.autonomy = autonomy;
    this.scopeGuard = scopeGuard;
    this.audit = audit;
    this.tx = tx;
    this.clock = clock;
    this.backupDir = backupDir.toAbsolutePath().normalize();
    this.drainTimeout = drainTimeout;
    this.worker = worker;
  }

  // ---------------------------------------------------------------- preview

  /**
   * @param all every eligible account; {@code accountIds} is then ignored
   */
  public Preview preview(boolean all, List<Long> accountIds) {
    return tx.execute(s -> look(all, accountIds));
  }

  private Preview look(boolean all, List<Long> requested) {
    TreeSet<Long> wanted = new TreeSet<>(requested == null ? List.of() : requested);
    if (!all && wanted.isEmpty()) {
      throw new IllegalArgumentException("Choose at least one account.");
    }
    List<AccountPreview> rows = new ArrayList<>();
    StringBuilder seen = new StringBuilder(all ? "ALL" : "SELECTED");
    List<Long> ids = new ArrayList<>();
    List<String> blockers = new ArrayList<>();
    Map<Long, AutonomySwitches.Switch> switches = autonomy.accounts();
    for (PaperRepository.Account a : repo.accounts()) {
      if (!all && !wanted.remove(a.id())) {
        continue;
      }
      AccountPreview row = account(a, switches);
      rows.add(row);
      if (row.excluded() == null) {
        ids.add(a.id());
        seen.append('|').append(a.id()).append(':').append(fingerprint(a.id()));
      } else if (!all) {
        blockers.add(a.name() + ": " + row.excluded());
      }
    }
    if (!all && !wanted.isEmpty()) {
      throw new IllegalArgumentException("no paper account " + wanted.first());
    }
    if (ids.isEmpty()) {
      blockers.add("No eligible account in this scope.");
    }
    if (scopeGuard.scoped()) {
      blockers.add("The paper-test scope is on (OM-27); no account may be reset.");
    }
    open().ifPresent(o -> blockers.add("Reset operation " + o.id() + " is still open."));
    String backup = backupProblem();
    if (backup != null) {
      blockers.add(backup);
    }
    String digest = sha256(seen.toString());
    return new Preview(
        all ? "ALL" : "SELECTED",
        List.copyOf(ids),
        List.copyOf(rows),
        digest,
        confirmation(ids.size(), digest),
        backupDir.toString(),
        List.copyOf(blockers));
  }

  static String confirmation(int accounts, String digest) {
    return "RESET " + accounts + " " + digest.substring(0, 6).toUpperCase(java.util.Locale.ROOT);
  }

  private AccountPreview account(
      PaperRepository.Account a, Map<Long, AutonomySwitches.Switch> switches) {
    LocalDate start = null;
    String excluded = null;
    try {
      start =
          AccountReset.startFor(LocalDate.ofInstant(clock.instant(), MarketZones.IST), calendar);
    } catch (CalendarNotCoveredException e) {
      excluded = "the next session is unknown: " + e.getMessage();
    }
    if (!a.status().equals("ACTIVE") && !a.status().equals("PAUSED")) {
      excluded = "the account is " + a.status() + "; only ACTIVE or PAUSED accounts are reset";
    } else if (jdbc.sql(
            "select exists (select 1 from paper_test_eligibility where account_id = :id)")
        .param("id", a.id())
        .query(Boolean.class)
        .single()) {
      excluded = "protected: its record is evidence of the paper-test rehearsal (OM-27)";
    } else if (!repo.historicalExposure(a.id()).isEmpty()) {
      excluded = "protected: it holds or orders shares outside the live master (OM-27)";
    } else if (repo.heldAccounts().contains(a.id())) {
      excluded = "a reset operation already holds it";
    }
    Map<String, Integer> counts = counts(a.id());
    int open =
        jdbc.sql(
                "select count(*) from paper_order where account_id = :id"
                    + " and status in ('PROPOSED', 'APPROVED')")
            .param("id", a.id())
            .query(Integer.class)
            .single();
    return new AccountPreview(
        a.id(),
        a.name(),
        a.status(),
        a.initialCapital(),
        a.cash(),
        a.startedOn(),
        start,
        epoch(a.id()),
        switches.containsKey(a.id()) && switches.get(a.id()).enabled(),
        open,
        counts,
        excluded);
  }

  private Map<String, Integer> counts(long accountId) {
    Map<String, Integer> counts = new LinkedHashMap<>();
    TABLES.forEach((table, filter) ->
        counts.put(
            table,
            jdbc.sql("select count(*) from " + table + " t where " + filter)
                .param("account", accountId)
                .query(Integer.class)
                .single()));
    return counts;
  }

  private long epoch(long accountId) {
    return jdbc.sql("select reset_epoch from paper_account where id = :id")
        .param("id", accountId)
        .query(Long.class)
        .single();
  }

  /** Covers every value of every row, so an edited row makes the preview stale as well. */
  private String fingerprint(long accountId) {
    StringBuilder b =
        new StringBuilder(
            jdbc.sql(
                    "select (to_jsonb(a) - 'reset_hold')::text from paper_account a where a.id = :id")
                .param("id", accountId)
                .query(String.class)
                .single());
    TABLES.forEach((table, filter) ->
        b.append('|')
            .append(
                jdbc.sql(
                        "select coalesce(md5(string_agg(md5(t::text), '' order by md5(t::text))), '')"
                            + " from "
                            + table
                            + " t where "
                            + filter)
                    .param("account", accountId)
                    .query(String.class)
                    .single()));
    return sha256(b.toString());
  }

  // ---------------------------------------------------------------- start

  /**
   * Puts the accounts on hold and starts the operation in the background. The caller has confirmed
   * the owner's password.
   *
   * @throws StalePreviewException when any row changed after the preview
   */
  public Operation start(
      UUID requestId,
      boolean all,
      List<Long> accountIds,
      String digest,
      String confirmation,
      String reason,
      String by) {
    scopeGuard.refuseWhileScoped("transaction reset");
    if (requestId == null) {
      throw new IllegalArgumentException("requestId is required");
    }
    Optional<Operation> repeated = byRequest(requestId);
    if (repeated.isPresent()) {
      return repeated.get();
    }
    String why = reason == null ? "" : reason.strip();
    if (why.isEmpty() || why.length() > 500) {
      throw new IllegalArgumentException("Give a reason of 1 to 500 characters.");
    }
    long id;
    try {
      id = tx.execute(s -> hold(requestId, all, accountIds, digest, confirmation, why, by));
    } catch (DuplicateKeyException e) {
      return byRequest(requestId)
          .orElseThrow(() -> new IllegalStateException("Another reset operation is open."));
    }
    worker.execute(() -> run(id));
    return operation(id);
  }

  private long hold(
      UUID requestId,
      boolean all,
      List<Long> accountIds,
      String digest,
      String confirmation,
      String why,
      String by) {
    // Waits for transactions that are booking these accounts now, and stops new ones.
    repo.accounts().stream()
        .map(PaperRepository.Account::id)
        .sorted()
        .filter(id -> all || accountIds != null && accountIds.contains(id))
        .forEach(repo::lockStatusEvenIfHeld);
    Preview now = look(all, accountIds);
    if (!now.digest().equals(digest)) {
      throw new StalePreviewException();
    }
    if (!now.blockers().isEmpty()) {
      throw new IllegalStateException(String.join(" ", now.blockers()));
    }
    if (!now.confirmation().equals(confirmation)) {
      throw new IllegalArgumentException("Type exactly: " + now.confirmation());
    }
    Instant at = clock.instant();
    long id =
        jdbc.sql(
                """
                insert into paper_reset_operation (request_id, scope, account_ids, preview_digest,
                    preview, reason, requested_by, status, phase, created_at, updated_at)
                values (:request, :scope, cast(string_to_array(:ids, ',') as bigint[]), :digest,
                    cast(:preview as jsonb), :reason, :by, 'RUNNING', 'DRAIN', :at, :at)
                returning id
                """)
            .param("request", requestId)
            .param("scope", now.scope())
            .param("ids", String.join(",", now.accountIds().stream().map(String::valueOf).toList()))
            .param("digest", digest)
            .param("preview", JSON.writeValueAsString(now))
            .param("reason", why)
            .param("by", by)
            .param("at", Timestamp.from(at))
            .query(Long.class)
            .single();
    for (AccountPreview a : now.accounts()) {
      if (a.excluded() != null) {
        continue;
      }
      if (a.autonomyOn()) {
        autonomy.setAccount(a.accountId(), false, by, "transaction reset " + id);
      }
      jdbc.sql("update paper_account set reset_hold = :op where id = :id")
          .param("op", id)
          .param("id", a.accountId())
          .update();
      record(by, "RESET_STARTED", id, a.accountId(), Map.of("reason", why, "digest", digest));
    }
    return id;
  }

  // ---------------------------------------------------------------- the background steps

  /** Runs or continues an operation. Each step is safe to repeat. */
  void run(long id) {
    String me = "portfolio-reset-" + UUID.randomUUID();
    if (!claim(id, me)) {
      return;
    }
    boolean leased = false;
    try {
      leased = drain(id, me);
      phase(id, me, "BACKUP");
      backup(id);
      phase(id, me, "RESET");
      clear(id, me);
      phase(id, me, "RECONCILE");
      Map<String, Object> result = tx.execute(s -> reconcile(id));
      if (!Boolean.TRUE.equals(result.get("matched"))) {
        throw new IllegalStateException(
            "Reconciliation found differences: " + result.get("issues"));
      }
      finish(
          id,
          me,
          "AWAITING_RESUME",
          "Reset and reconciled. The accounts stay on hold until resumed.");
    } catch (RuntimeException e) {
      log.error("Reset operation {} stopped", id, e);
      String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
      finish(id, me, "FAILED", message.length() > 1000 ? message.substring(0, 1000) : message);
    } finally {
      if (leased) {
        locks.unlock(PaperTradingJob.NAME, me, clock.instant());
      }
    }
  }

  private boolean claim(long id, String me) {
    Instant now = clock.instant();
    return jdbc.sql(
                """
                update paper_reset_operation set runner = :me, runner_until = :until, updated_at = :now
                where id = :id and status = 'RUNNING' and (runner_until is null or runner_until <= :now)
                """)
            .param("me", me)
            .param("until", Timestamp.from(now.plus(LEASE).plus(drainTimeout)))
            .param("now", Timestamp.from(now))
            .param("id", id)
            .update()
        == 1;
  }

  /** Takes the paper job's lease, waiting for a run in progress to finish. */
  private boolean drain(long id, String me) {
    long deadline = System.nanoTime() + drainTimeout.toNanos();
    while (!locks.tryLock(PaperTradingJob.NAME, me, clock.instant(), LEASE)) {
      if (System.nanoTime() >= deadline) {
        throw new IllegalStateException(
            "The paper job did not stop within " + drainTimeout + ". Nothing was changed.");
      }
      try {
        Thread.sleep(500);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Interrupted while waiting for the paper job.");
      }
    }
    return true;
  }

  private void phase(long id, String me, String phase) {
    Instant now = clock.instant();
    if (!locks.renew(PaperTradingJob.NAME, me, now, LEASE)
        || jdbc.sql(
                    """
                    update paper_reset_operation set phase = :phase, runner_until = :until,
                        updated_at = :now
                    where id = :id and runner = :me and status = 'RUNNING'
                    """)
                .param("phase", phase)
                .param("until", Timestamp.from(now.plus(LEASE)))
                .param("now", Timestamp.from(now))
                .param("id", id)
                .param("me", me)
                .update()
            != 1) {
      throw new IllegalStateException("The operation lost its lease before " + phase + ".");
    }
  }

  private void finish(long id, String me, String status, String detail) {
    jdbc.sql(
            """
            update paper_reset_operation set status = :status, detail = :detail, runner = null,
                runner_until = null, updated_at = :now,
                phase = case when :status = 'AWAITING_RESUME' then 'DONE' else phase end
            where id = :id and (cast(:me as text) is null or runner = :me)
            """)
        .param("me", me)
        .param("status", status)
        .param("detail", detail)
        .param("now", Timestamp.from(clock.instant()))
        .param("id", id)
        .update();
  }

  // ---------------------------------------------------------------- backup

  private String backupProblem() {
    try {
      Files.createDirectories(backupDir);
      Path probe = Files.createTempFile(backupDir, "probe", ".tmp");
      Files.delete(probe);
      return null;
    } catch (IOException | SecurityException e) {
      return "No backup can be written to " + backupDir + ", and a reset needs one.";
    }
  }

  /** Stores the rows in the database and in a file, then reads the file back and checks both. */
  private void backup(long id) {
    Operation op = operation(id);
    String stored = storedBackup(id);
    if (stored == null) {
      String payload = tx.execute(s -> payload(op));
      jdbc.sql(
              "insert into paper_reset_backup (operation_id, sha256, payload, created_at)"
                  + " values (:id, :sha, :payload, :at)")
          .param("id", id)
          .param("sha", sha256(payload))
          .param("payload", payload)
          .param("at", Timestamp.from(clock.instant()))
          .update();
      stored = payload;
    }
    String sha = sha256(stored);
    Path file = backupDir.resolve("paper-reset-" + id + "-" + sha.substring(0, 12) + ".json");
    try {
      Files.createDirectories(backupDir);
      Path part = Files.createTempFile(backupDir, "paper-reset-" + id, ".part");
      Files.writeString(part, stored, StandardCharsets.UTF_8);
      Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
      if (!sha256(Files.readString(file, StandardCharsets.UTF_8)).equals(sha)) {
        throw new IOException("the file does not match what was written");
      }
    } catch (IOException e) {
      throw new IllegalStateException(
          "The backup could not be written (" + e.getMessage() + "). Nothing was reset.");
    }
    // The rows must load again, with the counts the owner confirmed.
    for (long account : op.accountIds()) {
      Map<String, Integer> confirmed = confirmedCounts(op, account);
      TABLES
          .keySet()
          .forEach(table -> {
            int n =
                jdbc.sql(
                        "select count(*) from paper_reset_backup b, jsonb_populate_recordset(null::"
                            + table
                            + ", b.payload::jsonb -> 'accounts' -> :account -> 'tables' -> '"
                            + table
                            + "') r where b.operation_id = :id")
                    .param("account", Long.toString(account))
                    .param("id", id)
                    .query(Integer.class)
                    .single();
            if (n != confirmed.get(table)) {
              throw new IllegalStateException(
                  "The backup of "
                      + table
                      + " has "
                      + n
                      + " rows, not "
                      + confirmed.get(table)
                      + ". Nothing was reset.");
            }
          });
    }
    jdbc.sql("update paper_reset_operation set backup_file = :f, backup_sha256 = :s where id = :id")
        .param("f", file.toString())
        .param("s", sha)
        .param("id", id)
        .update();
  }

  private String storedBackup(long id) {
    return jdbc.sql("select payload from paper_reset_backup where operation_id = :id")
        .param("id", id)
        .query(String.class)
        .optional()
        .orElse(null);
  }

  private String payload(Operation op) {
    StringBuilder tables = new StringBuilder();
    TABLES.forEach((table, filter) ->
        tables
            .append(tables.isEmpty() ? "" : ", ")
            .append("'")
            .append(table)
            .append("', (select coalesce(jsonb_agg(to_jsonb(t)), '[]') from ")
            .append(table)
            .append(" t where ")
            .append(filter)
            .append(")"));
    StringBuilder out =
        new StringBuilder("{\"format\": \"auratrade-paper-reset-backup-1\", \"operation\": ")
            .append(op.id())
            .append(", \"accounts\": {");
    boolean first = true;
    for (long account : op.accountIds()) {
      out.append(first ? "" : ", ").append('"').append(account).append("\": ");
      out.append(
          jdbc.sql(
                  "select jsonb_build_object('account', to_jsonb(a), 'tables', jsonb_build_object("
                      + tables
                      + "))::text from paper_account a where a.id = :account")
              .param("account", account)
              .query(String.class)
              .single());
      first = false;
    }
    return out.append("}}").toString();
  }

  // ---------------------------------------------------------------- reset and reconcile

  private void clear(long id, String me) {
    if (operation(id).resetAt() != null) {
      return; // a retry after the reset itself had committed
    }
    List<AccountReset.Reset> done =
        tx.execute(s -> {
          actAs(id);
          jdbc.sql(
                  "select id from paper_reset_operation"
                      + " where id = :id and runner = :me and status = 'RUNNING' for update")
              .param("id", id)
              .param("me", me)
              .query(Long.class)
              .optional()
              .orElseThrow(() -> new IllegalStateException("Another runner took over."));
          locks.fence(PaperTradingJob.NAME, me, clock.instant());
          Operation op = operation(id);
          List<AccountReset.Reset> all = new ArrayList<>();
          for (long account : op.accountIds()) {
            all.add(resets.archiveAndClear(account, op.reason(), op.requestedBy()));
          }
          jdbc.sql("update paper_reset_operation set reset_at = :at where id = :id")
              .param("at", Timestamp.from(clock.instant()))
              .param("id", id)
              .update();
          return all;
        });
    for (AccountReset.Reset r : done) {
      try {
        resets.notifyHolder(r, null);
      } catch (RuntimeException e) {
        log.warn("The holder of account {} was not told of the reset", r.accountId(), e);
      }
    }
  }

  /** Names this operation for the hold triggers, for the current transaction only. */
  private void actAs(long id) {
    jdbc.sql("select set_config('auratrade.reset_operation', :id, true)")
        .param("id", Long.toString(id))
        .query(String.class)
        .single();
  }

  private Map<String, Object> reconcile(long id) {
    Operation op = operation(id);
    List<String> issues = new ArrayList<>();
    List<Map<String, Object>> accounts = new ArrayList<>();
    for (long account : op.accountIds()) {
      Map<String, Object> before = previewed(op, account);
      PaperRepository.Account a = repo.account(account).orElseThrow();
      Map<String, Integer> now = counts(account);
      long epoch = epoch(account);
      String name = a.name() + ": ";
      now.forEach((table, n) -> {
        if (n != 0) {
          issues.add(name + n + " rows left in " + table);
        }
      });
      if (a.cash().compareTo(new BigDecimal(before.get("startingCapital").toString())) != 0) {
        issues.add(name + "cash " + a.cash() + " is not the starting capital");
      }
      if (epoch != ((Number) before.get("resetEpoch")).longValue() + 1) {
        issues.add(name + "the reset epoch is " + epoch);
      }
      if (!repo.heldAccounts().contains(account)) {
        issues.add(name + "is not on hold");
      }
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("accountId", account);
      row.put("name", a.name());
      row.put("before", before.get("counts"));
      row.put("after", now);
      row.put("cashBefore", before.get("cash"));
      row.put("cashAfter", a.cash());
      row.put("startsOn", a.startedOn().toString());
      row.put("resetEpoch", epoch);
      accounts.add(row);
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("matched", issues.isEmpty());
    out.put("issues", issues);
    out.put("accounts", accounts);
    out.put("checkedAt", clock.instant().toString());
    jdbc.sql("update paper_reset_operation set reconciliation = cast(:r as jsonb) where id = :id")
        .param("r", JSON.writeValueAsString(out))
        .param("id", id)
        .update();
    return out;
  }

  // ---------------------------------------------------------------- the owner's next step

  /** Ends the hold after a reset, once it reconciles again. Autonomy stays off. */
  public Operation resume(long id, String by) {
    scopeGuard.refuseWhileScoped("resuming reset accounts");
    tx.executeWithoutResult(s -> {
      requireAction(id, "resume");
      Map<String, Object> check = reconcile(id);
      if (!Boolean.TRUE.equals(check.get("matched"))) {
        throw new IllegalStateException("Not resumed: " + check.get("issues"));
      }
      end(id, "RESUMED", "RESET_RESUMED", by);
    });
    return operation(id);
  }

  /** Ends an operation whose accounts still have (or have again) their own data. */
  public Operation release(long id, String by) {
    tx.executeWithoutResult(s -> {
      requireAction(id, "release");
      end(id, "RELEASED", "RESET_RELEASED", by);
    });
    return operation(id);
  }

  /** Continues a failed or stopped operation from the step it reached. */
  public Operation retry(long id, String by) {
    scopeGuard.refuseWhileScoped("transaction reset");
    tx.executeWithoutResult(s -> {
      requireAction(id, "retry");
      jdbc.sql(
              """
              update paper_reset_operation set status = 'RUNNING', detail = null, runner = null,
                  runner_until = null, updated_at = :now where id = :id
              """)
          .param("now", Timestamp.from(clock.instant()))
          .param("id", id)
          .update();
      record(by, "RESET_RETRIED", id, null, Map.of());
    });
    worker.execute(() -> run(id));
    return operation(id);
  }

  /** Puts the backed-up rows and balances back. The accounts stay on hold until released. */
  public Operation restore(long id, String by) {
    scopeGuard.refuseWhileScoped("restoring reset accounts");
    tx.executeWithoutResult(s -> {
      requireAction(id, "restore");
      actAs(id);
      Operation op = operation(id);
      String payload = storedBackup(id);
      if (payload == null || !sha256(payload).equals(op.backupSha256())) {
        throw new IllegalStateException("The stored backup does not match its checksum.");
      }
      for (long account : op.accountIds()) {
        repo.lockStatusEvenIfHeld(account).orElseThrow();
        if (counts(account).values().stream().anyMatch(n -> n != 0)) {
          throw new IllegalStateException("Account " + account + " is not empty; not restored.");
        }
        TABLES
            .keySet()
            .forEach(table ->
                jdbc.sql(
                        "insert into "
                            + table
                            + " select r.* from paper_reset_backup b, jsonb_populate_recordset(null::"
                            + table
                            + ", b.payload::jsonb -> 'accounts' -> :account -> 'tables' -> '"
                            + table
                            + "') r where b.operation_id = :id")
                    .param("account", Long.toString(account))
                    .param("id", id)
                    .update());
        jdbc.sql(
                """
                update paper_account a set cash = r.cash, started_on = r.started_on
                from paper_reset_backup b, jsonb_populate_record(null::paper_account,
                    b.payload::jsonb -> 'accounts' -> :account -> 'account') r
                where b.operation_id = :id and a.id = r.id
                """)
            .param("account", Long.toString(account))
            .param("id", id)
            .update();
        if (!counts(account).equals(confirmedCounts(op, account))) {
          throw new IllegalStateException("Account " + account + " did not restore in full.");
        }
        record(by, "RESET_RESTORED", id, account, Map.of("backup", op.backupSha256()));
      }
      finish(id, null, "RESTORED", "The backup was put back. Release the accounts to continue.");
    });
    return operation(id);
  }

  private void end(long id, String status, String action, String by) {
    actAs(id);
    Operation op = operation(id);
    jdbc.sql("update paper_account set reset_hold = null where reset_hold = :id")
        .param("id", id)
        .update();
    jdbc.sql(
            """
            update paper_reset_operation set status = :status, detail = null, runner = null,
                runner_until = null, updated_at = :now, finished_at = :now, finished_by = :by
            where id = :id
            """)
        .param("status", status)
        .param("now", Timestamp.from(clock.instant()))
        .param("by", by)
        .param("id", id)
        .update();
    op.accountIds().forEach(account -> record(by, action, id, account, Map.of()));
  }

  private void requireAction(long id, String action) {
    jdbc.sql("select id from paper_reset_operation where id = :id for update")
        .param("id", id)
        .query(Long.class)
        .optional()
        .orElseThrow(() -> new IllegalArgumentException("no reset operation " + id));
    Operation op = operation(id);
    if (!op.actions().contains(action)) {
      throw new IllegalStateException(
          "Operation " + id + " is " + op.status() + "; " + action + " is not possible now.");
    }
  }

  static List<String> actions(String status, boolean stopped, boolean wasReset) {
    boolean halted = status.equals("FAILED") || status.equals("RUNNING") && stopped;
    List<String> out = new ArrayList<>();
    if (status.equals("AWAITING_RESUME")) {
      out.add("resume");
    }
    if (halted) {
      out.add("retry");
    }
    if (wasReset && (halted || status.equals("AWAITING_RESUME"))) {
      out.add("restore");
    }
    if (status.equals("RESTORED") || halted && !wasReset) {
      out.add("release");
    }
    return List.copyOf(out);
  }

  // ---------------------------------------------------------------- reads

  public List<Operation> recent(int limit) {
    return read("order by id desc limit " + Math.max(1, Math.min(limit, 100)), Map.of());
  }

  public Operation operation(long id) {
    return read("where id = :id", Map.of("id", id)).stream()
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException("no reset operation " + id));
  }

  private Optional<Operation> open() {
    return read("where status not in ('RESUMED', 'RELEASED')", Map.of()).stream().findFirst();
  }

  private Optional<Operation> byRequest(UUID requestId) {
    return read("where request_id = :r", Map.of("r", requestId)).stream().findFirst();
  }

  private List<Operation> read(String where, Map<String, ?> params) {
    Instant now = clock.instant();
    return jdbc.sql(
            """
            select id, scope, account_ids, reason, requested_by, status, phase, detail, runner_until,
                   backup_file, backup_sha256, reset_at, preview::text, reconciliation::text,
                   created_at, updated_at, finished_at, finished_by
            from paper_reset_operation
            """
                + where)
        .params(params)
        .query((rs, n) -> {
          Instant until = instant(rs.getTimestamp(9));
          String status = rs.getString(6);
          // A new operation has no runner for a moment; a dead one keeps an expired lease.
          boolean stopped =
              status.equals("RUNNING")
                  && (until == null
                      ? instant(rs.getTimestamp(16)).plus(LEASE).isBefore(now)
                      : !until.isAfter(now));
          return new Operation(
              rs.getLong(1),
              rs.getString(2),
              Arrays.asList((Long[]) rs.getArray(3).getArray()),
              rs.getString(4),
              rs.getString(5),
              status,
              rs.getString(7),
              rs.getString(8),
              stopped,
              rs.getString(10),
              rs.getString(11),
              instant(rs.getTimestamp(12)),
              JSON.readValue(rs.getString(13), MAP),
              rs.getString(14) == null ? null : JSON.readValue(rs.getString(14), MAP),
              instant(rs.getTimestamp(15)),
              instant(rs.getTimestamp(16)),
              instant(rs.getTimestamp(17)),
              rs.getString(18),
              actions(status, stopped, rs.getTimestamp(12) != null));
        })
        .list();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> previewed(Operation op, long account) {
    return ((List<Map<String, Object>>) op.preview().get("accounts"))
        .stream()
            .filter(a -> ((Number) a.get("accountId")).longValue() == account)
            .findFirst()
            .orElseThrow();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Integer> confirmedCounts(Operation op, long account) {
    return new LinkedHashMap<>((Map<String, Integer>) previewed(op, account).get("counts"));
  }

  private void record(String by, String action, long id, Long account, Map<String, ?> details) {
    audit.record(by, action, "PAPER_RESET", id, account, details);
  }

  private static Instant instant(Timestamp t) {
    return t == null ? null : t.toInstant();
  }

  private static String sha256(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
