package com.auratrade.paperbroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.PostgresIntegrationTest;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.notifications.Notifications;
import com.auratrade.platform.time.MarketZones;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** ADR 0085: a reset archives the account's record, empties it and starts it again. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class AccountResetIT extends PostgresIntegrationTest {

  @Autowired JdbcClient jdbc;
  @Autowired PaperRepository repo;
  @Autowired JobRunRepository locks;
  @Autowired TradingCalendar calendar;
  @Autowired AccountAccess access;
  @Autowired Notifications notifications;
  @Autowired PlatformTransactionManager transactions;

  private LocalDate session; // a trading day
  private LocalDate saturday;
  private long instrument;

  private AccountReset at(Instant now) {
    Clock clock = Clock.fixed(now, ZoneOffset.UTC);
    return new AccountReset(
        jdbc,
        repo,
        locks,
        calendar,
        access,
        notifications,
        new AuditLog(jdbc, clock),
        new TransactionTemplate(transactions),
        clock);
  }

  private static Instant ist(LocalDate date, int hour) {
    return date.atTime(LocalTime.of(hour, 0)).atZone(MarketZones.IST).toInstant();
  }

  @BeforeEach
  void setUp() {
    jdbc.sql(
            "truncate paper_review, paper_equity, paper_signal_snapshot, paper_trade,"
                + " paper_position, paper_order, paper_account_settings, paper_account_event,"
                + " strategy_lifecycle_event, strategy_lifecycle, autonomy_switch_event,"
                + " paper_account_autonomy, watchlist_item, watchlist, paper_account,"
                + " instrument_alias, instrument_provider_key, instrument restart identity cascade")
        .update();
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
    var december =
        calendar.tradingDaysBetween(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));
    session = december.get(2);
    saturday = LocalDate.of(2026, 12, 5);
  }

  private long account(String name, String status) {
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
    if (!status.equals("ACTIVE")) {
      jdbc.sql("update paper_account set status = :s where id = :id")
          .param("s", status)
          .param("id", id)
          .update();
    }
    jdbc.sql(
            """
            insert into paper_order (account_id, instrument_id, symbol, side, quantity, reason,
                signal_date, fill_date, status, created_at)
            values (:a, :i, 'ACME', 'BUY', 100, 'ENTRY', '2026-11-26', '2026-11-27', 'FILLED', now()),
                   (:a, :i, 'ACME', 'BUY', 50, 'ENTRY', '2026-12-03', '2026-12-04', 'APPROVED', now())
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

  // paper_account_reset is append-only and never truncated, so other tests leave resets under the
  // same reused account ids; assertions pick this test's reset by id.
  @Test
  void aResetArchivesTheRecordEmptiesTheAccountAndStartsItAgain() {
    long a = account("one", "ACTIVE");
    long other = account("two", "ACTIVE");

    var r = at(ist(saturday, 10)).reset(a, "fresh start", "owner", null);

    assertThat(r.startedOn()).isEqualTo(calendar.nextTradingDay(saturday));
    assertThat(r.previousStartedOn()).isEqualTo(LocalDate.of(2026, 11, 26));
    assertThat(r.previousCash()).isEqualByComparingTo("154811.87");
    assertThat(r.cash()).isEqualByComparingTo("1000000");
    assertThat(r.removed())
        .containsEntry("paper_order", 2)
        .containsEntry("paper_position", 1)
        .containsEntry("paper_trade", 1)
        .containsEntry("paper_equity", 2);
    for (String table : AccountReset.TABLES) {
      assertThat(rows(table, a)).as(table).isZero();
    }
    assertThat(rows("paper_order", other)).isEqualTo(2);
    assertThat(rows("paper_position", other)).isEqualTo(1);

    var account = repo.account(a).orElseThrow();
    assertThat(account.cash()).isEqualByComparingTo("1000000");
    assertThat(account.startedOn()).isEqualTo(r.startedOn());
    assertThat(repo.lastProcessed(a)).isEmpty();

    int archived =
        jdbc.sql(
                """
                select jsonb_array_length(archive->'orders') + jsonb_array_length(archive->'positions')
                     + jsonb_array_length(archive->'trades') + jsonb_array_length(archive->'equity')
                from paper_account_reset where id = :id
                """)
            .param("id", r.id())
            .query(Integer.class)
            .single();
    assertThat(archived).isEqualTo(6);
    String symbol =
        jdbc.sql(
                "select archive->'positions'->0->>'symbol' from paper_account_reset where id = :id")
            .param("id", r.id())
            .query(String.class)
            .single();
    assertThat(symbol).isEqualTo("ACME");

    assertThat(
            jdbc.sql(
                    "select count(*) from audit_event where action = 'ACCOUNT_RESET'"
                        + " and account_id = :a and details->>'reset' = :id")
                .param("a", a)
                .param("id", String.valueOf(r.id()))
                .query(Integer.class)
                .single())
        .isEqualTo(1);
    assertThat(at(ist(saturday, 10)).resets(a))
        .filteredOn(x -> x.id() == r.id())
        .singleElement()
        .satisfies(x -> {
          assertThat(x.reason()).isEqualTo("fresh start");
          assertThat(x.removed()).containsEntry("paper_order", 2);
        });
  }

  @Test
  void onATradingDayTheAccountStartsWithThatSession() {
    long a = account("one", "PAUSED");
    var r = at(ist(session, 19)).reset(a, "fresh start", "owner", null);
    assertThat(r.startedOn()).isEqualTo(session);
    assertThat(repo.account(a).orElseThrow().status()).isEqualTo("PAUSED");
  }

  @Test
  void theArchiveCannotBeChangedOrDeleted() {
    long a = account("one", "ACTIVE");
    var r = at(ist(saturday, 10)).reset(a, "fresh start", "owner", null);
    assertThatThrownBy(() ->
            jdbc.sql("update paper_account_reset set reason = 'x' where id = :id")
                .param("id", r.id())
                .update())
        .hasMessageContaining("append-only");
    assertThatThrownBy(() ->
            jdbc.sql("delete from paper_account_reset where id = :id").param("id", r.id()).update())
        .hasMessageContaining("append-only");
  }

  @Test
  void closingAndClosedAccountsAreRefusedAndNothingChanges() {
    long closing = account("one", "CLOSING");
    long closed = account("two", "CLOSED");
    assertThatThrownBy(() -> at(ist(saturday, 10)).reset(closing, "x", "owner", null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("CLOSING");
    assertThatThrownBy(() -> at(ist(saturday, 10)).reset(closed, "x", "owner", null))
        .isInstanceOf(IllegalStateException.class);
    assertThat(rows("paper_order", closing)).isEqualTo(2);
  }

  @Test
  void aReasonIsRequired() {
    long a = account("one", "ACTIVE");
    assertThatThrownBy(() -> at(ist(saturday, 10)).reset(a, "  ", "owner", null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> at(ist(saturday, 10)).reset(999, "x", "owner", null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aResetWaitsForTheRunningPaperJob() {
    long a = account("one", "ACTIVE");
    Instant now = ist(saturday, 10);
    assertThat(locks.tryLock(PaperTradingJob.NAME, "job-host", now, Duration.ofMinutes(5)))
        .isTrue();

    assertThatThrownBy(() -> at(now).reset(a, "x", "owner", null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("paper job is running");
    assertThat(rows("paper_order", a)).isEqualTo(2);

    locks.unlock(PaperTradingJob.NAME, "job-host", now);
    assertThat(at(now.plusSeconds(1)).reset(a, "x", "owner", null).cash())
        .isEqualByComparingTo("1000000");
    // The reset released the lease, so the job can run straight after.
    assertThat(
            locks.tryLock(
                PaperTradingJob.NAME, "job-host", now.plusSeconds(2), Duration.ofMinutes(5)))
        .isTrue();
    locks.unlock(PaperTradingJob.NAME, "job-host", now.plusSeconds(2));
  }
}
