package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.marketdata.CohortEligibility.DayCount;
import com.auratrade.marketdata.CohortEligibility.Member;
import com.auratrade.marketdata.CohortEligibility.Stratum;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Synthetic cohort tests (OM-27, 10789 and 10791). No source data. */
class CohortEligibilityTest {

  private static final LocalDate START = LocalDate.of(2014, 1, 1);

  /** Consecutive synthetic sessions for rules that do not need the calendar. */
  private static List<LocalDate> sessions(int n) {
    return IntStream.range(0, n).mapToObj(START::plusDays).toList();
  }

  private static Set<LocalDate> bars(List<LocalDate> sessions, int from, int to) {
    Set<LocalDate> out = new HashSet<>();
    for (int i = from; i <= to; i++) {
      out.add(sessions.get(i));
    }
    return out;
  }

  /** The runtime development calendar, read exactly as the application reads it. */
  private static List<LocalDate> runtimeSessions(LocalDate from, LocalDate to) throws IOException {
    try (var reader =
        new InputStreamReader(
            CohortEligibilityTest.class.getResourceAsStream("/calendar/nse-calendar.csv"),
            StandardCharsets.UTF_8)) {
      return TradingCalendar.fromCsv(reader).tradingDaysBetween(from, to);
    }
  }

  @Test
  void listingBoundariesDecideEligibilityOnlyInsideTheTrailingWindow() {
    List<LocalDate> s = sessions(120);
    Member m = new Member("A", Stratum.NEWLY_LISTED, s.get(30), s.get(80), bars(s, 30, 80));

    List<DayCount> c = CohortEligibility.counts(s, List.of(m));

    assertThat(c.get(29).listed()).isZero();
    assertThat(c.get(30).listed()).isEqualTo(1);
    assertThat(c.get(48).eligible()).isZero(); // window would reach before listing
    assertThat(c.get(49).eligible()).isEqualTo(1); // first full 20-session window
    assertThat(c.get(80).eligible()).isEqualTo(1);
    assertThat(c.get(81).listed()).isZero();
    assertThat(c.get(81).eligible()).isZero();
  }

  @Test
  void gapAgesOutExactlyWhenItLeavesTheTrailingWindow() {
    List<LocalDate> s = sessions(200);
    Set<LocalDate> b = bars(s, 0, 199);
    b.removeAll(bars(s, 100, 102)); // three-session gap
    Member m = new Member("G", Stratum.CONTINUING, s.get(0), s.get(199), b);

    List<DayCount> c = CohortEligibility.counts(s, List.of(m));

    assertThat(c.get(101).eligible()).isZero();
    assertThat(c.get(121).eligible()).isZero(); // window [102..121] still holds session 102
    assertThat(c.get(122).eligible()).isEqualTo(1); // window [103..122] is clear
    assertThat(c.get(100).missing()).isEqualTo(1); // the gap is missing on its own days
  }

  @Test
  void observedLayerReportsMissingBarsWithoutShrinkingListed() {
    List<LocalDate> s = sessions(60);
    Member holes = new Member("H", Stratum.CONTINUING, s.get(0), s.get(59), bars(s, 0, 10));

    List<DayCount> c = CohortEligibility.counts(s, List.of(holes));

    assertThat(c.get(5)).isEqualTo(new DayCount(s.get(5), 1, 1, 0));
    assertThat(c.get(30)).isEqualTo(new DayCount(s.get(30), 1, 0, 0));
    assertThat(c.get(30).missing()).isEqualTo(1);
  }

  @Test
  void missingBarsNeverChangeTheListedDenominator() {
    List<LocalDate> s = sessions(60);
    Member full = new Member("F", Stratum.CONTINUING, s.get(0), s.get(59), bars(s, 0, 59));
    Member holes = new Member("H", Stratum.CONTINUING, s.get(0), s.get(59), bars(s, 0, 10));

    List<DayCount> withHoles = CohortEligibility.counts(s, List.of(full, holes));
    List<DayCount> without = CohortEligibility.counts(s, List.of(full));

    for (int i = 0; i < s.size(); i++) {
      assertThat(withHoles.get(i).listed()).isEqualTo(without.get(i).listed() + 1);
    }
  }

  @Test
  void eligibilityOnASessionIsUnchangedByLaterBarsOrListings() {
    List<LocalDate> s = sessions(120);
    Set<LocalDate> full = bars(s, 0, 119);
    Set<LocalDate> truncated = bars(s, 0, 79); // same member, later sessions unseen
    Member m = new Member("N", Stratum.CONTINUING, s.get(0), s.get(119), full);
    Member mTrunc = new Member("N", Stratum.CONTINUING, s.get(0), s.get(119), truncated);

    List<DayCount> withFuture = CohortEligibility.counts(s, List.of(m));
    List<DayCount> withoutFuture = CohortEligibility.counts(s, List.of(mTrunc));

    for (int i = 0; i <= 79; i++) {
      assertThat(withFuture.get(i).eligible()).isEqualTo(withoutFuture.get(i).eligible());
    }
  }

