package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.marketdata.CohortEligibility.DayCount;
import com.auratrade.marketdata.CohortEligibility.Member;
import com.auratrade.marketdata.CohortEligibility.Stratum;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Synthetic cohort and eligibility tests (OM-27, 10789). No source data. */
class CohortEligibilityTest {

  private static final LocalDate START = LocalDate.of(2014, 1, 1);

  /** Consecutive synthetic sessions; the calendar is not needed for these rules. */
  private static List<LocalDate> sessions(int n) {
    return IntStream.range(0, n).mapToObj(START::plusDays).toList();
  }

  private static Set<LocalDate> bars(List<LocalDate> sessions, int from, int to) {
    List<LocalDate> out = new ArrayList<>();
    for (int i = from; i <= to; i++) {
      out.add(sessions.get(i));
    }
    return Set.copyOf(out);
  }

  @Test
  void listingBoundariesDecideEligibilityOnlyInsideTheTrailingWindow() {
    List<LocalDate> s = sessions(120);
    // listed from session 30 onwards with full bars: first eligible session is 30 + 19 = 49.
    Member m = new Member("A", Stratum.NEWLY_LISTED, s.get(30), s.get(80), bars(s, 30, 80));

    List<DayCount> c = CohortEligibility.counts(s, List.of(m));

    assertThat(c.get(29).listed()).isZero();
    assertThat(c.get(30).listed()).isEqualTo(1);
    assertThat(c.get(48).eligible()).isZero(); // window would reach before listing
    assertThat(c.get(49).eligible()).isEqualTo(1);
    assertThat(c.get(80).eligible()).isEqualTo(1);
    assertThat(c.get(81).listed()).isZero(); // delisted after session 80
    assertThat(c.get(81).eligible()).isZero();
  }

  @Test
  void gapAgesOutExactlyWhenItLeavesTheTrailingWindow() {
    List<LocalDate> s = sessions(200);
    // bars everywhere except sessions 100, 101, 102 (a three-session gap).
    Set<LocalDate> b = new java.util.HashSet<>(bars(s, 0, 199));
    b.removeAll(bars(s, 100, 102));
    Member m = new Member("G", Stratum.CONTINUING, s.get(0), s.get(199), b);

    List<DayCount> c = CohortEligibility.counts(s, List.of(m));

    assertThat(c.get(101).eligible()).isZero();
    assertThat(c.get(102).eligible()).isZero();
    // window of 20 ending at i is [i-19, i]; it excludes 100..102 first when i-19 >= 103.
    assertThat(c.get(121).eligible()).isZero();
    assertThat(c.get(122).eligible()).isEqualTo(1);
    assertThat(c.get(121).listed()).isEqualTo(1); // gap never shrinks the listed denominator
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
  void zeroEligibleDatesStayExplicitAndNothingIsBackfilled() {
    List<LocalDate> s = sessions(30);
    Member late = new Member("L", Stratum.NEWLY_LISTED, s.get(25), s.get(29), bars(s, 25, 29));

    List<DayCount> c = CohortEligibility.counts(s, List.of(late));

    assertThat(c).hasSize(30);
    assertThat(c.get(10)).isEqualTo(new DayCount(s.get(10), 0, 0));
    assertThat(c.get(29).eligible()).isZero(); // five sessions of history, not twenty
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
  void symbolChangeKeepsIdentityBecauseTheKeyIsTheCohortId() {
    List<LocalDate> s = sessions(40);
    // one identity; the trading symbol before and after a rename is outside this model.
    Member renamed =
        new Member("ID-1", Stratum.CHANGED_OR_DELISTED, s.get(0), s.get(39), bars(s, 0, 39));

    assertThat(CohortEligibility.eligibleOn(s, List.of(renamed), s.get(39)))
        .containsExactly("ID-1");
    assertThatThrownBy(() ->
            CohortEligibility.counts(
                s,
                List.of(
                    renamed,
                    new Member("ID-1", Stratum.CONTINUING, s.get(0), s.get(39), bars(s, 0, 39)))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("duplicate cohort id");
  }

  @Test
  void rejectsInvalidMembersAndUnsortedSessions() {
    List<LocalDate> s = sessions(5);
    assertThatThrownBy(() -> new Member("X", Stratum.CONTINUING, s.get(4), s.get(0), Set.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> CohortEligibility.counts(List.of(s.get(2), s.get(1)), List.of()))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
