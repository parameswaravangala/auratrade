package com.auratrade.marketdata;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Date-wise counts for a longitudinal audit cohort (OM-27, 10789). Pure and I/O-free.
 *
 * <p>Four layers are kept apart on every session:
 *
 * <ul>
 *   <li><b>listed</b>: the member's listing interval covers the session. This is the identity and
 *       session denominator and does not depend on candles.
 *   <li><b>observed</b>: a listed member has a stored bar on the session. Missing bars are gaps and
 *       never shrink {@code listed}.
 *   <li><b>feature-ready</b> ({@code eligible}): listed, and every session of the trailing window
 *       ending on this session has a bar, with the whole window inside the listing interval. The
 *       window length is a synthetic test setting, not universal data eligibility.
 * </ul>
 *
 * <p>Only sessions up to and including the session under test are read, so no later listing,
 * delisting or bar can change an earlier count. Zero-eligible dates are returned explicitly;
 * nothing is back-filled or replaced to reach any fixed size. Strata are retrospective audit labels
 * only.
 */
public final class CohortEligibility {

  /** Trailing window, in sessions, that must be fully covered. A synthetic test setting. */
  public static final int TRAILING_SESSIONS = 20;

  /** The fixed longitudinal audit cohort from the approved design: 15 / 5 / 5. */
  public static final int AUDIT_COHORT_SIZE = 25;

  /** Audit stratum from the approved design. Retrospective labels only. */
  public enum Stratum {
    CONTINUING,
    CHANGED_OR_DELISTED,
    NEWLY_LISTED
  }

  /**
   * One cohort member. {@code cohortId} is the stable identity; trading symbols may change without
   * changing it. {@code barDates} are the sessions with a stored bar.
   */
  public record Member(
      String cohortId,
      Stratum stratum,
      LocalDate listedFrom,
      LocalDate listedTo,
      Set<LocalDate> barDates) {

    public Member {
      Objects.requireNonNull(cohortId, "cohortId");
      Objects.requireNonNull(stratum, "stratum");
      Objects.requireNonNull(listedFrom, "listedFrom");
      Objects.requireNonNull(listedTo, "listedTo");
      Objects.requireNonNull(barDates, "barDates");
      if (cohortId.isBlank()) {
        throw new IllegalArgumentException("cohortId must not be blank");
      }
      if (listedTo.isBefore(listedFrom)) {
        throw new IllegalArgumentException("listedTo before listedFrom for " + cohortId);
      }
      barDates = Set.copyOf(barDates);
    }
  }

  /** Counts for one session. {@code missing} is {@code listed - observed}. */
  public record DayCount(LocalDate session, int listed, int observed, int eligible) {

    public int missing() {
      return listed - observed;
    }
  }

  private CohortEligibility() {}

  /**
   * Checks the members: non-null, distinct cohort ids. Every entry point calls this, so a malformed
   * cohort fails the same way wherever it is used.
   */
  public static void validateMembers(List<Member> members) {
    Objects.requireNonNull(members, "members");
    Set<String> ids = new HashSet<>();
    for (Member m : members) {
      Objects.requireNonNull(m, "member");
      if (!ids.add(m.cohortId())) {
        throw new IllegalArgumentException("duplicate cohort id " + m.cohortId());
      }
    }
  }

  /**
   * The fixed audit boundary: exactly 25 distinct members in the 15 / 5 / 5 strata. Generic helpers
   * above do not enforce this; the audit cohort must call this instead.
   */
  public static void requireAuditCohort(List<Member> members) {
    validateMembers(members);
    if (members.size() != AUDIT_COHORT_SIZE) {
      throw new IllegalArgumentException("audit cohort needs 25 members, got " + members.size());
    }
    long continuing = members.stream().filter(m -> m.stratum() == Stratum.CONTINUING).count();
    long changed = members.stream().filter(m -> m.stratum() == Stratum.CHANGED_OR_DELISTED).count();
    long added = members.stream().filter(m -> m.stratum() == Stratum.NEWLY_LISTED).count();
    if (continuing != 15 || changed != 5 || added != 5) {
      throw new IllegalArgumentException(
          "audit cohort strata must be 15/5/5, got " + continuing + "/" + changed + "/" + added);
    }
  }

  /** Counts per session over the given sessions (strictly ascending). */
  public static List<DayCount> counts(List<LocalDate> sessions, List<Member> members) {
    requireAscending(sessions);
    validateMembers(members);
    List<DayCount> out = new ArrayList<>(sessions.size());
    for (int i = 0; i < sessions.size(); i++) {
      out.add(countAt(sessions, members, i));
    }
    return out;
  }

  /** Ids eligible on one session, sorted. Empty when none are. */
  public static List<String> eligibleOn(
      List<LocalDate> sessions, List<Member> members, LocalDate session) {
    requireAscending(sessions);
    validateMembers(members);
    int i = sessions.indexOf(session);
    if (i < 0) {
      throw new IllegalArgumentException("not a session in the list: " + session);
    }
    return members.stream()
        .filter(m -> isListed(m, session) && isEligibleAt(m, sessions, i))
        .map(Member::cohortId)
        .sorted()
        .toList();
  }

  private static DayCount countAt(List<LocalDate> sessions, List<Member> members, int i) {
    LocalDate session = sessions.get(i);
    int listed = 0;
    int observed = 0;
    int eligible = 0;
    for (Member m : members) {
      if (!isListed(m, session)) {
        continue;
      }
      listed++;
      if (m.barDates().contains(session)) {
        observed++;
      }
      if (isEligibleAt(m, sessions, i)) {
        eligible++;
      }
    }
    return new DayCount(session, listed, observed, eligible);
  }

  private static boolean isListed(Member m, LocalDate session) {
    return !session.isBefore(m.listedFrom()) && !session.isAfter(m.listedTo());
  }

  /** Reads only sessions 0..i, so later data cannot change this result. */
  private static boolean isEligibleAt(Member m, List<LocalDate> sessions, int i) {
    int start = i - (TRAILING_SESSIONS - 1);
    if (start < 0) {
      return false;
    }
    if (sessions.get(start).isBefore(m.listedFrom())) {
      return false;
    }
    for (int k = start; k <= i; k++) {
      if (!m.barDates().contains(sessions.get(k))) {
        return false;
      }
    }
    return true;
  }

  private static void requireAscending(List<LocalDate> sessions) {
    Objects.requireNonNull(sessions, "sessions");
    for (int k = 1; k < sessions.size(); k++) {
      if (!sessions.get(k).isAfter(sessions.get(k - 1))) {
        throw new IllegalArgumentException("sessions must be strictly ascending");
      }
    }
  }
}