  @Test
  void zeroEligibleDatesStayExplicitAndNothingIsBackfilled() {
    List<LocalDate> s = sessions(30);
    Member late = new Member("L", Stratum.NEWLY_LISTED, s.get(25), s.get(29), bars(s, 25, 29));

    List<DayCount> c = CohortEligibility.counts(s, List.of(late));

    assertThat(c).hasSize(30);
    assertThat(c.get(10)).isEqualTo(new DayCount(s.get(10), 0, 0, 0));
    assertThat(c.get(29).eligible()).isZero();
  }

  @Test
  void sameInputsGiveTheSameOutputOnReplay() {
    List<LocalDate> s = sessions(90);
    List<Member> members =
        List.of(
            new Member("B", Stratum.CONTINUING, s.get(0), s.get(89), bars(s, 0, 89)),
            new Member("A", Stratum.CHANGED_OR_DELISTED, s.get(0), s.get(50), bars(s, 0, 50)));

    assertThat(CohortEligibility.counts(s, members))
        .isEqualTo(CohortEligibility.counts(s, members));
    assertThat(CohortEligibility.eligibleOn(s, members, s.get(60))).containsExactly("B");
  }

  @Test
  void renamedShareKeepsItsIdentityBecauseTheKeyIsTheCohortId() {
    List<LocalDate> s = sessions(40);
    Member renamed =
        new Member("ID-1", Stratum.CHANGED_OR_DELISTED, s.get(0), s.get(39), bars(s, 0, 39));

    assertThat(CohortEligibility.eligibleOn(s, List.of(renamed), s.get(39)))
        .containsExactly("ID-1");
  }

  @Test
  void duplicateIdsFailOnEveryEntryPoint() {
    List<LocalDate> s = sessions(40);
    Member a = new Member("ID-1", Stratum.CONTINUING, s.get(0), s.get(39), bars(s, 0, 39));
    Member b = new Member("ID-1", Stratum.CHANGED_OR_DELISTED, s.get(0), s.get(39), bars(s, 0, 39));

    assertThatThrownBy(() -> CohortEligibility.counts(s, List.of(a, b)))
        .hasMessageContaining("duplicate cohort id");
    assertThatThrownBy(() -> CohortEligibility.eligibleOn(s, List.of(a, b), s.get(39)))
        .hasMessageContaining("duplicate cohort id");
  }

