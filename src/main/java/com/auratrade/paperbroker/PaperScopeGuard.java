package com.auratrade.paperbroker;

/**
 * Refuses paper changes that the opt-in paper-test scope (OM-27, {@link PaperTestScope}) does not
 * allow. While the scope is off every check passes, so normal operation is unchanged.
 *
 * <p>Safety-reducing actions are never refused here: pausing an account and turning autonomy off
 * always work, so the owner can always stop the test.
 */
public final class PaperScopeGuard {

  private final PaperTestScope scope;

  public PaperScopeGuard(PaperTestScope scope) {
    this.scope = scope;
  }

  /** Refuses {@code action} for every account while the scope is on (account-wide actions). */
  public void refuseWhileScoped(String action) {
    if (scope.enabled()) {
      throw new PaperScopeRefusedException(
          action + " is refused while the paper-test scope is on (OM-27)");
    }
  }

  /** Refuses {@code action} for an account outside the scope while the scope is on. */
  public void refuseOutsideScope(long accountId, String action) {
    if (!scope.includes(accountId)) {
      throw new PaperScopeRefusedException(
          action + " for account " + accountId + " is outside the paper-test scope (OM-27)");
    }
  }

  /**
   * Refuses {@code action} for an account outside the scope, and, while the scope is on, for an
   * in-scope account that lacks the dedicated eligibility marker (OM-27). {@code eligible} is read
   * only while the scope is on, so normal operation makes no extra database read.
   */
  public void refuseOutsideScope(
      long accountId, java.util.function.BooleanSupplier eligible, String action) {
    refuseOutsideScope(accountId, action);
    if (scope.enabled() && !eligible.getAsBoolean()) {
      throw new PaperScopeRefusedException(
          action + " for account " + accountId + " has no paper-test eligibility marker (OM-27)");
    }
  }

  /**
   * Refuses paper work the scope does not allow at {@code now} (OM-27): an account outside the
   * scope, a session outside the window (when given), and any time after the window's last day in
   * IST. Called at the service boundary, so direct service calls are checked as well as HTTP.
   */
  public void checkSession(long accountId, java.time.LocalDate session, java.time.Instant now) {
    if (!scope.enabled()) {
      return;
    }
    refuseOutsideScope(accountId, "paper work");
    checkWindow(now);
    if (session != null && (session.isBefore(scope.from()) || session.isAfter(scope.to()))) {
      throw new PaperScopeRefusedException(
          "session " + session + " is outside the paper-test window (OM-27)");
    }
  }

  /**
   * Refuses a decision under the scope (OM-27): the window must be open, the account must be the
   * scoped one, and an autonomous decision is never allowed while the scope is on.
   */
  public void checkDecision(long accountId, String actor, java.time.Instant now) {
    if (!scope.enabled()) {
      return;
    }
    checkSession(accountId, null, now);
    if ("autonomous".equals(actor)) {
      throw new PaperScopeRefusedException(
          "an autonomous decision is not allowed while the paper-test scope is on (OM-27)");
    }
  }

  /** True when the scope is off, or {@code now} falls inside the window (IST, inclusive). */
  public boolean inWindow(java.time.Instant now) {
    if (!scope.enabled()) {
      return true;
    }
    java.time.LocalDate today = now.atZone(IST).toLocalDate();
    return !today.isBefore(scope.from()) && !today.isAfter(scope.to());
  }

  private void checkWindow(java.time.Instant now) {
    java.time.LocalDate today = now.atZone(IST).toLocalDate();
    if (today.isBefore(scope.from())) {
      throw new PaperScopeRefusedException("the paper-test window has not started (OM-27)");
    }
    if (today.isAfter(scope.to())) {
      throw new PaperScopeRefusedException("the paper-test window has ended (OM-27)");
    }
  }

  private static final java.time.ZoneId IST = java.time.ZoneId.of("Asia/Kolkata");

  /** True while the paper-test scope is on. */
  public boolean scoped() {
    return scope.enabled();
  }

  /** The configured scope (OM-27): the grant path checks the account against it. */
  public PaperTestScope scope() {
    return scope;
  }

  /** True when the account may be processed by the scoped job (or the scope is off). */
  public boolean includes(long accountId) {
    return scope.includes(accountId);
  }

  /** Refused by a paper-test scope guard; an {@link IllegalStateException} so it maps to 409. */
  public static final class PaperScopeRefusedException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    PaperScopeRefusedException(String message) {
      super(message);
    }
  }
}
