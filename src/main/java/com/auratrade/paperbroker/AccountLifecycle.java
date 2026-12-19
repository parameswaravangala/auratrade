package com.auratrade.paperbroker;

import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.autonomy.AutonomySwitches;
import com.auratrade.platform.notifications.NotificationKind;
import com.auratrade.platform.notifications.Notifications;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The lifecycle of a paper account (ADR 0079 slice 4): ACTIVE, PAUSED, CLOSING, CLOSED.
 *
 * <ul>
 *   <li>PAUSED: no new entries; exits and corporate-action reviews still run.
 *   <li>CLOSING: the paper job proposes an exit for every holding; once nothing is held and no
 *       order is open, the account becomes CLOSED.
 *   <li>CLOSED: read-only and kept; never reopened or deleted.
 * </ul>
 *
 * Any move out of ACTIVE turns the account's autonomy switch off (owner decision 2026-12-03), so a
 * person approves the exits of a closing account, and withdraws unfilled BUY orders. Every
 * transition is a {@code paper_account_event} row and an audit row; when someone other than the
 * holder pauses or closes the account, the holder is notified.
 */
public class AccountLifecycle {

  public enum Status {
    ACTIVE,
    PAUSED,
    CLOSING,
    CLOSED
  }

  /** Transitions a person may ask for. CLOSED is reached only through CLOSING. */
  private static final Map<Status, Set<Status>> ALLOWED =
      Map.of(
          Status.ACTIVE, Set.of(Status.PAUSED, Status.CLOSING),
          Status.PAUSED, Set.of(Status.ACTIVE, Status.CLOSING),
          Status.CLOSING, Set.of(Status.ACTIVE, Status.PAUSED),
          Status.CLOSED, Set.of());

  /** The actor when the paper job closes an account that has nothing left. */
  public static final String PAPER_JOB = "paper-job";

  private final PaperRepository repo;
  private final AccountAccess access;
  private final AutonomySwitches switches;
  private final Notifications notifications;
  private final AuditLog audit;
  private final TransactionTemplate tx;
  private final Clock clock;
  private final PaperTestMarkers markers;

  public AccountLifecycle(
      PaperRepository repo,
      AccountAccess access,
      AutonomySwitches switches,
      Notifications notifications,
      AuditLog audit,
      TransactionTemplate tx,
      Clock clock,
      PaperTestMarkers markers) {
    this.markers = markers;
    this.repo = repo;
    this.access = access;
    this.switches = switches;
    this.notifications = notifications;
    this.audit = audit;
    this.tx = tx;
    this.clock = clock;
  }

  /**
   * Moves the account to {@code to}.
   *
   * @param byUserId the signed-in user's id, to tell whether the holder did it themselves
   * @throws IllegalArgumentException for an unknown account or status
   * @throws IllegalStateException for a transition that is not allowed (CLOSED is final)
   */
  public PaperRepository.Account change(
      long accountId, String to, String by, Long byUserId, String note) {
    Status target = parse(to);
    String clean = note == null || note.isBlank() ? null : note.strip();
    if (clean != null && clean.length() > 500) {
      throw new IllegalArgumentException("A note is at most 500 characters.");
    }
    tx.executeWithoutResult(s -> {
      Status from =
          parse(
              repo.lockStatus(accountId)
                  .orElseThrow(
                      () -> new IllegalArgumentException("no paper account " + accountId)));
      // OM-27: pausing is the safety action and needs no marker; any other change re-checks it
      // under the account lock.
      if (target != Status.PAUSED) {
        markers.requireLocked(accountId, null);
      }
      if (from == target) {
        throw new IllegalStateException("The account is already " + from + ".");
      }
      if (!ALLOWED.get(from).contains(target)) {
        throw new IllegalStateException(
            "An account cannot go from " + from + " to " + target + ".");
      }
      Instant now = clock.instant();
      repo.setStatus(accountId, from.name(), target.name(), by, clean, now);
      audit.record(
          by,
          "ACCOUNT_STATUS_CHANGED",
          "PAPER_ACCOUNT",
          accountId,
          accountId,
          AuditLog.details("from", from, "to", target, "note", clean));
      if (target != Status.ACTIVE) {
        leaveActive(accountId, target, by);
      }
      if (target == Status.CLOSING) {
        closeIfDone(repo, audit, clock, accountId);
      }
      notifyHolder(accountId, target, by, byUserId, clean);
    });
    return repo.account(accountId).orElseThrow();
  }

  /**
   * CLOSING with nothing held and no open order becomes CLOSED, by the paper job. Called after each
   * paper session and when closing starts. Must run inside a transaction.
   *
   * @return true when the account was closed now
   */
  static boolean closeIfDone(PaperRepository repo, AuditLog audit, Clock clock, long accountId) {
    String by = PAPER_JOB;
    Optional<String> status = repo.lockStatus(accountId);
    if (status.isEmpty() || !status.get().equals(Status.CLOSING.name())) {
      return false;
    }
    if (!repo.positions(accountId).isEmpty() || repo.openOrders(accountId) > 0) {
      return false;
    }
    String note = "nothing held and no open orders";
    repo.setStatus(
        accountId, Status.CLOSING.name(), Status.CLOSED.name(), by, note, clock.instant());
    audit.record(
        by,
        "ACCOUNT_STATUS_CHANGED",
        "PAPER_ACCOUNT",
        accountId,
        accountId,
        AuditLog.details("from", Status.CLOSING, "to", Status.CLOSED, "note", note));
    return true;
  }

  private void leaveActive(long accountId, Status target, String by) {
    String why = "account " + target.name().toLowerCase(java.util.Locale.ROOT);
    var own = switches.accounts().get(accountId);
    if (own != null && own.enabled()) {
      switches.setAccount(accountId, false, by, why);
    }
    int withdrawn = repo.withdrawOpenBuys(accountId, "withdrawn: " + why);
    if (withdrawn > 0) {
      audit.record(
          by,
          "ORDERS_WITHDRAWN",
          "PAPER_ACCOUNT",
          accountId,
          accountId,
          AuditLog.details("buys", withdrawn, "reason", why));
    }
  }

  private void notifyHolder(long accountId, Status target, String by, Long byUserId, String note) {
    if (target == Status.ACTIVE) {
      return;
    }
    Optional<Long> holder = access.holder(accountId);
    if (holder.isEmpty() || holder.get().equals(byUserId)) {
      return;
    }
    String name =
        repo.account(accountId).map(PaperRepository.Account::name).orElse("#" + accountId);
    String what = target == Status.PAUSED ? "paused" : "is being closed";
    notifications.notify(
        holder.get(),
        target == Status.PAUSED ? NotificationKind.ACCOUNT_PAUSED : NotificationKind.ACCOUNT_CLOSED,
        "Account "
            + name
            + " "
            + what
            + " by "
            + by
            + (note == null ? "" : " (" + note + ")")
            + ". Its autonomy is off; open BUY orders were withdrawn.",
        "/v2/paper?account=" + accountId);
  }

  private static Status parse(String s) {
    try {
      return Status.valueOf(s == null ? "" : s.strip().toUpperCase(java.util.Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("status is one of ACTIVE, PAUSED, CLOSING, CLOSED");
    }
  }
}
