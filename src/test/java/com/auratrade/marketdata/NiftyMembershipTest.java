package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.marketdata.NiftyMembership.Member;
import com.auratrade.marketdata.NiftyMembership.RejectedSnapshotException;
import com.auratrade.marketdata.NiftyMembership.Snapshot;
import com.auratrade.marketdata.NiftyMembership.Status;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Synthetic constituent lists only (OM-27 item 4). No real NSE membership data. */
class NiftyMembershipTest {

  private static final String SHA = "a".repeat(64);
  private static final String HEADER = "Company Name,Industry,Symbol,Series,ISIN Code";

  /** A valid ISIN for index i, with its check digit found by the existing validator. */
  private static String isin(int i) {
    String body = "IN" + String.format("%09d", i);
    for (char d = '0'; d <= '9'; d++) {
      if (Isin.isValid(body + d)) {
        return body + d;
      }
    }
    throw new IllegalStateException("no check digit");
  }

  private static String csv(int rows, String series, String header) {
    StringBuilder sb = new StringBuilder(header).append('\n');
    for (int i = 1; i <= rows; i++) {
      sb.append("Company ")
          .append(i)
          .append(",IND,SYM")
          .append(i)
          .append(',')
          .append(series)
          .append(',')
          .append(isin(i))
          .append('\n');
    }
    return sb.toString();
  }

  private static Snapshot snapshot(YearMonth month, LocalDate published, int first) {
    List<Member> members = new ArrayList<>();
    for (int i = first; i < first + NiftyMembership.SIZE; i++) {
      members.add(new Member("SYM" + i, isin(i)));
    }
    return new Snapshot(month, month.atDay(1), published, SHA, members);
  }

  @Test
  void aValidFileBecomesAVerifiedSnapshotOfExactlyFiveHundredMembers() {
    Snapshot s =
        NiftyMembership.parseCsv(
            YearMonth.of(2014, 2),
            LocalDate.of(2014, 2, 1),
            LocalDate.of(2014, 2, 1),
            SHA,
            csv(NiftyMembership.SIZE, "EQ", HEADER));

    assertThat(s.members()).hasSize(NiftyMembership.SIZE);
    assertThat(s.members().get(0).symbol()).isEqualTo("SYM1");
  }

  @Test
  void aFileWithTheWrongCountIsRejected() {
    assertThatThrownBy(() ->
            NiftyMembership.parseCsv(
                YearMonth.of(2014, 2),
                LocalDate.of(2014, 2, 1),
                LocalDate.of(2014, 2, 1),
                SHA,
                csv(NiftyMembership.SIZE - 1, "EQ", HEADER)))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("expected 500");
  }

  @Test
  void aNonEquitySeriesIsRejected() {
    assertThatThrownBy(() ->
            NiftyMembership.parseCsv(
                YearMonth.of(2014, 2),
                LocalDate.of(2014, 2, 1),
                LocalDate.of(2014, 2, 1),
                SHA,
                csv(NiftyMembership.SIZE, "BE", HEADER)))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("not EQ");
  }

  @Test
  void aMissingHeaderColumnIsRejected() {
    assertThatThrownBy(() ->
            NiftyMembership.parseCsv(
                YearMonth.of(2014, 2),
                LocalDate.of(2014, 2, 1),
                LocalDate.of(2014, 2, 1),
                SHA,
                csv(NiftyMembership.SIZE, "EQ", "Company Name,Symbol,Series")))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("ISIN Code");
  }

  @Test
  void aDuplicateIsinIsRejected() {
    String text = csv(NiftyMembership.SIZE, "EQ", HEADER);
    // Rewrite the second data row to carry the first row's ISIN.
    String[] lines = text.split("\n");
    String first = lines[1].substring(lines[1].lastIndexOf(',') + 1);
    lines[2] = lines[2].substring(0, lines[2].lastIndexOf(',') + 1) + first;
    assertThatThrownBy(() ->
            NiftyMembership.parseCsv(
                YearMonth.of(2014, 2),
                LocalDate.of(2014, 2, 1),
                LocalDate.of(2014, 2, 1),
                SHA,
                String.join("\n", lines)))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("duplicate ISIN");
  }

