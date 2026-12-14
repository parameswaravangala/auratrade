package com.auratrade.marketdata;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Date-wise eligibility for a fixed longitudinal audit cohort (OM-27, 10789). Pure and I/O-free.
 *
 * <p>Two layers are kept apart. <em>Listed</em> is the identity and session denominator: the
 * member's listing interval covers the session, independent of candle availability.
 * <em>Eligible</em> additionally requires a bar on every session of the trailing window ending on
 * that session, with the whole window inside the listing interval. A missing bar is a gap: it never
 * removes a member from the listed denominator. A gap ages out exactly when it leaves the window.
 *
 * <p>Zero-eligible dates are returned explicitly; nothing is back-filled or replaced to reach any
 * fixed size. Strata are retrospective audit labels and never enter a decision.
 */
public final class CohortEligibility {

  /** Trailing window, in sessions, that must be fully covered. A synthetic test setting. */
  public static final int TRAILING_SESSIONS = 20;

  /** Audit stratum from the approved design (15 / 5 / 5). Retrospective labels only. */
  public enum Stratum {
    CONTINUING,
    CHANGED_OR_DELISTED,
    NEWLY_LISTED
  }

  /**
   * One cohort member. {@code cohortId} is the stable identity; trading symbols may change without
   * changing it. {@code barDates} are the sessions with a stored bar; a missing bar is a gap.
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
      if (cohortId.isBlank()) {
        throw new IllegalArgumentException("cohortId must not be blank");
      }
      if (listedTo.isBefore(listedFrom)) {
        throw new IllegalArgumentException("listedTo before listedFrom for " + cohortId);
      }
      barDates = Set.copyOf(barDates);
    }
  }

  /** Denominators for one session. */
  public record DayCount(LocalDate session, int listed, int eligible) {}

  private CohortEligibility() {}

  /**
   * Per-session counts over the given sessions (sorted, unique). Throws on duplicate cohort ids or
   * on a session list that is unsorted or repeats a date, because either would silently change the
   * denominator.
   */
  public static List<DayCount> counts(List<LocalDate> sessions, List<Member> members) {
    requireSortedUnique(sessions);
    Set<String> ids = new HashSet<>();
    for (Member m : members) {
      if (!ids.add(m.cohortId())) {
        throw new IllegalArgumentException("duplicate cohort id " + m.cohortId());
      }
    }
    Map<LocalDate, Integer> index = new HashMap<>();
    for (int i = 0; i < sessions.size(); i++) {
      index.put(sessions.get(i), i);
    }
    List<DayCount> out = new ArrayList<>(sessions.size());
    for (int i = 0; i < sessions.size(); i++) {
      LocalDate session = sessions.get(i);
      int listed = 0;
      int eligible = 0;
      for (Member m : members) {
        if (isListed(m, session)) {
          listed++;
          if (isEligibleAt(m, sessions, i, index)) {
            eligible++;
          }
        }
      }
      out.add(new DayCount(session, listed, eligible));
    }
    return out;
  }

  /** Ids eligible on one session, sorted. Empty when none are. */
  public static List<String> eligibleOn(
      List<LocalDate> sessions, List<Member> members, LocalDate session) {
    requireSortedUnique(sessions);
    int i = sessions.indexOf(session);
    if (i < 0) {
      throw new IllegalArgumentException("not a session in the list: " + session);
    }
    Map<LocalDate, Integer> index = new HashMap<>();
    for (int k = 0; k < sessions.size(); k++) {
      index.put(sessions.get(k), k);
    }
    return members.stream()
        .filter(m -> isListed(m, session) && isEligibleAt(m, sessions, i, index))
        .map(Member::cohortId)
        .sorted()
        .toList();
  }

  private static boolean isListed(Member m, LocalDate session) {
    return !session.isBefore(m.listedFrom()) && !session.isAfter(m.listedTo());
  }

  private static boolean isEligibleAt(
      Member m, List<LocalDate> sessions, int i, Map<LocalDate, Integer> index) {
    int start = i - (TRAILING_SESSIONS - 1);
    if (start < 0) {
      return false;
    }
    // Whole window inside the listing interval: no synthetic history before listing.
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

  private static void requireSortedUnique(List<LocalDate> sessions) {
    for (int k = 1; k < sessions.size(); k++) {
      if (!sessions.get(k).isAfter(sessions.get(k - 1))) {
        throw new IllegalArgumentException("sessions must be strictly ascending");
      }
    }
  }
}
