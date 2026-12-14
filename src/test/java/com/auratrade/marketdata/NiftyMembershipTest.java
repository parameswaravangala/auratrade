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
import com.auratrade.marketdata.NiftyMembership.Structural;
import com.auratrade.marketdata.NiftyMembership.Verified;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Synthetic constituent lists and manifests only (OM-27 item 4). No real NSE data. */
class NiftyMembershipTest {

  private static final String HEADER = "Company Name,Industry,Symbol,Series,ISIN Code";
  private static final String PDF_SHA = "c".repeat(64);
  private static final String OTHER_SHA = "d".repeat(64);
  private static final YearMonth FEB = YearMonth.of(2014, 2);
  private static final LocalDate FEB_AS_OF = LocalDate.of(2014, 2, 1);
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

  /** CSV bytes with {@code count} EQ rows whose symbols and ISINs start at {@code first}. */
  private static byte[] csv(int first, int count, String series, String header) {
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
    return sb.toString().getBytes(StandardCharsets.UTF_8);
  }

  /** A February structural snapshot of the standard size. */
  private static Structural febStructural(int first) {
    return NiftyMembership.parseCsv(
        FEB,
        FEB_AS_OF,
        FEB_PUBLISHED,
        NiftyMembership.SIZE,
        null,
        csv(first, NiftyMembership.SIZE, "EQ", HEADER));
  }

  /** The manifest entry that matches a structural snapshot exactly. */
  private static ManifestEntry matchingEntry(
      Structural s, LocalDate effectiveFrom, LocalDate effectiveTo) {
    return new ManifestEntry(
        s.month(),
        s.asOf(),
        s.publishedOn(),
        s.sourceSha256(),
        s.memberDigest(),
        s.identityDigest(),
        s.members().size(),
        s.sizeEvidenceRef(),
        effectiveFrom,
        effectiveTo,
        "manifest:" + s.month());
  }

  private static Verified verified(Structural s, LocalDate effectiveFrom, LocalDate effectiveTo) {
    return NiftyMembership.verify(s, matchingEntry(s, effectiveFrom, effectiveTo));
  }

  private static Verified feb(LocalDate effectiveTo) {
    return verified(febStructural(1), LocalDate.of(2014, 2, 1), effectiveTo);
  }

  private static IdentityEvidence evidence(
      String symbol, String isin, LocalDate from, LocalDate to) {
    return new IdentityEvidence(symbol, "EQ", isin, LocalDate.of(2010, 1, 1), from, to, PDF_SHA);
  }

  private static IdentityEvidence fullYear(String symbol, String isin) {
    return evidence(symbol, isin, LocalDate.of(2010, 1, 1), LocalDate.of(2030, 1, 1));
  }

  @Test
  void aParsedFileIsStructuralNotVerifiedAndHasExactlyFiveHundredMembers() {
    Structural s = febStructural(1);

    assertThat(s.members()).hasSize(NiftyMembership.SIZE);
    assertThat(s.members().get(0).symbol()).isEqualTo("SYM1");
    assertThat(s).isInstanceOf(Snapshot.class);
    assertThat(s.sourceSha256()).matches("[0-9a-f]{64}");
  }

  @Test
  void theDigestIsOverTheRawBytesSoEquivalentTextWithOtherBytesDiffers() {
    byte[] lf = csv(1, NiftyMembership.SIZE, "EQ", HEADER);
    byte[] crlf =
        new String(lf, StandardCharsets.UTF_8)
            .replace("\n", "\r\n")
            .getBytes(StandardCharsets.UTF_8);

    Structural a = NiftyMembership.parseCsv(FEB, FEB_AS_OF, FEB_PUBLISHED, 500, null, lf);
    Structural b = NiftyMembership.parseCsv(FEB, FEB_AS_OF, FEB_PUBLISHED, 500, null, crlf);

    assertThat(a.sourceSha256()).isNotEqualTo(b.sourceSha256());
    assertThat(a.memberDigest()).isEqualTo(b.memberDigest());
  }

