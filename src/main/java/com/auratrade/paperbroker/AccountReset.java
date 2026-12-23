package com.auratrade.paperbroker;

import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.notifications.NotificationKind;
import com.auratrade.platform.notifications.Notifications;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Resets a paper account's portfolio (ADR 0085). Owners only. In one transaction:
 *
 * <ul>
 *   <li>the account's orders, positions, trades, equity, corporate-action reviews and signal
 *       snapshots are copied as JSON into an append-only {@code paper_account_reset} row;
 *   <li>they are removed from the live tables, so every existing read sees an empty account;
 *   <li>cash goes back to the initial capital, and the account starts again on {@link #startFor}.
 * </ul>
 *
 * Kept as they are: name, holder, settings versions, autonomy switches, watchlist, status events
 * and the audit log. The go-live clock restarts because it counts from the start date. Only ACTIVE
 * and PAUSED accounts can be reset. The paper job's lease is taken for the reset, so a reset never
 * runs while the job is booking a session.
 */
public class AccountReset {

  /** One stored reset, without the archive. */
  public record Reset(
      long id,
      long accountId,
      Instant resetAt,
      String resetBy,
      String reason,
      LocalDate previousStartedOn,
      LocalDate startedOn,
      BigDecimal previousCash,
      BigDecimal cash,
      Map<String, Integer> removed) {}

  static final Duration LEASE = Duration.ofMinutes(2);
  static final List<String> TABLES =
      List.of(
          "paper_signal_snapshot",
          "paper_review",
          "paper_trade",
          "paper_position",
          "paper_order",
          "paper_equity");

  private final JdbcClient jdbc;
  private final PaperRepository repo;
  private final JobRunRepository locks;
  private final TradingCalendar calendar;
  private final AccountAccess access;
  private final Notifications notifications;
  private final AuditLog audit;
  private final TransactionTemplate tx;
  private final Clock clock;

  public AccountReset(
      JdbcClient jdbc,
      PaperRepository repo,
      JobRunRepository locks,
      TradingCalendar calendar,
      AccountAccess access,
      Notifications notifications,
      AuditLog audit,
      TransactionTemplate tx,
      Clock clock) {
    this.jdbc = jdbc;
    this.repo = repo;
    this.locks = locks;
    this.calendar = calendar;
    this.access = access;
    this.notifications = notifications;
    this.audit = audit;
    this.tx = tx;
    this.clock = clock;
  }

  /**
   * The first session after a reset made on {@code today} (IST): today if it is a trading day,
   * otherwise the next one. The paper job books a session only after its end-of-day data is in, so
   * the new start is never a session whose result the account has already seen.
   */
  static LocalDate startFor(LocalDate today, TradingCalendar calendar) {
    return calendar.isTradingDay(today) ? today : calendar.nextTradingDay(today);
  }

  /**
   * @throws IllegalArgumentException for an unknown account or a missing or long reason
   * @throws IllegalStateException when the account is CLOSING or CLOSED, or the paper job is
   *     running
   */
  public Reset reset(long accountId, String reason, String by, Long byUserId) {
    String why = reason == null ? "" : reason.strip();
    if (why.isEmpty()) {
      throw new IllegalArgumentException("Give a reason for the reset.");
    }
    if (why.length() > 500) {
      throw new IllegalArgumentException("A reason is at most 500 characters.");
    }
    String owner = "account-reset-" + UUID.randomUUID();
    if (!locks.tryLock(PaperTradingJob.NAME, owner, clock.instant(), LEASE)) {
      throw new IllegalStateException(
          "The paper job is running. Try the reset again in a minute or two.");
    }
    try {
      Reset done = tx.execute(s -> resetInTx(accountId, why, by));
      notifyHolder(done, byUserId);
      return done;
    } finally {
      locks.unlock(PaperTradingJob.NAME, owner, clock.instant());
    }
  }

  private Reset resetInTx(long accountId, String why, String by) {
    repo.lockStatus(accountId); // refuses an account held by a reset operation (ADR 0090)
    return archiveAndClear(accountId, why, by);
  }

  /**
   * The reset itself, in the caller's transaction and for one account. Used directly by {@link
   * PortfolioResets}, whose operation holds the account.
   */
  Reset archiveAndClear(long accountId, String why, String by) {
    String status =
        repo.lockStatusEvenIfHeld(accountId)
            .orElseThrow(() -> new IllegalArgumentException("no paper account " + accountId));
    if (!status.equals("ACTIVE") && !status.equals("PAUSED")) {
      throw new IllegalStateException(
          "Only an ACTIVE or PAUSED account can be reset; this one is " + status + ".");
    }
    PaperRepository.Account a = repo.account(accountId).orElseThrow();
    Instant now = clock.instant();
    LocalDate start = startFor(LocalDate.ofInstant(now, MarketZones.IST), calendar);

    Map<String, Integer> removed = new java.util.LinkedHashMap<>();
    for (String table : TABLES) {
      removed.put(table, count(table, accountId));
    }
    long id =
        jdbc.sql(
                """
                insert into paper_account_reset (account_id, reset_at, reset_by, reason,
                    previous_started_on, started_on, previous_cash, cash, summary, archive)
                select :account, :at, :by, :reason, :prevStart, :start, :prevCash, :cash,
                    cast(:summary as jsonb),
                    jsonb_build_object(
                      'orders', (select coalesce(jsonb_agg(to_jsonb(t) order by t.id), '[]')
                                 from paper_order t where t.account_id = :account),
                      'positions', (select coalesce(jsonb_agg(to_jsonb(t) order by t.entry_date,
                                        t.symbol), '[]')
                                    from paper_position t where t.account_id = :account),
                      'trades', (select coalesce(jsonb_agg(to_jsonb(t) order by t.id), '[]')
                                 from paper_trade t where t.account_id = :account),
                      'equity', (select coalesce(jsonb_agg(to_jsonb(t) order by t.session_date),
                                     '[]')
                                 from paper_equity t where t.account_id = :account),
                      'reviews', (select coalesce(jsonb_agg(to_jsonb(t) order by t.id), '[]')
                                  from paper_review t where t.account_id = :account),
                      'signalSnapshots', (select coalesce(jsonb_agg(to_jsonb(t)
                                              order by t.paper_order_id), '[]')
                                          from paper_signal_snapshot t
                                          where t.account_id = :account),
                      'strategyAuthorizations', (
                        select coalesce(jsonb_agg(to_jsonb(p) order by p.entry_order_id), '[]')
                        from paper_strategy_authorization p
                        join paper_order o on o.id = p.entry_order_id
                        where o.account_id = :account
                      ),
                      'strategyExits', (
                        select coalesce(jsonb_agg(to_jsonb(e)
                          order by e.trigger_at, e.entry_order_id, e.rule_key), '[]')
                        from paper_strategy_exit e
                        join paper_order o on o.id = e.entry_order_id
                        where o.account_id = :account
                      ))
                returning id
                """)
            .param("account", accountId)
            .param("at", java.sql.Timestamp.from(now))
            .param("by", by)
            .param("reason", why)
            .param("prevStart", a.startedOn())
            .param("start", start)
            .param("prevCash", a.cash())
            .param("cash", a.initialCapital())
            .param("summary", summaryJson(removed))
            .query(Long.class)
            .single();
    // What the activity journal last saw. It is derived state, rebuilt from the next observation.
    jdbc.sql("delete from paper_activity_runtime_state where account_id = :account")
        .param("account", accountId)
        .update();
    for (String table : TABLES) {
      jdbc.sql("delete from " + table + " where account_id = :account")
          .param("account", accountId)
          .update();
    }
    jdbc.sql(
            """
            update paper_account set cash = initial_capital, started_on = :start,
                reset_epoch = reset_epoch + 1, last_reset_at = :now
            where id = :id
            """)
        .param("start", start)
        .param("now", java.sql.Timestamp.from(now))
        .param("id", accountId)
        .update();
    audit.record(
        by,
        "ACCOUNT_RESET",
        "PAPER_ACCOUNT",
        accountId,
        accountId,
        AuditLog.details(
            "reset",
            id,
            "reason",
            why,
            "startedOn",
            start,
            "previousStartedOn",
            a.startedOn(),
            "previousCash",
            a.cash(),
            "removed",
            removed));
    return new Reset(
        id,
        accountId,
        now,
        by,
        why,
        a.startedOn(),
        start,
        a.cash(),
        a.initialCapital(),
        Map.copyOf(removed));
  }

  /** Resets of one account, newest first, without the archived rows. */
  public List<Reset> resets(long accountId) {
    return jdbc
        .sql(
            """
            select id, account_id, reset_at, reset_by, reason, previous_started_on, started_on,
                   previous_cash, cash
            from paper_account_reset where account_id = :account order by reset_at desc, id desc
            """)
        .param("account", accountId)
        .query((rs, n) ->
            new Reset(
                rs.getLong(1),
                rs.getLong(2),
                rs.getTimestamp(3).toInstant(),
                rs.getString(4),
                rs.getString(5),
                rs.getObject(6, LocalDate.class),
                rs.getObject(7, LocalDate.class),
                rs.getBigDecimal(8),
                rs.getBigDecimal(9),
                Map.of()))
        .list()
        .stream()
        .map(r ->
            new Reset(
                r.id(),
                r.accountId(),
                r.resetAt(),
                r.resetBy(),
                r.reason(),
                r.previousStartedOn(),
                r.startedOn(),
                r.previousCash(),
                r.cash(),
                removedCounts(r.id())))
        .toList();
  }

  private int count(String table, long accountId) {
    return jdbc.sql("select count(*) from " + table + " where account_id = :account")
        .param("account", accountId)
        .query(Integer.class)
        .single();
  }

  private static String summaryJson(Map<String, Integer> removed) {
    StringBuilder b = new StringBuilder("{");
    removed.forEach((k, v) -> {
      if (b.length() > 1) {
        b.append(',');
      }
      b.append('"').append(k).append("\":").append(v);
    });
    return b.append('}').toString();
  }

  private Map<String, Integer> removedCounts(long resetId) {
    Map<String, Integer> out = new java.util.LinkedHashMap<>();
    jdbc.sql(
            """
            select e.key, e.value::int from paper_account_reset r, jsonb_each_text(r.summary) e
            where r.id = :id
            """)
        .param("id", resetId)
        .query((rs, n) -> out.put(rs.getString(1), rs.getInt(2)))
        .list();
    return out;
  }

  void notifyHolder(Reset r, Long byUserId) {
    Optional<Long> holder = access.holder(r.accountId());
    if (holder.isEmpty() || holder.get().equals(byUserId)) {
      return;
    }
    String name =
        repo.account(r.accountId()).map(PaperRepository.Account::name).orElse("#" + r.accountId());
    notifications.notify(
        holder.get(),
        NotificationKind.ACCOUNT_RESET,
        "Account "
            + name
            + " was reset by "
            + r.resetBy()
            + " ("
            + r.reason()
            + "). It starts again on "
            + r.startedOn()
            + " with "
            + r.cash().toPlainString()
            + " in cash; the old record is archived.",
        "/v2/paper?account=" + r.accountId());
  }
}
