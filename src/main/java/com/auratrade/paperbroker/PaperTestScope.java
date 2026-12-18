package com.auratrade.paperbroker;

import java.time.LocalDate;
import java.util.Optional;

/**
 * An explicitly opted-in scope for the paper-trading job (OM-27 paper-test controls).
 *
 * <p>Off by default. When enabled it names exactly one paper account and one bounded session
 * window, and the job processes nothing outside them: no other account, no owed-history catch-up
 * beyond the window, and no auto-approval, whatever the account's autonomy switch says. Invalid
 * settings are refused at startup (fail closed) rather than widened to the whole job.
 */
public record PaperTestScope(boolean enabled, long accountId, LocalDate from, LocalDate to) {

  /** The scope when the test is off: the job behaves as it always has. */
  public static final PaperTestScope OFF = new PaperTestScope(false, 0L, null, null);

  /** Validates the settings; throws when the scope is enabled but incomplete or inverted. */
  public PaperTestScope {
    if (enabled) {
      validate(accountId, from, to);
    }
  }

  private static void validate(long accountId, LocalDate from, LocalDate to) {
    if (accountId <= 0) {
      throw new IllegalStateException(
          "auratrade.paper-test.enabled=true needs auratrade.paper-test.account-id (> 0)");
    }
    if (from == null || to == null) {
      throw new IllegalStateException(
          "auratrade.paper-test.enabled=true needs auratrade.paper-test.from and .to (ISO dates)");
    }
    if (to.isBefore(from)) {
      throw new IllegalStateException(
          "auratrade.paper-test.to is before auratrade.paper-test.from");
    }
  }

  /** Builds the scope from its configuration strings; blank dates mean not set. */
  public static PaperTestScope of(boolean enabled, long accountId, String from, String to) {
    if (!enabled) {
      return OFF;
    }
    return new PaperTestScope(true, accountId, parse(from, "from"), parse(to, "to"));
  }

  private static LocalDate parse(String value, String name) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return LocalDate.parse(value.trim());
    } catch (java.time.format.DateTimeParseException e) {
      throw new IllegalStateException(
          "auratrade.paper-test." + name + " must be an ISO date (yyyy-MM-dd): " + value, e);
    }
  }

  /** True when this account may be processed by the job at all. */
  public boolean includes(long candidateAccountId) {
    return !enabled || candidateAccountId == accountId;
  }

  /**
   * Narrows the job's own window to the scope. Returns empty when nothing of the window lies inside
   * the scope, so the job does nothing rather than widening.
   */
  public Optional<LocalDate[]> restrict(LocalDate windowFrom, LocalDate windowTo) {
    if (!enabled) {
      return Optional.of(new LocalDate[] {windowFrom, windowTo});
    }
    LocalDate start = windowFrom.isAfter(from) ? windowFrom : from;
    LocalDate end = windowTo.isBefore(to) ? windowTo : to;
    if (start.isAfter(end)) {
      return Optional.empty();
    }
    return Optional.of(new LocalDate[] {start, end});
  }

  /**
   * True when the whole requested window lies inside the scope. The job refuses any other window
   * before it touches the calendar or the database, rather than silently narrowing it.
   */
  public boolean covers(LocalDate requestedFrom, LocalDate requestedTo) {
    return !enabled || (!requestedFrom.isBefore(from) && !requestedTo.isAfter(to));
  }

  /** Auto-approval is never run while the scope is on (manual approval only). */
  public boolean allowsAutoApproval() {
    return !enabled;
  }
}