  @Test
  void aManifestWithTheLfDigestDoesNotVerifyTheCrlfFile() {
    byte[] lf = csv(1, NiftyMembership.SIZE, "EQ", HEADER);
    byte[] crlf =
        new String(lf, StandardCharsets.UTF_8)
            .replace("\n", "\r\n")
            .getBytes(StandardCharsets.UTF_8);
    Structural fromLf = NiftyMembership.parseCsv(FEB, FEB_AS_OF, FEB_PUBLISHED, 500, null, lf);
    Structural fromCrlf = NiftyMembership.parseCsv(FEB, FEB_AS_OF, FEB_PUBLISHED, 500, null, crlf);

    assertThatThrownBy(
            () -> NiftyMembership.verify(fromCrlf, matchingEntry(fromLf, FEB_AS_OF, null)))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("sourceSha256");
  }

  @Test
  void invalidUtf8IsRejected() {
    byte[] bad = csv(1, NiftyMembership.SIZE, "EQ", HEADER);
    bad[0] = (byte) 0xFF;

    assertThatThrownBy(
            () -> NiftyMembership.parseCsv(FEB, FEB_AS_OF, FEB_PUBLISHED, 500, null, bad))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("UTF-8");
  }

  @Test
  void aDuplicateRequiredHeaderIsRejectedNotTakenFirst() {
    byte[] dup = csv(1, NiftyMembership.SIZE, "EQ", "Company Name,Symbol,Symbol,Series,ISIN Code");

    assertThatThrownBy(
            () -> NiftyMembership.parseCsv(FEB, FEB_AS_OF, FEB_PUBLISHED, 500, null, dup))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("duplicate column Symbol");
  }

