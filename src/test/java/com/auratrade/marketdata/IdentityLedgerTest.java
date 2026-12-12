package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.marketdata.IdentityLedger.Ambiguous;
import com.auratrade.marketdata.IdentityLedger.Interval;
import com.auratrade.marketdata.IdentityLedger.Resolved;
import com.auratrade.marketdata.IdentityLedger.Unresolved;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Synthetic contract tests for the identity ledger (OM-27, 10635). No data is read here. */
class IdentityLedgerTest {

  private static final Instant EARLY = Instant.parse("2015-01-01T00:00:00Z");
  private static final Instant LATE = Instant.parse("2020-01-01T00:00:00Z");

  private static LocalDate d(String s) {
    return LocalDate.parse(s);
  }

  private static Interval iv(
      String id, String isin, String symbol, String series, String from, String to, Instant known) {
    return new Interval(id, isin, symbol, series, d(from), to == null ? null : d(to), known);
  }

  @Test
  void emptyLedgerFailsClosed() {
    var ledger = IdentityLedger.of(List.of());
    assertThat(ledger.resolveBySymbol("RELIANCE", "EQ", d("2017-01-02"), LATE))
        .isInstanceOf(Unresolved.class);
    assertThat(ledger.resolveByIsin("INE002A01018", d("2017-01-02"), LATE))
        .isInstanceOf(Unresolved.class);
  }

  @Test
  void resolvesWithinItsWindowAndNotOutside() {
    var ledger =
        IdentityLedger.of(
            List.of(
                iv("SEC-1", "INE002A01018", "RELIANCE", "EQ", "2014-01-01", "2019-01-01", EARLY)));
    assertThat(ledger.resolveBySymbol("RELIANCE", "EQ", d("2017-06-01"), LATE))
        .isEqualTo(new Resolved("SEC-1"));
    assertThat(ledger.resolveBySymbol("RELIANCE", "EQ", d("2019-01-01"), LATE))
        .isInstanceOf(Unresolved.class);
    assertThat(ledger.resolveBySymbol("RELIANCE", "EQ", d("2013-12-31"), LATE))
        .isInstanceOf(Unresolved.class);
  }

  @Test
  void renameWithSameIsinKeepsTheSameSecurityId() {
    // Old symbol before the rename, new symbol after, one security ID throughout.
    var ledger =
        IdentityLedger.of(
            List.of(
                iv("SEC-7", "INE111A01025", "OLDNAME", "EQ", "2014-01-01", "2016-06-01", EARLY),
                iv("SEC-7", "INE111A01025", "NEWNAME", "EQ", "2016-06-01", null, EARLY)));
    assertThat(ledger.resolveBySymbol("OLDNAME", "EQ", d("2015-05-01"), LATE))
        .isEqualTo(new Resolved("SEC-7"));
    assertThat(ledger.resolveBySymbol("NEWNAME", "EQ", d("2017-05-01"), LATE))
        .isEqualTo(new Resolved("SEC-7"));
    assertThat(ledger.resolveByIsin("INE111A01025", d("2017-05-01"), LATE))
        .isEqualTo(new Resolved("SEC-7"));
  }

  @Test
  void recycledSymbolResolvesToDifferentSecuritiesOnDifferentDates() {
    // The same symbol belongs to two securities in non-overlapping windows.
    var ledger =
        IdentityLedger.of(
            List.of(
                iv("SEC-A", "INE100A01010", "ABCL", "EQ", "2014-01-01", "2016-01-01", EARLY),
                iv("SEC-B", "INE200B01010", "ABCL", "EQ", "2016-01-01", null, EARLY)));
    assertThat(ledger.resolveBySymbol("ABCL", "EQ", d("2015-03-01"), LATE))
        .isEqualTo(new Resolved("SEC-A"));
    assertThat(ledger.resolveBySymbol("ABCL", "EQ", d("2017-03-01"), LATE))
        .isEqualTo(new Resolved("SEC-B"));
  }

