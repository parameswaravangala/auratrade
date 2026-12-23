package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.paperbroker.PortfolioResets.Operation;
import com.auratrade.paperbroker.PortfolioResets.Preview;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.autonomy.AutonomySwitches;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.notifications.Notifications;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** ADR 0090: hold, backup, reset, reconcile, then resume or restore. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PortfolioResetsIT extends PostgresIntegrationTest {

  private static final Instant NOW =
      LocalDate.of(2026, 12, 3).atTime(18, 0).atZone(MarketZones.IST).toInstant();
  private static final String TRUNCATE =
      "truncate paper_reset_operation, paper_reset_backup, paper_test_eligibility, paper_review,"
          + " paper_equity, paper_signal_snapshot, paper_trade, paper_position, paper_order,"
          + " paper_account_settings, paper_account_event, autonomy_switch_event,"
          + " paper_account_autonomy, watchlist_item, watchlist, paper_account, instrument_alias,"
          + " instrument_provider_key, instrument restart identity cascade";

  @Autowired JdbcClient jdbc;
  @Autowired PaperRepository repo;
  @Autowired PaperTradingService trading;
  @Autowired JobRunRepository locks;
  @Autowired TradingCalendar calendar;
  @Autowired AccountAccess access;
  @Autowired AutonomySwitches autonomy;
  @Autowired Notifications notifications;
  @Autowired PlatformTransactionManager transactions;
  @TempDir Path dir;

  private final Deque<Runnable> queued = new ArrayDeque<>();
  private long instrument;

  @BeforeEach
  void setUp() {
    jdbc.sql(TRUNCATE).update();
    jdbc.sql("update job_lock set locked_until = timestamptz '2000-01-01 00:00:00+00'").update();
    instrument =
        jdbc.sql(
                """
                insert into instrument (exchange, segment, trading_symbol, series, instrument_type,
                    name, isin, tick_size, lot_size, first_seen_on, last_seen_on)
                values ('NSE', 'EQ', 'ACME', 'EQ', 'EQ', 'ACME LTD', 'INE000A01004', 0.05, 1,
                        '2026-01-01', '2026-01-01')
                returning id
                """)
            .query(Long.class)
            .single();
  }

  @AfterEach
  void cleanUp() {
    jdbc.sql(TRUNCATE).update();
    jdbc.sql("update job_lock set locked_until = timestamptz '2000-01-01 00:00:00+00'").update();
  }

  private PortfolioResets at(Instant now, Path backups, PaperTestScope scope) {
    Clock clock = Clock.fixed(now, ZoneOffset.UTC);
    AuditLog audit = new AuditLog(jdbc, clock);
    TransactionTemplate tx = new TransactionTemplate(transactions);
    AccountReset reset =
        new AccountReset(jdbc, repo, locks, calendar, access, notifications, audit, tx, clock);
    return new PortfolioResets(
        jdbc,
        repo,
        reset,
        locks,
        calendar,
        autonomy,
        new PaperScopeGuard(scope),
        audit,
        tx,
        clock,
        backups,
        Duration.ofMillis(300),
        queued::add);
  }

  private PortfolioResets resets() {
    return at(NOW, dir, PaperTestScope.OFF);
  }

  private void work() {
    while (!queued.isEmpty()) {
      queued.poll().run();
    }
  }

  private long account(String name) {
    long id =
        jdbc.sql(
                """
                insert into paper_account (name, screen, initial_capital, cash, max_positions,
                    risk_per_trade, max_position, atr_multiple, max_hold_sessions, regime_filter,
                    slippage_bps, go_live_criteria, started_on, created_at)
                values (:name, 'relative-strength-leaders', 1000000, 154811.87, 10, 0.01, 0.20, 3,
                    120, true, 5, 'criteria', '2026-11-26', now())
                returning id
                """)
            .param("name", name)
            .query(Long.class)
            .single();
    jdbc.sql(
            """
            insert into paper_order (account_id, instrument_id, symbol, side, quantity, reason,
                signal_date, fill_date, status, created_at)
            values (:a, :i, 'ACME', 'BUY', 100, 'ENTRY', '2026-11-26', '2026-11-27', 'FILLED', now()),
                   (:a, :i, 'ACME', 'BUY', 50, 'ENTRY', '2026-12-03', '2026-12-04', 'PROPOSED', now())
            """)
        .param("a", id)
        .param("i", instrument)
        .update();
    jdbc.sql(
            """
            insert into paper_position (account_id, instrument_id, symbol, quantity, entry_price,
                entry_date, entry_costs, stop_price, sessions_held)
            values (:a, :i, 'ACME', 100, 500, '2026-11-27', 60, 470, 5)
            """)
        .param("a", id)
        .param("i", instrument)
        .update();
    jdbc.sql(
            """
            insert into paper_trade (account_id, instrument_id, symbol, quantity, entry_date,
                entry_price, exit_date, exit_price, exit_reason, sessions_held, costs, net_pnl)
            values (:a, :i, 'ACME', 10, '2026-11-27', 500, '2026-12-01', 520, 'TIME', 2, 30, 170)
            """)
        .param("a", id)
        .param("i", instrument)
        .update();
    jdbc.sql(
            """
            insert into paper_equity (account_id, session_date, cash, equity, positions)
            values (:a, '2026-11-26', 1000000, 1000000, 0), (:a, '2026-11-27', 950000, 1001000, 1)
            """)
        .param("a", id)
        .update();
    return id;
  }

  private int rows(String table, long account) {
    return jdbc.sql("select count(*) from " + table + " where account_id = :a")
        .param("a", account)
        .query(Integer.class)
        .single();
  }

  private BigDecimal cash(long account) {
    return repo.account(account).orElseThrow().cash();
  }

  private Operation start(PortfolioResets r, Preview p, boolean all) {
    return r.start(
        UUID.randomUUID(),
        all,
        p.accountIds(),
        p.digest(),
        p.confirmation(),
        "clean start",
        "owner");
  }

  @Test
  void previewCountsExactlyAndChangesNothing() {
    long a = account("one");
    Preview p = resets().preview(true, null);

    assertThat(p.blockers()).isEmpty();
    var row = p.accounts().getFirst();
    assertThat(row.counts())
        .containsEntry("paper_order", 2)
        .containsEntry("paper_position", 1)
        .containsEntry("paper_trade", 1)
        .containsEntry("paper_equity", 2);
    assertThat(row.startingCapital()).isEqualByComparingTo("1000000");
    assertThat(row.openDecisions()).isEqualTo(1);
    assertThat(p.confirmation())
        .isEqualTo("RESET 1 " + p.digest().substring(0, 6).toUpperCase(java.util.Locale.ROOT));
    assertThat(repo.heldAccounts()).isEmpty();
    assertThat(rows("paper_order", a)).isEqualTo(2);
  }

  @Test
  void resetsAllEligibleAccountsAndWaitsForTheOwnerToResume() throws Exception {
    long a = account("one");
    long b = account("two");
    PortfolioResets r = resets();
    Operation op = start(r, r.preview(true, null), true);
    assertThat(op.status()).isEqualTo("RUNNING");
    assertThat(repo.heldAccounts()).containsExactlyInAnyOrder(a, b);

    work();

    op = r.operation(op.id());
    assertThat(op.detail()).startsWith("Reset and reconciled");
    assertThat(op.status()).isEqualTo("AWAITING_RESUME");
    assertThat(op.reconciliation()).containsEntry("matched", true);
    for (long id : List.of(a, b)) {
      for (String t : List.of("paper_order", "paper_position", "paper_trade", "paper_equity")) {
        assertThat(rows(t, id)).as(t).isZero();
      }
      assertThat(cash(id)).isEqualByComparingTo("1000000");
      assertThat(rows("paper_account_settings", id)).isPositive();
    }
    Path file = Path.of(op.backupFile());
    assertThat(file).exists().hasParent(dir.toAbsolutePath());
    assertThat(Files.readString(file)).contains("154811.87");
    assertThat(repo.heldAccounts()).hasSize(2);

    assertThat(r.resume(op.id(), "owner").status()).isEqualTo("RESUMED");
    assertThat(repo.heldAccounts()).isEmpty();
    assertThat(trading.predatesReset(a, NOW.minusSeconds(1))).isTrue();
    assertThat(trading.predatesReset(a, NOW.plusSeconds(1))).isFalse();
    assertThat(
            jdbc.sql("select reset_epoch from paper_account where id = :id")
                .param("id", a)
                .query(Long.class)
                .single())
        .isEqualTo(1);
  }

  @Test
  void onlyTheChosenAccountIsTouched() {
    long a = account("one");
    long b = account("two");
    PortfolioResets r = resets();
    start(r, r.preview(false, List.of(a)), false);
    work();
    assertThat(rows("paper_order", a)).isZero();
    assertThat(rows("paper_order", b)).isEqualTo(2);
    assertThat(cash(b)).isEqualByComparingTo("154811.87");
  }

  @Test
  void aChangedRowMakesThePreviewStale() {
    long a = account("one");
    PortfolioResets r = resets();
    Preview p = r.preview(true, null);
    jdbc.sql("update paper_position set stop_price = 471 where account_id = :a")
        .param("a", a)
        .update();
    assertThatThrownBy(() -> start(r, p, true))
        .isInstanceOf(PortfolioResets.StalePreviewException.class);
    assertThat(repo.heldAccounts()).isEmpty();
  }

  @Test
  void theConfirmationMustBeTypedExactly() {
    account("one");
    PortfolioResets r = resets();
    Preview p = r.preview(true, null);
    assertThatThrownBy(
            () -> r.start(UUID.randomUUID(), true, null, p.digest(), "RESET", "why", "owner"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(p.confirmation());
    assertThat(repo.heldAccounts()).isEmpty();
  }

  @Test
  void aRepeatedRequestReturnsTheSameOperation() {
    account("one");
    PortfolioResets r = resets();
    Preview p = r.preview(true, null);
    UUID id = UUID.randomUUID();
    Operation first = r.start(id, true, null, p.digest(), p.confirmation(), "why", "owner");
    Operation again = r.start(id, true, null, p.digest(), p.confirmation(), "why", "owner");
    assertThat(again.id()).isEqualTo(first.id());
    assertThat(queued).hasSize(1);
  }

  @Test
  void rehearsalEvidenceAndClosedAccountsAreExcluded() {
    long evidence = account("rehearsal");
    long closed = account("closed");
    long open = account("open");
    jdbc.sql(
            "insert into paper_test_eligibility (account_id, purpose, granted_by, note)"
                + " values (:a, 'PAPER_TEST', 'owner', 'test')")
        .param("a", evidence)
        .update();
    jdbc.sql("update paper_account set status = 'CLOSED' where id = :a")
        .param("a", closed)
        .update();
    PortfolioResets r = resets();
    Preview p = r.preview(true, null);
    assertThat(p.accountIds()).containsExactly(open);
    assertThat(p.accounts())
        .filteredOn(x -> x.accountId() == evidence)
        .allSatisfy(x -> assertThat(x.excluded()).contains("protected"));
    assertThat(r.preview(false, List.of(evidence)).blockers()).isNotEmpty();
  }

  @Test
  void refusedWhileThePaperTestScopeIsOn() {
    long a = account("one");
    PortfolioResets r = at(NOW, dir, PaperTestScope.of(true, a, "2026-12-01", "2026-12-31"));
    Preview p = r.preview(true, null);
    assertThat(p.blockers()).anySatisfy(b -> assertThat(b).contains("OM-27"));
    assertThatThrownBy(() -> start(r, p, true))
        .isInstanceOf(PaperScopeGuard.PaperScopeRefusedException.class);
    assertThat(rows("paper_order", a)).isEqualTo(2);
  }

  @Test
  void withoutAWritableBackupNothingStarts() throws Exception {
    account("one");
    Path file = Files.writeString(dir.resolve("not-a-directory"), "x");
    PortfolioResets r = at(NOW, file, PaperTestScope.OFF);
    Preview p = r.preview(true, null);
    assertThat(p.blockers()).anySatisfy(b -> assertThat(b).contains("No backup"));
    assertThatThrownBy(() -> start(r, p, true)).isInstanceOf(IllegalStateException.class);
    assertThat(repo.heldAccounts()).isEmpty();
  }

  @Test
  void aBackupThatFailsLaterLeavesTheRowsAndCanBeReleased() throws Exception {
    long a = account("one");
    Path backups = dir.resolve("backups");
    PortfolioResets r = at(NOW, backups, PaperTestScope.OFF);
    Operation op = start(r, r.preview(true, null), true);
    Files.delete(backups);
    Files.writeString(backups, "in the way");
    work();
    op = r.operation(op.id());
    assertThat(op.status()).isEqualTo("FAILED");
    assertThat(op.phase()).isEqualTo("BACKUP");
    assertThat(op.actions()).containsExactly("retry", "release");
    assertThat(rows("paper_order", a)).isEqualTo(2);
    assertThat(cash(a)).isEqualByComparingTo("154811.87");

    Files.delete(backups);
    r.retry(op.id(), "owner");
    work();
    assertThat(r.operation(op.id()).status()).isEqualTo("AWAITING_RESUME");
    assertThat(rows("paper_order", a)).isZero();
  }

  @Test
  void aRunningPaperJobIsWaitedForAndNothingChanges() {
    long a = account("one");
    PortfolioResets r = resets();
    Operation op = start(r, r.preview(true, null), true);
    assertThat(locks.tryLock(PaperTradingJob.NAME, "job", NOW, Duration.ofMinutes(5))).isTrue();
    work();
    op = r.operation(op.id());
    assertThat(op.status()).isEqualTo("FAILED");
    assertThat(op.detail()).contains("did not stop");
    assertThat(rows("paper_order", a)).isEqualTo(2);
    r.release(op.id(), "owner");
    assertThat(repo.heldAccounts()).isEmpty();
  }

  @Test
  void everyWriterIsRefusedWhileHeld() {
    long a = account("one");
    PortfolioResets r = resets();
    start(r, r.preview(true, null), true);

    assertThatThrownBy(() -> repo.lockStatus(a)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> autonomy.setAccount(a, true, "owner", "on"))
        .isInstanceOf(RuntimeException.class);
    // Even a statement that skips the service layer.
    assertThatThrownBy(() ->
            jdbc.sql("update paper_order set status = 'APPROVED' where account_id = :a")
                .param("a", a)
                .update())
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(() ->
            jdbc.sql("update paper_account set cash = 1 where id = :a").param("a", a).update())
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(() ->
            jdbc.sql(
                    "insert into paper_equity (account_id, session_date, cash, equity, positions)"
                        + " values (:a, '2026-12-03', 1, 1, 0)")
                .param("a", a)
                .update())
        .isInstanceOf(DataAccessException.class);
    assertThat(trading.heldByReset(a)).isTrue();
  }

  @Test
  void aFailureInOneAccountRollsBackAll() {
    long a = account("one");
    long b = account("two");
    PortfolioResets r = resets();
    Operation op = start(r, r.preview(true, null), true);
    // The second account fails inside the reset transaction.
    jdbc.sql(
            "create function test_refuse_reset() returns trigger language plpgsql as"
                + " $$ begin if old.account_id = "
                + b
                + " then raise exception 'test failure'; end if; return old; end $$")
        .update();
    jdbc.sql(
            "create trigger test_refuse_reset before delete on paper_trade"
                + " for each row execute function test_refuse_reset()")
        .update();
    try {
      work();
    } finally {
      jdbc.sql("drop function test_refuse_reset() cascade").update();
    }
    op = r.operation(op.id());
    assertThat(op.status()).isEqualTo("FAILED");
    assertThat(op.resetAt()).isNull();
    assertThat(rows("paper_order", a)).isEqualTo(2);
    assertThat(cash(a)).isEqualByComparingTo("154811.87");
    assertThat(repo.heldAccounts()).containsExactlyInAnyOrder(a, b);
  }

  @Test
  void restorePutsEveryRowAndBalanceBack() {
    long a = account("one");
    PortfolioResets r = resets();
    List<Map<String, Object>> before = orders(a);
    Operation op = start(r, r.preview(true, null), true);
    work();
    assertThat(rows("paper_order", a)).isZero();

    op = r.restore(op.id(), "owner");
    assertThat(op.status()).isEqualTo("RESTORED");
    assertThat(orders(a)).isEqualTo(before);
    assertThat(rows("paper_position", a)).isEqualTo(1);
    assertThat(cash(a)).isEqualByComparingTo("154811.87");
    assertThat(repo.heldAccounts()).containsExactly(a);
    r.release(op.id(), "owner");
    assertThat(repo.heldAccounts()).isEmpty();
  }

  @Test
  void aStoppedRunnerCanBeContinuedAfterItsLeaseEnds() {
    account("one");
    PortfolioResets r = resets();
    Operation op = start(r, r.preview(true, null), true);
    queued.clear(); // the process died before it began
    assertThat(r.operation(op.id()).stopped()).isFalse();
    PortfolioResets later = at(NOW.plus(Duration.ofMinutes(30)), dir, PaperTestScope.OFF);
    assertThat(later.operation(op.id()).stopped()).isTrue();
    later.retry(op.id(), "owner");
    work();
    assertThat(later.operation(op.id()).status()).isEqualTo("AWAITING_RESUME");
  }

  @Test
  void theBackupCannotBeChanged() {
    account("one");
    PortfolioResets r = resets();
    start(r, r.preview(true, null), true);
    work();
    assertThatThrownBy(() -> jdbc.sql("update paper_reset_backup set payload = '{}'").update())
        .isInstanceOf(DataAccessException.class);
  }

  private List<Map<String, Object>> orders(long account) {
    return jdbc.sql("select * from paper_order where account_id = :a order by id")
        .param("a", account)
        .query()
        .listOfRows();
  }
}