  @Test
  void aNonCanonicalSymbolIsRejectedAtTheFileAndTheMemberBoundary() {
    String text =
        new String(csv(1, NiftyMembership.SIZE, "EQ", HEADER), StandardCharsets.UTF_8)
            .replace("SYM7,", " SYM7,");
    assertThatThrownBy(() ->
            NiftyMembership.parseCsv(
                FEB, FEB_AS_OF, FEB_PUBLISHED, 500, null, text.getBytes(StandardCharsets.UTF_8)))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("non-canonical");
    assertThatThrownBy(() -> new Member("sym1", isin(1)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Member("SYM 1", isin(1)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aFileWithTheWrongCountIsRejected() {
    assertThatThrownBy(() ->
            NiftyMembership.parseCsv(
                FEB,
                FEB_AS_OF,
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
                FEB,
                FEB_AS_OF,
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
                FEB,
                FEB_AS_OF,
                FEB_PUBLISHED,
                NiftyMembership.SIZE,
                null,
                csv(1, NiftyMembership.SIZE, "EQ", "Company Name,Symbol,Series")))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("ISIN Code");
  }

  @Test
  void aDuplicateIsinInTheFileIsRejected() {
    String[] lines =
        new String(csv(1, NiftyMembership.SIZE, "EQ", HEADER), StandardCharsets.UTF_8).split("\n");
    String first = lines[1].substring(lines[1].lastIndexOf(',') + 1);
    lines[2] = lines[2].substring(0, lines[2].lastIndexOf(',') + 1) + first;
    assertThatThrownBy(() ->
            NiftyMembership.parseCsv(
                FEB,
                FEB_AS_OF,
                FEB_PUBLISHED,
                NiftyMembership.SIZE,
                null,
                String.join("\n", lines).getBytes(StandardCharsets.UTF_8)))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("duplicate ISIN");
  }

  @Test
  void aVerifiedSnapshotCannotBeConstructedDirectly() {
    assertThat(Verified.class.getDeclaredConstructors())
        .allMatch(c -> Modifier.isPrivate(c.getModifiers()));
  }

  @Test
  void aStructuralSnapshotWithAlteredMembersIsRefusedByItsOwnDigest() {
    Structural good = febStructural(1);
    List<Member> altered = new ArrayList<>(good.members());
    altered.set(0, new Member("SYM1", isin(9001)));

    assertThatThrownBy(() ->
            new Structural(
                FEB,
                FEB_AS_OF,
                FEB_PUBLISHED,
                good.sourceSha256(),
                good.memberDigest(),
                null,
                null,
                altered))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("memberDigest");
  }

  @Test
  void alteredMembersWithTheSameSourceDigestAreRefusedAgainstTheManifest() {
    Structural good = febStructural(1);
    ManifestEntry entry = matchingEntry(good, FEB_AS_OF, LocalDate.of(2014, 2, 28));
    List<Member> altered = new ArrayList<>(good.members());
    altered.set(0, new Member("SYM1", isin(9001)));
    Structural forged =
        new Structural(
            FEB,
            FEB_AS_OF,
            FEB_PUBLISHED,
            good.sourceSha256(),
            NiftyMembership.memberDigest(altered),
            null,
            null,
            altered);

    assertThatThrownBy(() -> NiftyMembership.verify(forged, entry))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("memberDigest");
  }

  @Test
  void aChangedIdentityEvidenceWithTheSameMembersAndPdfDigestIsRefused() {
    List<String> symbols = new ArrayList<>();
    List<IdentityEvidence> original = new ArrayList<>();
    for (int i = 1; i <= NiftyMembership.SIZE; i++) {
      symbols.add("SYM" + i);
      original.add(fullYear("SYM" + i, isin(i)));
    }
    // Same resolved members, same PDF digest; one extra evidence row for SYM1, valid in 2015 only.
    List<IdentityEvidence> changed = new ArrayList<>(original);
    changed.add(evidence("SYM1", isin(1), LocalDate.of(2015, 1, 1), LocalDate.of(2015, 12, 31)));

    Structural first =
        NiftyMembership.fromSymbols(
            FEB, FEB_AS_OF, FEB_PUBLISHED, PDF_SHA, 500, null, symbols, original);
    Structural second =
        NiftyMembership.fromSymbols(
            FEB, FEB_AS_OF, FEB_PUBLISHED, PDF_SHA, 500, null, symbols, changed);
    ManifestEntry entry = matchingEntry(first, FEB_AS_OF, LocalDate.of(2014, 2, 28));

    assertThat(second.memberDigest()).isEqualTo(first.memberDigest());
    assertThat(second.identityDigest()).isNotEqualTo(first.identityDigest());
    assertThatThrownBy(() -> NiftyMembership.verify(second, entry))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("identityDigest");
  }

  @Test
  void aSizeOtherThanFiveHundredOrFiveHundredOneIsNeverAccepted() {
    for (int size : new int[] {0, 499, 502}) {
      assertThatThrownBy(() ->
              NiftyMembership.parseCsv(
                  FEB, FEB_AS_OF, FEB_PUBLISHED, size, "doc:reference", csv(1, size, "EQ", HEADER)))
          .isInstanceOf(IllegalArgumentException.class);
    }
    assertThatThrownBy(() ->
            new Structural(
                FEB,
                FEB_AS_OF,
                FEB_PUBLISHED,
                PDF_SHA,
                NiftyMembership.memberDigest(List.of()),
                null,
                "doc:reference",
                List.of()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void theStandardSizeNeverCarriesASizeException() {
    assertThatThrownBy(() ->
            NiftyMembership.parseCsv(
                FEB,
                FEB_AS_OF,
                FEB_PUBLISHED,
                500,
                "doc:x",
                csv(1, NiftyMembership.SIZE, "EQ", HEADER)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("no size exception");
  }

  @Test
  void fiveHundredOneNeedsAnExceptionAndKeepsItsDistinctMembersWhenVerified() {
    assertThatThrownBy(() ->
            NiftyMembership.parseCsv(
                FEB, FEB_AS_OF, FEB_PUBLISHED, 501, null, csv(1, 501, "EQ", HEADER)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("size exception");

    Structural documented =
        NiftyMembership.parseCsv(
            FEB, FEB_AS_OF, FEB_PUBLISHED, 501, "doc:synthetic-501", csv(1, 501, "EQ", HEADER));
    assertThat(documented.members()).hasSize(501);
    Verified v = verified(documented, FEB_AS_OF, LocalDate.of(2014, 2, 28));
    assertThat(v.members()).hasSize(501);
    assertThat(v.members()).extracting(Member::isin).doesNotHaveDuplicates();
  }

  @Test
  void aFiveHundredOneExceptionForAnotherMonthDoesNotVerifyThisMonth() {
    Structural documented =
        NiftyMembership.parseCsv(
            FEB, FEB_AS_OF, FEB_PUBLISHED, 501, "doc:synthetic-501", csv(1, 501, "EQ", HEADER));
    ManifestEntry otherMonth =
        new ManifestEntry(
            YearMonth.of(2014, 3),
            documented.asOf(),
            documented.publishedOn(),
            documented.sourceSha256(),
            documented.memberDigest(),
            null,
            501,
            "doc:synthetic-501",
            FEB_AS_OF,
            LocalDate.of(2014, 2, 28),
            "manifest:mar");

    assertThatThrownBy(() -> NiftyMembership.verify(documented, otherMonth))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("month");
  }

  @Test
  void aManifestMatchVerifiesTheSnapshotAndItsEffectiveInterval() {
    Verified v = feb(LocalDate.of(2014, 2, 28));

    assertThat(v.effectiveFrom()).isEqualTo(LocalDate.of(2014, 2, 1));
    assertThat(v.effectiveTo()).isEqualTo(LocalDate.of(2014, 2, 28));
    assertThat(v.manifestRef()).isEqualTo("manifest:2014-02");
  }

  @Test
  void aHashMismatchIsRefusedNotDowngraded() {
    Structural s = febStructural(1);
    ManifestEntry wrongHash =
        new ManifestEntry(
            s.month(),
            s.asOf(),
            s.publishedOn(),
            OTHER_SHA,
            s.memberDigest(),
            null,
            500,
            null,
            FEB_AS_OF,
            LocalDate.of(2014, 2, 28),
            "manifest:feb");

    assertThatThrownBy(() -> NiftyMembership.verify(s, wrongHash))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("sourceSha256");
  }

  @Test
  void aPublicationAsOfOrSizeMismatchIsRefused() {
    Structural s = febStructural(1);
    ManifestEntry latePublished =
        new ManifestEntry(
            s.month(),
            s.asOf(),
            LocalDate.of(2014, 2, 20),
            s.sourceSha256(),
            s.memberDigest(),
            null,
            500,
            null,
            FEB_AS_OF,
            LocalDate.of(2014, 2, 28),
            "manifest:feb");
    ManifestEntry otherAsOf =
        new ManifestEntry(
            s.month(),
            LocalDate.of(2014, 2, 5),
            s.publishedOn(),
            s.sourceSha256(),
            s.memberDigest(),
            null,
            500,
            null,
            FEB_AS_OF,
            LocalDate.of(2014, 2, 28),
            "manifest:feb");

    assertThatThrownBy(() -> NiftyMembership.verify(s, latePublished))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("publishedOn");
    assertThatThrownBy(() -> NiftyMembership.verify(s, otherAsOf))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("asOf");
  }

  @Test
  void aStructuralSnapshotNeverAnswersMembership() {
    List<Snapshot> snaps = List.of(febStructural(1));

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
    assertThat(NiftyMembership.membershipAsOf(LocalDate.of(2014, 2, 11), windowed).status())
        .isEqualTo(Status.VERIFIED);
  }

  @Test
  void aMissingMonthIsMissingAndNeverCarriedForward() {
    List<Snapshot> snaps =
        List.of(
            feb(LocalDate.of(2014, 2, 28)),
            verified(
                NiftyMembership.parseCsv(
                    YearMonth.of(2014, 4),
                    LocalDate.of(2014, 4, 1),
                    LocalDate.of(2014, 4, 2),
                    500,
                    null,
                    csv(1, 500, "EQ", HEADER)),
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
                NiftyMembership.parseCsv(
                    FEB,
                    FEB_AS_OF,
                    LocalDate.of(2014, 2, 12),
                    500,
                    null,
                    csv(900, 500, "EQ", HEADER)),
                LocalDate.of(2014, 2, 1),
                LocalDate.of(2014, 2, 28)));

    assertThat(NiftyMembership.coverage(FEB, FEB, snaps).get(0).status())
        .isEqualTo(Status.CONFLICT);
    assertThat(NiftyMembership.membershipAsOf(LocalDate.of(2014, 2, 20), snaps).status())
        .isEqualTo(Status.CONFLICT);
  }

  @Test
  void transitionsReportChangesByIsinAndNeverStateAChangeDate() {
    Verified before = feb(LocalDate.of(2014, 2, 28));
    List<Member> afterMembers = new ArrayList<>(before.members());
    afterMembers.remove(0);
    afterMembers.add(new Member("NEWCO", isin(900)));
    Member renamed = afterMembers.get(0);
    afterMembers.set(0, new Member("RENAMED", renamed.isin()));
    Structural marStructural =
        new Structural(
            YearMonth.of(2014, 3),
            LocalDate.of(2014, 3, 1),
            LocalDate.of(2014, 3, 3),
            PDF_SHA,
            NiftyMembership.memberDigest(afterMembers),
            null,
            null,
            afterMembers);
    Verified after =
        NiftyMembership.verify(
            marStructural,
            new ManifestEntry(
                marStructural.month(),
                marStructural.asOf(),
                marStructural.publishedOn(),
                marStructural.sourceSha256(),
                marStructural.memberDigest(),
                null,
                500,
                null,
                LocalDate.of(2014, 3, 1),
                LocalDate.of(2014, 3, 31),
                "manifest:mar"));

    var t = NiftyMembership.transition(before, after);

    assertThat(t.adjacent()).isTrue();
    assertThat(t.added()).extracting(Member::symbol).containsExactly("NEWCO");
    assertThat(t.removed()).extracting(Member::symbol).containsExactly("SYM1");
    assertThat(t.renamed()).hasSize(1);
    assertThat(t.renamed().get(0).fromSymbol()).isEqualTo("SYM2");
    assertThat(t.renamed().get(0).toSymbol()).isEqualTo("RENAMED");
  }

  @Test
  void aTransitionAcrossNonAdjacentMonthsIsFlaggedAsNotDated() {
    Verified feb = feb(LocalDate.of(2014, 2, 28));
    Structural may =
        NiftyMembership.parseCsv(
            YearMonth.of(2014, 5),
            LocalDate.of(2014, 5, 1),
            LocalDate.of(2014, 5, 2),
            500,
            null,
            csv(1, 500, "EQ", HEADER));
    Verified mayVerified = verified(may, LocalDate.of(2014, 5, 1), LocalDate.of(2014, 5, 31));

    assertThat(NiftyMembership.transition(feb, mayVerified).adjacent()).isFalse();
  }

  @Test
  void aTransitionNeedsTimeOrder() {
    Verified feb = feb(LocalDate.of(2014, 2, 28));
    Verified mar =
        verified(
            NiftyMembership.parseCsv(
                YearMonth.of(2014, 3),
                LocalDate.of(2014, 3, 1),
                LocalDate.of(2014, 3, 3),
                500,
                null,
                csv(1, 500, "EQ", HEADER)),
            LocalDate.of(2014, 3, 1),
            LocalDate.of(2014, 3, 31));

    assertThatThrownBy(() -> NiftyMembership.transition(mar, feb))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("time order");
  }

  @Test
  void aSymbolResolvesOnlyWhenOneIsinCoversTheWholeMonthAndIsAvailable() {
    List<IdentityEvidence> ev =
        List.of(
            fullYear("SYM1", isin(1)),
            evidence("SYM2", isin(2), LocalDate.of(2014, 2, 1), LocalDate.of(2014, 2, 14)),
            evidence("SYM2", isin(902), LocalDate.of(2014, 2, 15), LocalDate.of(2014, 2, 28)),
            fullYear("SYM4", isin(4)),
            fullYear("SYM5", isin(4)));

    var res =
        NiftyMembership.resolveSymbols(
            FEB, FEB_AS_OF, List.of("SYM1", "SYM2", "SYM3", "SYM4", "SYM5"), ev);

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
  void aLateMonthOnlyMappingDoesNotResolveAnEarlySnapshot() {
    IdentityEvidence lateOnly =
        evidence("SYM1", isin(1), LocalDate.of(2014, 2, 25), LocalDate.of(2014, 2, 28));

    var res = NiftyMembership.resolveSymbols(FEB, FEB_AS_OF, List.of("SYM1"), List.of(lateOnly));

    assertThat(res.resolved()).isEmpty();
    assertThat(res.quarantined())
        .extracting(NiftyMembership.Identity::status)
        .containsExactly(IdentityStatus.UNCOVERED);
  }

  @Test
  void aRecycledSymbolAcrossTheMonthIsQuarantined() {
    List<IdentityEvidence> recycled =
        List.of(
            evidence("SYM1", isin(1), LocalDate.of(2014, 2, 1), LocalDate.of(2014, 2, 14)),
            evidence("SYM1", isin(2), LocalDate.of(2014, 2, 15), LocalDate.of(2014, 2, 28)));

    var res = NiftyMembership.resolveSymbols(FEB, FEB_AS_OF, List.of("SYM1"), recycled);

    assertThat(res.resolved()).isEmpty();
    assertThat(res.quarantined())
        .extracting(NiftyMembership.Identity::status)
        .containsExactly(IdentityStatus.AMBIGUOUS);
  }

  @Test
  void evidenceNotAvailableByTheAsOfDateIsIgnored() {
    IdentityEvidence later =
        new IdentityEvidence(
            "SYM1",
            "EQ",
            isin(1),
            LocalDate.of(2014, 2, 5),
            LocalDate.of(2010, 1, 1),
            LocalDate.of(2030, 1, 1),
            PDF_SHA);

    var res = NiftyMembership.resolveSymbols(FEB, FEB_AS_OF, List.of("SYM1"), List.of(later));

    assertThat(res.quarantined())
        .extracting(NiftyMembership.Identity::status)
        .containsExactly(IdentityStatus.UNMAPPED);
  }

  @Test
  void theResolutionKeepsTheSourceSymbolAndSeries() {
    var res =
        NiftyMembership.resolveSymbols(
            FEB, FEB_AS_OF, List.of("SYM1"), List.of(fullYear("SYM1", isin(1))));

    assertThat(res.identities()).hasSize(1);
    assertThat(res.identities().get(0).symbol()).isEqualTo("SYM1");
    assertThat(res.identities().get(0).series()).isEqualTo("EQ");
    assertThat(res.identities().get(0).status()).isEqualTo(IdentityStatus.RESOLVED);
  }

  @Test
  void aSymbolListWithAnyQuarantinedSymbolIsRefusedAsAWhole() {
    List<String> symbols = new ArrayList<>();
    List<IdentityEvidence> ev = new ArrayList<>();
    for (int i = 1; i <= NiftyMembership.SIZE; i++) {
      symbols.add("SYM" + i);
      ev.add(fullYear("SYM" + i, isin(i)));
    }
    symbols.set(10, "UNKNOWN9");

    assertThatThrownBy(() ->
            NiftyMembership.fromSymbols(
                FEB, FEB_AS_OF, FEB_PUBLISHED, OTHER_SHA, 500, null, symbols, ev))
        .isInstanceOf(RejectedSnapshotException.class)
        .hasMessageContaining("quarantined");
  }

  @Test
  void aFullyResolvedSymbolListBecomesAStructuralSnapshotBoundToItsEvidence() {
    List<String> symbols = new ArrayList<>();
    List<IdentityEvidence> ev = new ArrayList<>();
    for (int i = 1; i <= NiftyMembership.SIZE; i++) {
      symbols.add("SYM" + i);
      ev.add(fullYear("SYM" + i, isin(i)));
    }

    Structural s =
        NiftyMembership.fromSymbols(
            FEB, FEB_AS_OF, FEB_PUBLISHED, OTHER_SHA, 500, null, symbols, ev);

    assertThat(s.members()).hasSize(NiftyMembership.SIZE);
    assertThat(s.sourceSha256()).isEqualTo(OTHER_SHA);
    assertThat(s.identityDigest()).isNotBlank();
  }
}
