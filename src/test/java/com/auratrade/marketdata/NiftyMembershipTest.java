package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.marketdata.NiftyMembership.IdentityEvidence;
import com.auratrade.marketdata.NiftyMembership.IdentityStatus;
import com.auratrade.marketdata.NiftyMembership.ManifestEntry;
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
  private static final String OTHER_SHA = "b".repeat(64);
  private static final String HEADER = "Company Name,Industry,Symbol,Series,ISIN Code";
  private static final LocalDate FEB_PUBLISHED = LocalDate.of(2014, 2, 10);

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

  /** A CSV of {@code count} EQ rows whose symbols and ISINs start at {@code first}. */
  private static String csv(int first, int count, String series, String header) {
    StringBuilder sb = new StringBuilder(header).append('\n');
    for (int i = first; i < first + count; i++) {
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

  /** A structural snapshot (not verified) of the standard size, parsed from its own CSV. */
  private static Snapshot structural(YearMonth month, LocalDate published, int first) {
    return NiftyMembership.parseCsv(
        month,
        published,
        NiftyMembership.SIZE,
        null,
        csv(first, NiftyMembership.SIZE, "EQ", HEADER));
  }

  /** The manifest entry that matches a structural snapshot exactly, with an effective interval. */
  private static ManifestEntry matchingEntry(
      Snapshot s, LocalDate effectiveFrom, LocalDate effectiveTo) {
    return new ManifestEntry(
        s.month(),
        s.sourceSha256(),
        s.publishedOn(),
        s.expectedSize(),
        s.sizeEvidenceRef(),
        effectiveFrom,
        effectiveTo,
        "manifest:" + s.month());
  }

  private static Snapshot verified(Snapshot s, LocalDate effectiveFrom, LocalDate effectiveTo) {
    return NiftyMembership.verify(s, matchingEntry(s, effectiveFrom, effectiveTo));
  }

  private static Snapshot feb(LocalDate effectiveTo) {
    return verified(
        structural(YearMonth.of(2014, 2), FEB_PUBLISHED, 1), LocalDate.of(2014, 2, 1), effectiveTo);
  }

  private static IdentityEvidence evidence(String symbol, String isin) {
    return new IdentityEvidence(
        symbol, "EQ", isin, LocalDate.of(2010, 1, 1), LocalDate.of(2030, 1, 1), SHA);
  }

  @Test
  void aParsedFileIsStructuralNotVerifiedAndHasExactlyFiveHundredMembers() {
    Snapshot s = structural(YearMonth.of(2014, 2), FEB_PUBLISHED, 1);

    assertThat(s.members()).hasSize(NiftyMembership.SIZE);
    assertThat(s.members().get(0).symbol()).isEqualTo("SYM1");
    assertThat(s.verified()).isFalse();
    assertThat(s.sourceSha256()).matches("[0-9a-f]{64}");
  }

  @Test
  void theDigestIsComputedFromTheBytesNotTakenFromTheCaller() {
    String text = csv(1, NiftyMembership.SIZE, "EQ", HEADER);
    Snapshot a =
        NiftyMembership.parseCsv(
            YearMonth.of(2014, 2), FEB_PUBLISHED, NiftyMembership.SIZE, null, text);
    Snapshot b =
        NiftyMembership.parseCsv(
            YearMonth.of(2014, 2), FEB_PUBLISHED, NiftyMembership.SIZE, null, text + "\n");

    assertThat(a.sourceSha256()).isNotEqualTo(b.sourceSha256());
  }

  @Test
  void aFileWithTheWrongCountIsRejected() {
    assertThatThrownBy(() ->
            NiftyMembership.parseCsv(
                YearMonth.of(2014, 2),
                FEB_PUBLISHED,
                NiftyMembership.SIZE,
                null,
                csv(1, NiftyMembership.SIZE - 1, "EQ", HEADER)))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("expected 500");
  }

  @Test
  void aNonEquitySeriesIsRejected() {
    assertThatThrownBy(() ->
            NiftyMembership.parseCsv(
                YearMonth.of(2014, 2),
                FEB_PUBLISHED,
                NiftyMembership.SIZE,
                null,
                csv(1, NiftyMembership.SIZE, "BE", HEADER)))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("not EQ");
  }

  @Test
  void aMissingHeaderColumnIsRejected() {
    assertThatThrownBy(() ->
            NiftyMembership.parseCsv(
                YearMonth.of(2014, 2),
                FEB_PUBLISHED,
                NiftyMembership.SIZE,
                null,
                csv(1, NiftyMembership.SIZE, "EQ", "Company Name,Symbol,Series")))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("ISIN Code");
  }

  @Test
  void aDuplicateIsinInTheFileIsRejected() {
    String[] lines = csv(1, NiftyMembership.SIZE, "EQ", HEADER).split("\n");
    String first = lines[1].substring(lines[1].lastIndexOf(',') + 1);
    lines[2] = lines[2].substring(0, lines[2].lastIndexOf(',') + 1) + first;
    assertThatThrownBy(() ->
            NiftyMembership.parseCsv(
                YearMonth.of(2014, 2),
                FEB_PUBLISHED,
                NiftyMembership.SIZE,
                null,
                String.join("\n", lines)))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("duplicate ISIN");
  }

  @Test
  void anInvalidIsinInTheFileIsRejected() {
    String text = csv(1, NiftyMembership.SIZE, "EQ", HEADER).replace(isin(7), "IN0000000007X");
    assertThatThrownBy(() ->
            NiftyMembership.parseCsv(
                YearMonth.of(2014, 2), FEB_PUBLISHED, NiftyMembership.SIZE, null, text))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("invalid ISIN");
  }

  @Test
  void theDirectConstructorCannotBypassTheInvariants() {
    List<Member> short499 = new ArrayList<>();
    for (int i = 1; i < NiftyMembership.SIZE; i++) {
      short499.add(new Member("SYM" + i, isin(i)));
    }
    assertThatThrownBy(() ->
            new Snapshot(
                YearMonth.of(2014, 2), FEB_PUBLISHED, SHA, 500, null, short499, null, null, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("exactly 500");

    List<Member> duplicateIsin = new ArrayList<>();
    for (int i = 1; i <= NiftyMembership.SIZE; i++) {
      duplicateIsin.add(new Member("SYM" + i, isin(i % 2 == 0 ? 2 : i)));
    }
    assertThatThrownBy(() ->
            new Snapshot(
                YearMonth.of(2014, 2),
                FEB_PUBLISHED,
                SHA,
                500,
                null,
                duplicateIsin,
                null,
                null,
                null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("duplicate ISIN");

    assertThatThrownBy(() -> new Member("SYM1", "IN0000000007X"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Member(" ", isin(1))).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aSizeOtherThanFiveHundredNeedsDocumentedEvidence() {
    // Without evidence, 501 is refused at the parser and at the constructor.
    assertThatThrownBy(() ->
            NiftyMembership.parseCsv(
                YearMonth.of(2014, 2), FEB_PUBLISHED, 501, null, csv(1, 501, "EQ", HEADER)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("size evidence");
    // With a documented reference, the same file is accepted as structural only.
    Snapshot documented =
        NiftyMembership.parseCsv(
            YearMonth.of(2014, 2),
            FEB_PUBLISHED,
            501,
            "doc:synthetic-501",
            csv(1, 501, "EQ", HEADER));
    assertThat(documented.members()).hasSize(501);
    assertThat(documented.verified()).isFalse();
  }

  @Test
  void aManifestMatchVerifiesTheSnapshotAndItsEffectiveInterval() {
    Snapshot s = feb(LocalDate.of(2014, 2, 28));

    assertThat(s.verified()).isTrue();
    assertThat(s.effectiveFrom()).isEqualTo(LocalDate.of(2014, 2, 1));
    assertThat(s.effectiveTo()).isEqualTo(LocalDate.of(2014, 2, 28));
  }

  @Test
  void aHashMismatchIsRefusedNotDowngraded() {
    Snapshot s = structural(YearMonth.of(2014, 2), FEB_PUBLISHED, 1);
    ManifestEntry wrongHash =
        new ManifestEntry(
            s.month(),
            OTHER_SHA,
            s.publishedOn(),
            500,
            null,
            LocalDate.of(2014, 2, 1),
            LocalDate.of(2014, 2, 28),
            "manifest:feb");

    assertThatThrownBy(() -> NiftyMembership.verify(s, wrongHash))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("sourceSha256");
  }

  @Test
  void aPublicationOrSizeMismatchIsRefused() {
    Snapshot s = structural(YearMonth.of(2014, 2), FEB_PUBLISHED, 1);
    ManifestEntry latePublished =
        new ManifestEntry(
            s.month(),
            s.sourceSha256(),
            LocalDate.of(2014, 2, 20),
            500,
            null,
            LocalDate.of(2014, 2, 1),
            LocalDate.of(2014, 2, 28),
            "manifest:feb");
    ManifestEntry wrongSize =
        new ManifestEntry(
            s.month(),
            s.sourceSha256(),
            s.publishedOn(),
            501,
            "doc:x",
            LocalDate.of(2014, 2, 1),
            LocalDate.of(2014, 2, 28),
            "manifest:feb");

    assertThatThrownBy(() -> NiftyMembership.verify(s, latePublished))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("publishedOn");
    assertThatThrownBy(() -> NiftyMembership.verify(s, wrongSize))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("size");
  }

  @Test
  void aStructuralSnapshotNeverAnswersMembership() {
    List<Snapshot> snaps = List.of(structural(YearMonth.of(2014, 2), FEB_PUBLISHED, 1));

    var answer = NiftyMembership.membershipAsOf(LocalDate.of(2014, 2, 20), snaps);

    assertThat(answer.status()).isEqualTo(Status.UNKNOWN);
    assertThat(answer.members()).isEmpty();
    assertThat(answer.reason()).contains("structural");
  }

  @Test
  void aSnapshotIsNotUsedOnTheDayItIsPublished() {
    List<Snapshot> snaps = List.of(feb(LocalDate.of(2014, 2, 28)));

    assertThat(NiftyMembership.membershipAsOf(FEB_PUBLISHED, snaps).status())
        .isEqualTo(Status.UNKNOWN);
    assertThat(NiftyMembership.membershipAsOf(FEB_PUBLISHED.plusDays(1), snaps).status())
        .isEqualTo(Status.VERIFIED);
  }

  @Test
  void intraMonthChangesAreNotInferredSoAnUnevidencedEndIsUnknown() {
    List<Snapshot> openEnded = List.of(feb(null));
    List<Snapshot> windowed = List.of(feb(LocalDate.of(2014, 2, 14)));

    assertThat(NiftyMembership.membershipAsOf(LocalDate.of(2014, 2, 20), openEnded).status())
        .isEqualTo(Status.UNKNOWN);
    assertThat(NiftyMembership.membershipAsOf(LocalDate.of(2014, 2, 20), windowed).status())
        .isEqualTo(Status.UNKNOWN);
    // Published on the 10th, so usable from the 11th, and inside the window until the 14th.
    assertThat(NiftyMembership.membershipAsOf(LocalDate.of(2014, 2, 11), windowed).status())
        .isEqualTo(Status.VERIFIED);
  }

  @Test
  void aMissingMonthIsMissingAndNeverCarriedForward() {
    List<Snapshot> snaps =
        List.of(
            feb(LocalDate.of(2014, 2, 28)),
            verified(
                structural(YearMonth.of(2014, 4), LocalDate.of(2014, 4, 2), 1),
                LocalDate.of(2014, 4, 1),
                LocalDate.of(2014, 4, 30)));

    var coverage = NiftyMembership.coverage(YearMonth.of(2014, 1), YearMonth.of(2014, 4), snaps);

    assertThat(coverage.stream().map(c -> c.status()))
        .containsExactly(Status.MISSING, Status.VERIFIED, Status.MISSING, Status.VERIFIED);
    var march = NiftyMembership.membershipAsOf(LocalDate.of(2014, 3, 20), snaps);
    assertThat(march.status()).isEqualTo(Status.UNKNOWN);
    assertThat(march.members()).isEmpty();
  }

  @Test
  void aDoubledMonthIsAConflictAndIsNeverFilled() {
    List<Snapshot> snaps =
        List.of(
            feb(LocalDate.of(2014, 2, 28)),
            verified(
                structural(YearMonth.of(2014, 2), LocalDate.of(2014, 2, 12), 900),
                LocalDate.of(2014, 2, 1),
                LocalDate.of(2014, 2, 28)));

    assertThat(
            NiftyMembership.coverage(YearMonth.of(2014, 2), YearMonth.of(2014, 2), snaps)
                .get(0)
                .status())
        .isEqualTo(Status.CONFLICT);
    assertThat(NiftyMembership.membershipAsOf(LocalDate.of(2014, 2, 20), snaps).status())
        .isEqualTo(Status.CONFLICT);
  }

  @Test
  void transitionsReportChangesByIsinAndNeverStateAChangeDate() {
    Snapshot before = feb(LocalDate.of(2014, 2, 28));
    List<Member> afterMembers = new ArrayList<>(before.members());
    afterMembers.remove(0);
    afterMembers.add(new Member("NEWCO", isin(900)));
    Member renamed = afterMembers.get(0);
    afterMembers.set(0, new Member("RENAMED", renamed.isin()));
    Snapshot after =
        verified(
            NiftyMembership.parseCsv(
                YearMonth.of(2014, 3),
                LocalDate.of(2014, 3, 3),
                NiftyMembership.SIZE,
                null,
                csv(1, NiftyMembership.SIZE, "EQ", HEADER)),
            LocalDate.of(2014, 3, 1),
            LocalDate.of(2014, 3, 31));
    Snapshot afterRealised =
        new Snapshot(
            YearMonth.of(2014, 3),
            LocalDate.of(2014, 3, 3),
            SHA,
            500,
            null,
            afterMembers,
            "manifest:mar",
            LocalDate.of(2014, 3, 1),
            LocalDate.of(2014, 3, 31));

    var t = NiftyMembership.transition(before, afterRealised);

    assertThat(t.adjacent()).isTrue();
    assertThat(t.added()).extracting(Member::symbol).containsExactly("NEWCO");
    assertThat(t.removed()).extracting(Member::symbol).containsExactly("SYM1");
    assertThat(t.renamed()).hasSize(1);
    assertThat(t.renamed().get(0).fromSymbol()).isEqualTo("SYM2");
    assertThat(t.renamed().get(0).toSymbol()).isEqualTo("RENAMED");
    assertThat(after.verified()).isTrue();
  }

  @Test
  void aTransitionAcrossNonAdjacentMonthsIsFlaggedAsNotDated() {
    Snapshot feb = feb(LocalDate.of(2014, 2, 28));
    Snapshot may =
        verified(
            structural(YearMonth.of(2014, 5), LocalDate.of(2014, 5, 2), 1),
            LocalDate.of(2014, 5, 1),
            LocalDate.of(2014, 5, 31));

    assertThat(NiftyMembership.transition(feb, may).adjacent()).isFalse();
  }

  @Test
  void aTransitionNeedsVerifiedSnapshotsAndTimeOrder() {
    Snapshot structuralFeb = structural(YearMonth.of(2014, 2), FEB_PUBLISHED, 1);
    Snapshot verifiedMar =
        verified(
            structural(YearMonth.of(2014, 3), LocalDate.of(2014, 3, 3), 1),
            LocalDate.of(2014, 3, 1),
            LocalDate.of(2014, 3, 31));

    assertThatThrownBy(() -> NiftyMembership.transition(structuralFeb, verifiedMar))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> NiftyMembership.transition(verifiedMar, feb(LocalDate.of(2014, 2, 28))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("time order");
  }

  @Test
  void symbolsResolveToIsinsOnlyWhenTheEvidenceIsUnambiguousForTheMonth() {
    List<IdentityEvidence> ev =
        List.of(
            evidence("SYM1", isin(1)),
            evidence("SYM2", isin(2)),
            evidence("SYM2", isin(902)),
            evidence("SYM4", isin(4)),
            evidence("SYM5", isin(4)));

    var res =
        NiftyMembership.resolveSymbols(
            YearMonth.of(2014, 2), List.of("SYM1", "SYM2", "SYM3", "SYM4", "SYM5"), ev);

    assertThat(res.resolved()).extracting(Member::symbol).containsExactly("SYM1");
    assertThat(res.quarantined())
        .extracting(i -> i.symbol() + ":" + i.status())
        .containsExactly(
            "SYM2:" + IdentityStatus.AMBIGUOUS,
            "SYM3:" + IdentityStatus.UNMAPPED,
            "SYM4:" + IdentityStatus.AMBIGUOUS,
            "SYM5:" + IdentityStatus.AMBIGUOUS);
  }

  @Test
  void evidenceOutsideTheMonthDoesNotResolveIt() {
    IdentityEvidence january =
        new IdentityEvidence(
            "SYM1", "EQ", isin(1), LocalDate.of(2013, 1, 1), LocalDate.of(2014, 1, 31), SHA);

    var res =
        NiftyMembership.resolveSymbols(YearMonth.of(2014, 2), List.of("SYM1"), List.of(january));

    assertThat(res.quarantined())
        .extracting(NiftyMembership.Identity::status)
        .containsExactly(IdentityStatus.UNMAPPED);
  }

  @Test
  void aSymbolListWithAnyQuarantinedSymbolIsRefusedAsAWhole() {
    List<String> symbols = new ArrayList<>();
    List<IdentityEvidence> ev = new ArrayList<>();
    for (int i = 1; i <= NiftyMembership.SIZE; i++) {
      symbols.add("SYM" + i);
      ev.add(evidence("SYM" + i, isin(i)));
    }
    symbols.set(10, "UNKNOWN_SYMBOL");

    assertThatThrownBy(() ->
            NiftyMembership.fromSymbols(
                YearMonth.of(2014, 2),
                FEB_PUBLISHED,
                NiftyMembership.SIZE,
                null,
                OTHER_SHA,
                symbols,
                ev))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("quarantined");
  }

  @Test
  void aFullySymbolResolvedListBecomesAStructuralSnapshot() {
    List<String> symbols = new ArrayList<>();
    List<IdentityEvidence> ev = new ArrayList<>();
    for (int i = 1; i <= NiftyMembership.SIZE; i++) {
      symbols.add("SYM" + i);
      ev.add(evidence("SYM" + i, isin(i)));
    }

    Snapshot s =
        NiftyMembership.fromSymbols(
            YearMonth.of(2014, 2),
            FEB_PUBLISHED,
            NiftyMembership.SIZE,
            null,
            OTHER_SHA,
            symbols,
            ev);

    assertThat(s.members()).hasSize(NiftyMembership.SIZE);
    assertThat(s.verified()).isFalse();
    assertThat(s.sourceSha256()).isEqualTo(OTHER_SHA);
  }

  @Test
  void aStructuralSnapshotCannotCarryAnEffectiveInterval() {
    assertThatThrownBy(() ->
            new Snapshot(
                YearMonth.of(2014, 2),
                FEB_PUBLISHED,
                SHA,
                500,
                null,
                structural(YearMonth.of(2014, 2), FEB_PUBLISHED, 1).members(),
                null,
                LocalDate.of(2014, 2, 1),
                null))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
