package com.auratrade.paperbroker;

import com.auratrade.platform.audit.AuditLog;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Grants and revokes the dedicated paper-test marker (OM-27) and re-checks it inside every scoped
 * write.
 *
 * <p>Every writer takes the account row lock ({@code select ... for update}) before it re-reads the
 * marker and the window, and the grant and the revocation take the same lock. So a revocation that
 * commits first is seen by every write that follows it, and a write that holds the lock first
 * finishes before the revocation is applied. Nothing is checked only before the lock.
 *
 * <p>Grants are refused unless the scope is on, the account is the configured one, it is ACTIVE, it
 * has no unsettled work or historical exposure, and it has never been revoked. A revoked marker is
 * terminal for the account: a new activation needs a new dedicated account.
 */
public final class PaperTestMarkers {

  private final PaperRepository repo;
  private final PaperScopeGuard guard;
  private final TransactionTemplate tx;
  private final AuditLog audit;
  private final Clock clock;

  public PaperTestMarkers(
      PaperRepository repo,
      PaperScopeGuard guard,
      TransactionTemplate tx,
      AuditLog audit,
      Clock clock) {
    this.repo = repo;
    this.guard = guard;
    this.tx = tx;
    this.audit = audit;
    this.clock = clock;
  }

  /** Admits the configured account to the paper-test scope (one transaction, audited). */
  public void grant(long accountId, String by, String note) {
    tx.executeWithoutResult(s -> {
      PaperTestScope scope = guard.scope();
      if (!scope.enabled()) {
        throw new IllegalStateException(
            "the paper-test scope is off; no account can be granted (OM-27)");
      }
      if (scope.accountId() != accountId) {
        throw new IllegalStateException(
            "account " + accountId + " is not the configured paper-test account (OM-27)");
      }
      String status =
          repo.lockStatus(accountId)
              .orElseThrow(() -> new IllegalArgumentException("no paper account " + accountId));
      if (!"ACTIVE".equals(status)) {
        throw new IllegalStateException(
            "the account is " + status + "; only an ACTIVE account can be granted (OM-27)");
      }
      if (repo.paperTestRevoked(accountId)) {
        throw new IllegalStateException(
            "the marker was revoked for this account; a revoked scope is not re-granted"
                + " without a new dedicated account (OM-27)");
      }
      if (!scope.containsInstant(clock.instant())) {
        throw new IllegalStateException(
            "the paper-test window is not open now; a grant is only made inside it (OM-27)");
      }
      if (repo.paperTestEligible(accountId)) {
        throw new IllegalStateException("the account already holds the marker (OM-27)");
      }
      if (repo.paperTestGrantInForceAnyScope(accountId)) {
        throw new IllegalStateException(
            "a grant for another scope is still in force; revoke it before granting this one"
                + " (OM-27)");
      }
      if (repo.unsettledWork(accountId) > 0) {
        throw new IllegalStateException(
            "the account has orders awaiting a decision or fill, or open positions; settle"
                + " them before the grant (OM-27)");
      }
      if (!repo.historicalExposure(accountId).isEmpty()) {
        throw new IllegalStateException(
            "the account holds exposure outside the live master; resolve it before the grant"
                + " (OM-27)");
      }
      repo.grantPaperTest(accountId, by, note);
      audit.record(
          by, "PAPER_TEST_GRANTED", "paper_account", accountId, accountId, Map.of("note", note));
    });
  }

  /** Revokes the marker, which is also the abort (one transaction, audited). */
  public void revoke(long accountId, String by, String note) {
    // Only the configured account can be revoked while the scope is on. This needs no database
    // read, so it is checked first.
    if (guard.scoped() && guard.scope().accountId() != accountId) {
      throw new IllegalStateException(
          "account " + accountId + " is not the configured paper-test account (OM-27)");
    }
    tx.executeWithoutResult(s -> {
      // Also while a reset holds the account: the abort must always work.
      repo.lockStatusEvenIfHeld(accountId)
          .orElseThrow(() -> new IllegalArgumentException("no paper account " + accountId));
      // Only a marker in force can be revoked. A revocation that does nothing is refused, so no
      // ungranted account is ever barred, and a repeated revocation writes no second row. The
      // window is not checked: revoking after the window has ended is the safety abort and must
      // always work.
      if (!repo.paperTestGrantInForceAnyScope(accountId)) {
        throw new IllegalStateException(
            "no paper-test marker is in force for account "
                + accountId
                + "; nothing to revoke (OM-27)");
      }
      repo.revokePaperTest(accountId, by, note);
      audit.record(
          by, "PAPER_TEST_REVOKED", "paper_account", accountId, accountId, Map.of("note", note));
    });
  }

  /**
   * Runs {@code write} in one transaction, after the scope re-check under the account lock. Use it
   * for a write that has no transaction of its own.
   */
  public <T> T guarded(long accountId, java.util.function.Supplier<T> write) {
    return tx.execute(s -> {
      requireLocked(accountId, null);
      return write.get();
    });
  }

  /**
   * Re-checks the scope for a write, after the account row lock. Call it inside the write's
   * transaction, before any effect. A no-op while the scope is off.
   *
   * @param session the session the write concerns, or null for a decision or change at {@code now}
   */
  public void requireLocked(long accountId, LocalDate session) {
    if (!guard.scoped()) {
      return;
    }
    repo.lockStatus(accountId)
        .orElseThrow(() ->
            new PaperScopeGuard.PaperScopeRefusedException(
                "account " + accountId + " does not exist (OM-27)"));
    guard.checkSession(accountId, session, clock.instant());
    if (!repo.paperTestEligible(accountId)) {
      throw new PaperScopeGuard.PaperScopeRefusedException(
          "account " + accountId + " has no paper-test eligibility marker (OM-27)");
    }
  }
}