  @Test
  void rejectsInvalidMembersUnsortedSessionsAndWrongAuditBoundary() {
    List<LocalDate> s = sessions(5);
    assertThatThrownBy(() -> new Member("X", Stratum.CONTINUING, s.get(4), s.get(0), Set.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> CohortEligibility.counts(List.of(s.get(2), s.get(1)), List.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> CohortEligibility.requireAuditCohort(List.of()))
        .hasMessageContaining("needs 25");
  }

  @Test
  void auditCohortNeedsTwentyFiveDistinctMembersInFifteenFiveFive() throws IOException {
    List<LocalDate> cal = runtimeSessions(LocalDate.of(2014, 1, 1), LocalDate.of(2019, 12, 31));
    assertThat(cal).hasSize(1478);

    List<Member> cohort = syntheticAuditCohort(cal, 20141219L);
    CohortEligibility.requireAuditCohort(cohort);

    List<Member> wrongStrata = new ArrayList<>(cohort);
    wrongStrata.set(
        0, new Member("SYN-X", Stratum.NEWLY_LISTED, cal.get(0), cal.get(1477), Set.of()));
    assertThatThrownBy(() -> CohortEligibility.requireAuditCohort(wrongStrata))
        .hasMessageContaining("15/5/5");
  }

  @Test
  void syntheticAuditCohortOnTheRealCalendarIsDeterministicAndFailsClosed() throws IOException {
    List<LocalDate> cal = runtimeSessions(LocalDate.of(2014, 1, 1), LocalDate.of(2019, 12, 31));
    List<Member> cohort = syntheticAuditCohort(cal, 20141219L);
    List<Member> replay = syntheticAuditCohort(cal, 20141219L);
    assertThat(cohort).isEqualTo(replay);

    List<DayCount> counts = CohortEligibility.counts(cal, cohort);
    assertThat(counts).hasSize(1478);
    // listed never exceeds the cohort, and eligible never exceeds observed
    for (DayCount c : counts) {
      assertThat(c.listed()).isBetween(0, 25);
      assertThat(c.observed()).isBetween(0, c.listed());
      assertThat(c.eligible()).isBetween(0, c.observed());
    }
    // zero-eligible dates occur (listings start late) and are reported, not filled
    assertThat(counts.stream().filter(c -> c.eligible() == 0)).isNotEmpty();
    // the denominator for the first session counts only members listed on it
    assertThat(counts.get(0).listed())
        .isEqualTo((int) cohort.stream().filter(m -> !m.listedFrom().isAfter(cal.get(0))).count());
  }

  /** Deterministic synthetic cohort on the real calendar. Identities are invented. */
  static List<Member> syntheticAuditCohort(List<LocalDate> cal, long seed) {
    Random rng = new Random(seed);
    List<Member> out = new ArrayList<>();
    int last = cal.size() - 1;
    for (int i = 0; i < 15; i++) {
      out.add(
          new Member(
              "SYN-C" + i, Stratum.CONTINUING, cal.get(0), cal.get(last), range(cal, 0, last)));
    }
    for (int i = 0; i < 5; i++) {
      int end = 300 + rng.nextInt(800);
      out.add(
          new Member(
              "SYN-R" + i,
              Stratum.CHANGED_OR_DELISTED,
              cal.get(0),
              cal.get(end),
              range(cal, 0, end)));
    }
    for (int i = 0; i < 5; i++) {
      int start = 200 + rng.nextInt(1000);
      out.add(
          new Member(
              "SYN-N" + i,
              Stratum.NEWLY_LISTED,
              cal.get(start),
              cal.get(last),
              range(cal, start, last)));
    }
    return out;
  }

  private static Set<LocalDate> range(List<LocalDate> cal, int from, int to) {
    Set<LocalDate> out = new HashSet<>();
    for (int i = from; i <= to; i++) {
      out.add(cal.get(i));
    }
    return out;
  }

  @Test
  void injectedGapInTheTwentyFiveMemberRunAgesOutOnTheExactSessions() throws IOException {
    List<LocalDate> cal = runtimeSessions(LocalDate.of(2014, 1, 1), LocalDate.of(2019, 12, 31));
    List<Member> base = syntheticAuditCohort(cal, 20141219L);
    Member first = base.get(0); // continuing member, full history
    int gapStart = 500;
    Set<LocalDate> holed = new HashSet<>(first.barDates());
    for (int k = gapStart; k < gapStart + 3; k++) {
      holed.remove(cal.get(k));
    }
    List<Member> injected = new ArrayList<>(base);
    injected.set(
        0,
        new Member(first.cohortId(), first.stratum(), first.listedFrom(), first.listedTo(), holed));

    List<DayCount> before = CohortEligibility.counts(cal, base);
    List<DayCount> after = CohortEligibility.counts(cal, injected);

    for (int i = 0; i < cal.size(); i++) {
      DayCount b = before.get(i);
      DayCount a = after.get(i);
      assertThat(a.listed()).as("listed unchanged at %d", i).isEqualTo(b.listed());
      int observedDelta = (i >= gapStart && i < gapStart + 3) ? -1 : 0;
      assertThat(a.observed() - b.observed()).as("observed at %d", i).isEqualTo(observedDelta);
      // the member is not feature-ready from the first gap session until 20 sessions after the last
      int eligibleDelta =
          (i >= gapStart && i < gapStart + 3 + CohortEligibility.TRAILING_SESSIONS - 1) ? -1 : 0;
      assertThat(a.eligible() - b.eligible()).as("eligible at %d", i).isEqualTo(eligibleDelta);
    }
    assertThat(CohortEligibility.eligibleOn(cal, injected, cal.get(gapStart + 3)))
        .doesNotContain(first.cohortId());
    // window of 20 ending at 521 still holds session 502; ending at 522 it is clear
    assertThat(CohortEligibility.eligibleOn(cal, injected, cal.get(gapStart + 3 + 18)))
        .doesNotContain(first.cohortId());
    assertThat(CohortEligibility.eligibleOn(cal, injected, cal.get(gapStart + 3 + 19)))
        .contains(first.cohortId());
  }

  @Test
  void eligibleIdsAreStableUnderInputReorder() throws IOException {
    List<LocalDate> cal = runtimeSessions(LocalDate.of(2014, 1, 1), LocalDate.of(2019, 12, 31));
    List<Member> cohort = syntheticAuditCohort(cal, 20141219L);
    List<Member> reversed = new ArrayList<>(cohort);
    java.util.Collections.reverse(reversed);
    for (LocalDate day : List.of(cal.get(100), cal.get(600), cal.get(1200))) {
      assertThat(CohortEligibility.eligibleOn(cal, reversed, day))
          .isEqualTo(CohortEligibility.eligibleOn(cal, cohort, day));
    }
    assertThat(CohortEligibility.counts(cal, reversed))
        .isEqualTo(CohortEligibility.counts(cal, cohort));
  }

  @Test
  void syntheticManifestDigestIsReproducibleAndPinned() throws IOException {
    List<LocalDate> cal = runtimeSessions(LocalDate.of(2014, 1, 1), LocalDate.of(2019, 12, 31));
    List<Member> cohort = syntheticAuditCohort(cal, 20141219L);
    String digest = sha256(canonicalManifest(cal, cohort));
    assertThat(sha256(canonicalManifest(cal, cohort))).isEqualTo(digest);
    // input order does not change the canonical manifest
    List<Member> reversed = new ArrayList<>(cohort);
    java.util.Collections.reverse(reversed);
    assertThat(sha256(canonicalManifest(cal, reversed))).isEqualTo(digest);
    // Pinned from the first run of this synthetic generator. It pins the synthetic manifest only.
    assertThat(digest).isEqualTo(SYNTHETIC_MANIFEST_SHA256);
  }

  @Test
  void equalCardinalityDateChangeAltersTheManifestDigest() throws IOException {
    List<LocalDate> cal = runtimeSessions(LocalDate.of(2014, 1, 1), LocalDate.of(2019, 12, 31));
    List<Member> cohort = syntheticAuditCohort(cal, 20141219L);
    Member m = cohort.get(20); // newly listed member: its bars start after session 0
    LocalDate removed = java.util.Collections.min(m.barDates());
    LocalDate added = cal.get(0);
    assertThat(m.barDates()).doesNotContain(added);
    Set<LocalDate> moved = new HashSet<>(m.barDates());
    moved.remove(removed);
    moved.add(added);
    assertThat(moved).hasSize(m.barDates().size()); // same count, different dates
    List<Member> changed = new ArrayList<>(cohort);
    changed.set(20, new Member(m.cohortId(), m.stratum(), m.listedFrom(), m.listedTo(), moved));
    assertThat(sha256(canonicalManifest(cal, changed)))
        .isNotEqualTo(sha256(canonicalManifest(cal, cohort)));
  }

  /**
   * Canonical synthetic input manifest: a version line, then members sorted by cohort id, each with
   * stratum, listing interval and the sorted actual bar dates. Not a data source.
   */
  static String canonicalManifest(List<LocalDate> cal, List<Member> cohort) {
    StringBuilder out = new StringBuilder();
    out.append("om27-synthetic-cohort-v2|seed=20141219|trailing=")
        .append(CohortEligibility.TRAILING_SESSIONS)
        .append("|sessions=")
        .append(cal.size())
        .append('\n');
    List<Member> sorted = new ArrayList<>(cohort);
    sorted.sort(java.util.Comparator.comparing(Member::cohortId));
    for (Member m : sorted) {
      out.append(m.cohortId())
          .append('|')
          .append(m.stratum())
          .append('|')
          .append(m.listedFrom())
          .append('|')
          .append(m.listedTo())
          .append('|');
      List<LocalDate> dates = new ArrayList<>(m.barDates());
      java.util.Collections.sort(dates);
      for (LocalDate d : dates) {
        out.append(d).append(',');
      }
      out.append('\n');
    }
    return out.toString();
  }

  /** SHA-256 of the canonical synthetic manifest for seed 20141219 on the runtime calendar. */
  static final String SYNTHETIC_MANIFEST_SHA256 =
      "abe85e719d6fe9d274802685ea633689bcd5bd5d9c281343e7f9bc82ddee14c6";

  @Test
  void distinctAliasesResolveToOneStableIdentity() {
    // Synthetic alias map: the symbol changes, the cohort id does not. This is not the production
    // symbol resolver; it shows that identity is keyed by cohort id.
    java.util.Map<String, String> aliasToId = java.util.Map.of("OLDSYM", "ID-7", "NEWSYM", "ID-7");
    List<LocalDate> s = sessions(40);
    Member member =
        new Member(
            aliasToId.get("NEWSYM"),
            Stratum.CHANGED_OR_DELISTED,
            s.get(0),
            s.get(39),
            bars(s, 0, 39));

    assertThat(aliasToId.get("OLDSYM")).isEqualTo(member.cohortId());
    assertThat(CohortEligibility.eligibleOn(s, List.of(member), s.get(39))).containsExactly("ID-7");
    assertThat(CohortEligibility.counts(s, List.of(member)).get(39).listed()).isEqualTo(1);
  }

  private static String sha256(String text) {
    try {
      return java.util.HexFormat.of()
          .formatHex(
              java.security.MessageDigest.getInstance("SHA-256")
                  .digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
