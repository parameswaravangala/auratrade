package com.auratrade.paperbroker;

import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.marketdata.UpstoxMarketDataFeedClient;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.time.MarketZones;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Records meaningful changes separately from account signals and orders. */
@Component
@ConditionalOnProperty(name = "auratrade.jobs.enabled", havingValue = "true")
final class PaperActivityJournal {
  private final TradingCalendar calendar;
  private final PaperRepository accounts;
  private final UpstoxMarketDataFeedClient feed;
  private final JobRunRepository jobs;
  private final JdbcClient jdbc;
  private final AuditLog audit;
  private final TransactionTemplate tx;
  private final Clock clock;
  private final PaperScopeGuard scopeGuard;

  PaperActivityJournal(
      TradingCalendar calendar,
      PaperRepository accounts,
      UpstoxMarketDataFeedClient feed,
      JobRunRepository jobs,
      JdbcClient jdbc,
      AuditLog audit,
      PlatformTransactionManager transactions,
      Clock clock,
      PaperScopeGuard scopeGuard) {
    this.scopeGuard = scopeGuard;
    this.calendar = calendar;
    this.accounts = accounts;
    this.feed = feed;
    this.jobs = jobs;
    this.jdbc = jdbc;
    this.audit = audit;
    this.tx = new TransactionTemplate(transactions);
    this.clock = clock;
  }

  @Scheduled(fixedDelayString = "${auratrade.jobs.paper-trading.activity-delay-ms:15000}")
  public void observe() {
    Instant now = clock.instant();
    if (!scopeGuard.inWindow(now)) {
      return; // OM-27: nothing is written outside the paper-test window
    }
    LocalDate day = now.atZone(MarketZones.IST).toLocalDate();
    if (!calendar.covers(day.getYear())
        || !calendar.isWithinSession(now)
        || calendar.isSpecialSession(day)) {
      return;
    }
    LocalDate expected = calendar.previousTradingDay(day);
    var quoteFeed = feed.status();
    var lastJob = jobs.latest(PaperTradingJob.NAME).orElse(null);
    var eligible =
        accounts.accounts().stream()
            .filter(account ->
                account.active()
                    && Set.of("ACTIVE", "CLOSING").contains(account.status())
                    && scopeGuard.includes(account.id()) // OM-27: only the scoped account
                    && (!scopeGuard.scoped() || accounts.paperTestEligible(account.id())))
            .toList();
    for (var account : eligible) {
      tx.executeWithoutResult(ignored -> {
        // OM-27: re-read under the account lock; a revocation that committed first stops this
        // write.
        if (!writable(account.id())) {
          return;
        }
        if (changed(account.id(), day, "QUOTE_FEED", quoteFeed.state(), now, true)) {
          audit.record(
              "paper-monitor",
              "PAPER_RUNTIME",
              "PAPER_ACCOUNT",
              account.id(),
              account.id(),
              AuditLog.details(
                  "kind",
                  "QUOTE_FEED",
                  "status",
                  quoteFeed.state(),
                  "lastTickAt",
                  iso(quoteFeed.lastTickAt()),
                  "session",
                  day.toString()));
        }
        if (account.startedOn().isAfter(expected)) {
          return;
        }
        boolean overdue =
            accounts
                .lastProcessed(account.id())
                .map(processed -> processed.isBefore(expected))
                .orElse(true);
        String state = overdue ? "MISSED" : "RECOVERED";
        if (changed(account.id(), day, "EVALUATION", state, now, overdue)) {
          audit.record(
              "paper-monitor",
              "PAPER_RUNTIME",
              "PAPER_ACCOUNT",
              account.id(),
              account.id(),
              AuditLog.details(
                  "kind",
                  "EVALUATION",
                  "status",
                  state,
                  "session",
                  day.toString(),
                  "dataSession",
                  expected.toString(),
                  "platformRunStatus",
                  lastJob == null ? null : lastJob.status().name()));
        }
      });
    }
  }

  boolean changed(
      long account, LocalDate day, String kind, String state, Instant now, boolean initial) {
    String statement =
        initial
            ? """
            insert into paper_activity_runtime_state (account_id, session_date, kind, state, observed_at)
            values (:account, :day, :kind, :state, :at)
            on conflict (account_id, session_date, kind) do update
              set state = excluded.state, observed_at = excluded.observed_at
            where paper_activity_runtime_state.state <> excluded.state
              and paper_activity_runtime_state.observed_at < excluded.observed_at
            """
            : """
            update paper_activity_runtime_state set state = :state, observed_at = :at
            where account_id = :account and session_date = :day and kind = :kind
              and state <> :state and observed_at < :at
            """;
    return jdbc.sql(statement)
            .param("account", account)
            .param("day", day)
            .param("kind", kind)
            .param("state", state)
            .param("at", Timestamp.from(now))
            .update()
        == 1;
  }

  private static String iso(Instant now) {
    return now == null ? null : now.toString();
  }

  /**
   * OM-27: under the account lock, the account is still ACTIVE or CLOSING and, while the scope is
   * on, is the scoped account, holds the marker, and it is inside the window. The window is read
   * from the clock after the lock is taken, not from the instant the observation started: a wait
   * for the lock can run past the window's end, and the write must not happen then.
   */
  boolean writable(long accountId) {
    var status = accounts.lockStatusEvenIfHeld(accountId).orElse(null);
    if (accounts.heldAccounts().contains(accountId)) {
      return false;
    }
    if (status == null || !Set.of("ACTIVE", "CLOSING").contains(status)) {
      return false;
    }
    if (!scopeGuard.scoped()) {
      return true;
    }
    Instant underLock = clock.instant();
    return scopeGuard.includes(accountId)
        && scopeGuard.inWindow(underLock)
        && accounts.paperTestEligible(accountId);
  }
}
