package com.auratrade.paperbroker;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Optional;

/**
 * An explicitly opted-in scope for the paper-trading job (OM-27 paper-test controls).
 *
 * <p>Off by default. When enabled it names exactly one paper account and one bounded window, given
 * as instants (with an offset). The date-only factory covers whole IST days. The job processes
 * nothing outside the window: no other account, no owed-history catch-up beyond it, and no
 * auto-approval, whatever the account's autonomy switch says. Invalid settings are refused at
 * startup (fail closed) rather than widened to the whole job.
 *
 * <p>{@link #identity()} names this scope exactly. A marker grant records it, so a grant made for
 * one window is not in force for another (OM-27).
 */
public record PaperTestScope(
    boolean enabled,
    long accountId,
    LocalDate from,
    LocalDate to,
    Instant startsAt,
    Instant endsAt) {

  static final ZoneId IST = ZoneId.of("Asia/Kolkata");

  /** The scope when the test is off: the job behaves as it always has. */
  public static final PaperTestScope OFF = new PaperTestScope(false, 0L, null, null, null, null);

  /** Validates the settings; throws when the scope is enabled but incomplete or inverted. */
  public PaperTestScope {
    if (enabled) {
      validate(accountId, from, to, startsAt, endsAt);
    }
  }

  private static void validate(
      long accountId, LocalDate from, LocalDate to, Instant startsAt, Instant endsAt) {
    if (accountId <= 0) {
      throw new IllegalStateException(
          "auratrade.paper-test.enabled=true needs auratrade.paper-test.account-id (> 0)");
    }
    if (from == null || to == null || startsAt == null || endsAt == null) {
      throw new IllegalStateException(
          "auratrade.paper-test.enabled=true needs auratrade.paper-test.from and .to (ISO dates),"
              + " or starts-at and ends-at (instants with an offset)");
    }
    if (to.isBefore(from)) {
      throw new IllegalStateException(
          "auratrade.paper-test.to is before auratrade.paper-test.from");
    }
    if (!endsAt.isAfter(startsAt)) {
      throw new IllegalStateException(
          "auratrade.paper-test.ends-at is not after auratrade.paper-test.starts-at");
    }
  }

  /** The scope when it is off, or built from whole IST days (inclusive). */
  public static PaperTestScope of(boolean enabled, long accountId, String from, String to) {
    return of(enabled, accountId, from, to, null, null);
  }

  /**
   * Builds the scope from its configuration strings. Blank instants mean the window is the whole
   * IST days in {@code from}..{@code to}; given instants override those days.
   */
  public static PaperTestScope of(
      boolean enabled, long accountId, String from, String to, String startsAt, String endsAt) {
    if (!enabled) {
      return OFF;
    }
    LocalDate fromDate = parse(from, "from");
    LocalDate toDate = parse(to, "to");
    Instant start = parseInstant(startsAt, "starts-at");
    Instant end = parseInstant(endsAt, "ends-at");
    if (start == null && fromDate != null) {
      start = fromDate.atStartOfDay(IST).toInstant();
    }
    if (end == null && toDate != null) {
      end = toDate.atTime(LocalTime.MAX).atZone(IST).toInstant();
    }
    if (start != null && startsAt != null && !startsAt.isBlank()) {
      fromDate = start.atZone(IST).toLocalDate();
    }
    if (end != null && endsAt != null && !endsAt.isBlank()) {
      toDate = end.atZone(IST).toLocalDate();
    }
    return new PaperTestScope(true, accountId, fromDate, toDate, start, end);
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

  private static Instant parseInstant(String value, String name) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return OffsetDateTime.parse(value.trim()).toInstant();
    } catch (java.time.format.DateTimeParseException e) {
      throw new IllegalStateException(
          "auratrade.paper-test."
              + name
              + " must be an ISO date-time with an offset (for example 2026-12-20T09:00:00+05:30): "
              + value,
          e);
    }
  }

  /** The scope's identity, recorded on every marker grant (OM-27). Empty when the scope is off. */
  public Optional<String> identity() {
    if (!enabled) {
      return Optional.empty();
    }
    return Optional.of("account=" + accountId + ";starts=" + startsAt + ";ends=" + endsAt);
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

  /** True when {@code now} is inside the instant window (inclusive), or the scope is off. */
  public boolean containsInstant(Instant now) {
    return !enabled || (!now.isBefore(startsAt) && !now.isAfter(endsAt));
  }

  /** Auto-approval is never run while the scope is on (manual approval only). */
  public boolean allowsAutoApproval() {
    return !enabled;
  }
}