  @Test
  void anInvalidIsinIsRejected() {
    String text = csv(NiftyMembership.SIZE, "EQ", HEADER).replace(isin(7), "IN0000000007X");
    assertThatThrownBy(() ->
            NiftyMembership.parseCsv(
                YearMonth.of(2014, 2),
                LocalDate.of(2014, 2, 1),
                LocalDate.of(2014, 2, 1),
                SHA,
                text))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("invalid ISIN");
  }

  @Test
  void aMissingMonthIsMissingAndADoubledMonthIsAConflictNeverFilled() {
    List<Snapshot> snaps =
        List.of(
            snapshot(YearMonth.of(2014, 2), LocalDate.of(2014, 2, 3), 1),
            snapshot(YearMonth.of(2014, 4), LocalDate.of(2014, 4, 2), 1),
            snapshot(YearMonth.of(2014, 4), LocalDate.of(2014, 4, 9), 1));

    var coverage = NiftyMembership.coverage(YearMonth.of(2014, 1), YearMonth.of(2014, 4), snaps);

    assertThat(coverage.stream().map(c -> c.status()))
        .containsExactly(Status.MISSING, Status.VERIFIED, Status.MISSING, Status.CONFLICT);
  }

  @Test
  void membershipUsesOnlyTheMonthsOwnSnapshotPublishedByThatDate() {
    List<Snapshot> snaps = List.of(snapshot(YearMonth.of(2014, 2), LocalDate.of(2014, 2, 10), 1));

    // Before publication: unknown, even though the month matches.
    assertThat(NiftyMembership.membershipAsOf(LocalDate.of(2014, 2, 5), snaps).status())
        .isEqualTo(Status.UNKNOWN);
    // After publication: this month's list.
    var inside = NiftyMembership.membershipAsOf(LocalDate.of(2014, 2, 20), snaps);
    assertThat(inside.status()).isEqualTo(Status.VERIFIED);
    assertThat(inside.members()).hasSize(NiftyMembership.SIZE);
    // A month with no snapshot does not borrow February's list.
    var march = NiftyMembership.membershipAsOf(LocalDate.of(2014, 3, 20), snaps);
    assertThat(march.status()).isEqualTo(Status.UNKNOWN);
    assertThat(march.members()).isEmpty();
  }

  @Test
  void transitionsReportAdditionsRemovalsAndSymbolChangesByIsin() {
    Snapshot before = snapshot(YearMonth.of(2014, 2), LocalDate.of(2014, 2, 3), 1);
    List<Member> afterMembers = new ArrayList<>(before.members());
    afterMembers.remove(0);
    afterMembers.add(new Member("NEWCO", isin(900)));
    Member renamed = afterMembers.get(0);
    afterMembers.set(0, new Member("RENAMED", renamed.isin()));
    Snapshot after =
        new Snapshot(
            YearMonth.of(2014, 3),
            LocalDate.of(2014, 3, 1),
            LocalDate.of(2014, 3, 3),
            SHA,
            afterMembers);

    var t = NiftyMembership.transition(before, after);

    assertThat(t.added()).extracting(Member::symbol).containsExactly("NEWCO");
    assertThat(t.removed()).extracting(Member::symbol).containsExactly("SYM1");
    assertThat(t.renamed()).hasSize(1);
    assertThat(t.renamed().get(0).fromSymbol()).isEqualTo("SYM2");
    assertThat(t.renamed().get(0).toSymbol()).isEqualTo("RENAMED");
  }

  @Test
  void aSnapshotMustBeDatedInsideItsMonthAndHaveAHash() {
    assertThatThrownBy(() ->
            new Snapshot(
                YearMonth.of(2014, 2),
                LocalDate.of(2014, 3, 1),
                LocalDate.of(2014, 3, 1),
                SHA,
                List.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new Snapshot(
                YearMonth.of(2014, 2),
                LocalDate.of(2014, 2, 1),
                LocalDate.of(2014, 2, 1),
                "not-a-hash",
                List.of()))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