  @Test
  void overlappingWindowsForOneSymbolUnderTwoSecuritiesAreRejectedAtBuild() {
    assertThatThrownBy(() ->
            IdentityLedger.of(
                List.of(
                    iv("SEC-A", "INE100A01010", "DUP", "EQ", "2014-01-01", "2018-01-01", EARLY),
                    iv("SEC-B", "INE200B01010", "DUP", "EQ", "2017-01-01", null, EARLY))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("overlapping");
  }

  @Test
  void changedIsinIsANewSecurityWithNoImplicitMerge() {
    // A new ISIN under the same symbol is a different security ID. Nothing merges them.
    var ledger =
        IdentityLedger.of(
            List.of(
                iv("SEC-OLD", "INE300C01010", "CHG", "EQ", "2014-01-01", "2017-01-01", EARLY),
                iv("SEC-NEW", "INE400D01010", "CHG", "EQ", "2017-01-01", null, EARLY)));
    assertThat(ledger.resolveByIsin("INE300C01010", d("2015-01-01"), LATE))
        .isEqualTo(new Resolved("SEC-OLD"));
    assertThat(ledger.resolveByIsin("INE300C01010", d("2018-01-01"), LATE))
        .isInstanceOf(Unresolved.class);
    assertThat(ledger.resolveByIsin("INE400D01010", d("2018-01-01"), LATE))
        .isEqualTo(new Resolved("SEC-NEW"));
  }

  @Test
  void beToEqSeriesTransitionIsNotMatchedAcrossSeries() {
    var ledger =
        IdentityLedger.of(
            List.of(
                iv("SEC-9", "INE500E01010", "TRN", "BE", "2014-01-01", "2016-01-01", EARLY),
                iv("SEC-9", "INE500E01010", "TRN", "EQ", "2016-01-01", null, EARLY)));
    assertThat(ledger.resolveBySymbol("TRN", "BE", d("2015-01-01"), LATE))
        .isEqualTo(new Resolved("SEC-9"));
    // EQ on a date before its window: unresolved, not borrowed from the BE window.
    assertThat(ledger.resolveBySymbol("TRN", "EQ", d("2015-01-01"), LATE))
        .isInstanceOf(Unresolved.class);
  }

  @Test
  void suspensionWithoutDelistingKeepsTheWindowOpen() {
    // A suspension is not a delisting: no end date is inferred from it.
    var ledger =
        IdentityLedger.of(
            List.of(iv("SEC-S", "INE600F01010", "SUS", "EQ", "2014-01-01", null, EARLY)));
    assertThat(ledger.resolveBySymbol("SUS", "EQ", d("2018-06-01"), LATE))
        .isEqualTo(new Resolved("SEC-S"));
  }

  @Test
  void lateCorrectionIsInvisibleToAnEarlierKnownAtQuery() {
    // A correction for 2017 onward was only learned in mid-2016. A query known as of 2015 must
    // not see it, while a query known after 2016 must.
    Instant learnedMid2016 = Instant.parse("2016-06-01T00:00:00Z");
    var ledger =
        IdentityLedger.of(
            List.of(
                iv("SEC-L", "INE700G01010", "LATE", "EQ", "2014-01-01", "2017-01-01", EARLY),
                iv("SEC-M", "INE800H01010", "LATE", "EQ", "2017-01-01", null, learnedMid2016)));
    Instant asked2015 = Instant.parse("2015-06-01T00:00:00Z");
    assertThat(ledger.resolveBySymbol("LATE", "EQ", d("2018-01-01"), asked2015))
        .isInstanceOf(Unresolved.class);
    assertThat(ledger.resolveBySymbol("LATE", "EQ", d("2018-01-01"), LATE))
        .isEqualTo(new Resolved("SEC-M"));
  }

  @Test
  void rejectsAWindowThatEndsBeforeItStarts() {
    assertThatThrownBy(
            () -> iv("SEC-X", "INE900I01010", "BAD", "EQ", "2016-01-01", "2015-01-01", EARLY))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void ambiguousResultCarriesAllCandidates() {
    // Two different securities under the same ISIN on the same day: report ambiguity, do not pick.
    var ledger =
        IdentityLedger.of(
            List.of(
                iv("SEC-P", "INE999J01010", "P1", "EQ", "2014-01-01", null, EARLY),
                iv("SEC-Q", "INE999J01010", "Q1", "EQ", "2014-01-01", null, EARLY)));
    assertThat(ledger.resolveByIsin("INE999J01010", d("2015-01-01"), LATE))
        .isInstanceOfSatisfying(
            Ambiguous.class,
            a -> assertThat(a.securityIds()).containsExactlyInAnyOrder("SEC-P", "SEC-Q"));
  }
  @Test
  void supersededIdentityRemainsVisibleOnlyBeforeCorrection() {
    Instant correction = Instant.parse("2016-06-01T00:00:00Z");
    var original =
        new Interval("SEC-A", "INE100A01010", "ABC", "EQ", d("2014-01-01"), null,
            EARLY, correction);
    var revised =
        new Interval("SEC-B", "INE200B01010", "ABC", "EQ", d("2014-01-01"), null,
            correction, null);
    var ledger = IdentityLedger.of(List.of(original, revised));
    assertThat(ledger.resolveBySymbol("ABC", "EQ", d("2015-03-01"), EARLY))
        .isEqualTo(new Resolved("SEC-A"));
    assertThat(ledger.resolveBySymbol("ABC", "EQ", d("2015-03-01"), correction))
        .isEqualTo(new Resolved("SEC-B"));
    assertThat(ledger.resolveByIsin("INE100A01010", d("2015-03-01"), correction))
        .isInstanceOf(Unresolved.class);
  }

  @Test
  void conflictingIsinsAcrossSymbolsAreRejected() {
    assertThatThrownBy(() ->
            IdentityLedger.of(
                List.of(
                    iv("SEC-A", "INE100A01010", "ABC", "EQ", "2014-01-01", null, EARLY),
                    iv("SEC-A", "INE200B01010", "XYZ", "EQ", "2014-01-01", null, EARLY))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("conflicting ISINs");
  }

  @Test
  void blankIdentityAndInvalidKnowledgeWindowAreRejected() {
    assertThatThrownBy(() -> iv(" ", "INE100A01010", "ABC", "EQ", "2014-01-01", null, EARLY))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new Interval("SEC-A", "INE100A01010", "ABC", "EQ", d("2014-01-01"), null,
                EARLY, EARLY))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("knownUntil");
  }
}
