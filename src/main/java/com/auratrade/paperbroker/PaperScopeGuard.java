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

  /** True while the paper-test scope is on. */
  public boolean scoped() {
    return scope.enabled();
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
