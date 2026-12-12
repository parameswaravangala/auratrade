package com.auratrade.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.marketdata.CorporateActionPurposeClassifier.Component;
import com.auratrade.marketdata.CorporateActionPurposeClassifier.Kind;
import com.auratrade.marketdata.CorporateActionPurposeClassifier.Result;
import com.auratrade.marketdata.CorporateActionPurposeClassifier.Status;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * Synthetic contract tests for the purpose classifier (OM-27, 10631 / 10647). Strings are the
 * purpose wording seen in the NSE export, plus constructed cases. No data is read or stored here.
 */
class CorporateActionPurposeClassifierTest {

  private static Result classify(String purpose) {
    return CorporateActionPurposeClassifier.classify(purpose);
  }

  private static Component only(Result r) {
    assertThat(r.components()).hasSize(1);
    return r.components().get(0);
  }

  private static BigDecimal scaled(BigDecimal f) {
    return f.setScale(6, RoundingMode.HALF_UP);
  }

  @Test
  void bonusOneToOneHasFactorOneHalf() {
    Component c = only(classify("Bonus 1:1"));
    assertThat(c.kind()).isEqualTo(Kind.BONUS);
    assertThat(c.status()).isEqualTo(Status.CLASSIFIED);
    assertThat(scaled(c.factor())).isEqualByComparingTo("0.500000");
  }

  @Test
  void bonusTwoToOneHasFactorOneThird() {
    // A:B = 2:1 means B/(A+B) = 1/3.
    Component c = only(classify("Bonus 2:1"));
    assertThat(scaled(c.factor())).isEqualByComparingTo("0.333333");
  }

  @Test
  void bonusWithDividendIsDecomposedIntoTwoComponents() {
    // Shape of the TCS 2018 row: bonus and dividend in one purpose string.
    Result r = classify("Bonus 1:1 /Dividend- Rs 29 Per Share");
    assertThat(r.components()).hasSize(2);
    assertThat(r.components().get(0).kind()).isEqualTo(Kind.BONUS);
    assertThat(scaled(r.components().get(0).factor())).isEqualByComparingTo("0.500000");
    assertThat(r.components().get(1).kind()).isEqualTo(Kind.DIVIDEND);
    assertThat(r.components().get(1).factor()).isNull();
    assertThat(r.fullyClassified()).isTrue();
  }

  @Test
  void agmDividendAndBonusInOneRowIsDecomposed() {
    // Shape of the INFY 2015 row.
    Result r = classify("Annual General Meeting/ Dividend - Rs 29.50/- Per Share And Bonus 1:1");
    assertThat(r.components()).extracting(Component::kind).contains(Kind.BONUS, Kind.DIVIDEND);
    assertThat(r.components()).extracting(Component::kind).doesNotContain(Kind.UNRECOGNIZED);
  }

  @Test
  void faceValueSplitFromTenToTwoHasFactorPointTwo() {
    // Synthetic face value 10 to 2, factor new/old = 0.2.
    Component c =
        only(
            classify(
                "Face Value Split (Sub-Division) - From Rs 10/- Per Share To Rs 2/- Per Share"));
    assertThat(c.kind()).isEqualTo(Kind.SPLIT);
    assertThat(c.status()).isEqualTo(Status.CLASSIFIED);
    assertThat(scaled(c.factor())).isEqualByComparingTo("0.200000");
  }

  @Test
  void abbreviatedSplitWordingIsRecognised() {
    Component c = only(classify("Fv Splt Frm Rs 10 To Rs 2"));
    assertThat(c.kind()).isEqualTo(Kind.SPLIT);
    assertThat(scaled(c.factor())).isEqualByComparingTo("0.200000");
  }

  @Test
  void splitWithoutStatedFaceValuesIsQuarantined() {
    Component c = only(classify("Stock Split"));
    assertThat(c.kind()).isEqualTo(Kind.SPLIT);
    assertThat(c.status()).isEqualTo(Status.QUARANTINED);
    assertThat(c.factor()).isNull();
    assertThat(c.reason()).contains("not stated");
  }

  @Test
  void splitThatDoesNotReduceFaceValueIsQuarantined() {
    Component c = only(classify("Split From Rs 2 To Rs 10"));
    assertThat(c.status()).isEqualTo(Status.QUARANTINED);
    assertThat(c.factor()).isNull();
  }

  @Test
  void combinedBonusAndSplitIsQuarantinedAsAWholeRow() {
    Result r = classify("Bonus 1:1 and Sub-division from Rs 10 to Rs 2");
    assertThat(r.fullyClassified()).isFalse();
    assertThat(r.components()).allMatch(c -> c.status() == Status.QUARANTINED);
    assertThat(r.components()).allMatch(c -> c.factor() == null);
  }

  @Test
  void bonusDebenturesAreNotEquityBonus() {
    Component c = only(classify("Bonus Debentures 1:2"));
    assertThat(c.kind()).isEqualTo(Kind.NON_EQUITY_BONUS);
    assertThat(c.status()).isEqualTo(Status.QUARANTINED);
    assertThat(c.factor()).isNull();
  }

  @Test
  void bonusPreferenceSharesAreNotEquityBonus() {
    Component c = only(classify("Bonus Preference Shares 1:1"));
    assertThat(c.kind()).isEqualTo(Kind.NON_EQUITY_BONUS);
    assertThat(c.status()).isEqualTo(Status.QUARANTINED);
  }

  @Test
  void bonusWithoutStatedRatioIsQuarantined() {
    Component c = only(classify("Bonus Issue"));
    assertThat(c.kind()).isEqualTo(Kind.BONUS);
    assertThat(c.status()).isEqualTo(Status.QUARANTINED);
    assertThat(c.factor()).isNull();
  }

  @Test
  void rightsIssueIsQuarantinedEvenWithAPremium() {
    // Rights 7:50 @ Premium Rs.59/- needs the verified issue price, not the premium alone.
    Component c = only(classify("Rights 7:50 @ Premium Rs.59/-"));
    assertThat(c.kind()).isEqualTo(Kind.RIGHTS);
    assertThat(c.status()).isEqualTo(Status.QUARANTINED);
    assertThat(c.factor()).isNull();
  }

  @Test
  void schemeOfArrangementIsQuarantined() {
    Component c = only(classify("Scheme of Arrangement"));
    assertThat(c.kind()).isEqualTo(Kind.SCHEME_OF_ARRANGEMENT);
    assertThat(c.status()).isEqualTo(Status.QUARANTINED);
  }

  @Test
  void demergerIsQuarantined() {
    Component c = only(classify("Demerger of Undertaking"));
    assertThat(c.kind()).isEqualTo(Kind.MERGER_OR_DEMERGER);
    assertThat(c.status()).isEqualTo(Status.QUARANTINED);
  }

  @Test
  void buybackIsClassifiedWithoutAFactor() {
    Component c = only(classify("Buy Back of Equity Shares"));
    assertThat(c.kind()).isEqualTo(Kind.BUYBACK);
    assertThat(c.status()).isEqualTo(Status.CLASSIFIED);
    assertThat(c.factor()).isNull();
  }

  @Test
  void interimDividendIsClassifiedWithoutAFactor() {
    Component c = only(classify("Interim Dividend Re.0.10 Per Share"));
    assertThat(c.kind()).isEqualTo(Kind.DIVIDEND);
    assertThat(c.status()).isEqualTo(Status.CLASSIFIED);
    assertThat(c.factor()).isNull();
  }

  @Test
  void annualGeneralMeetingAloneIsInformational() {
    Component c = only(classify("Annual General Meeting"));
    assertThat(c.kind()).isEqualTo(Kind.AGM_INFORMATIONAL);
    assertThat(c.status()).isEqualTo(Status.CLASSIFIED);
    assertThat(c.factor()).isNull();
  }

  @Test
  void blankAndDashPurposesAreQuarantined() {
    for (String blank : Arrays.asList("", "   ", "-", null)) {
      Result r = classify(blank);
      assertThat(r.fullyClassified()).as("purpose '%s'", blank).isFalse();
      assertThat(r.components().get(0).status()).isEqualTo(Status.QUARANTINED);
    }
  }

  @Test
  void unknownPurposeIsQuarantinedNotGuessed() {
    Component c = only(classify("Miscellaneous corporate notice"));
    assertThat(c.kind()).isEqualTo(Kind.UNRECOGNIZED);
    assertThat(c.status()).isEqualTo(Status.QUARANTINED);
  }

  @Test
  void rawPurposeIsPreservedVerbatim() {
    String raw = "  Bonus 1:1 /Dividend- Rs 29 Per Share  ";
    assertThat(classify(raw).rawPurpose()).isEqualTo(raw);
  }

  @Test
  void keywordAloneNeverProducesAFactorWithoutAStatedRatio() {
    // A split keyword with no face values must not yield a factor.
    Result r = classify("Sub-division");
    assertThat(r.components()).allMatch(c -> c.factor() == null);
  }

  @Test
  void uncertainOrMultipleBonusTermsNeverProduceFactors() {
    for (String purpose :
        Arrays.asList(
            "Bonus 1:1 cancelled",
            "Proposed Bonus 1:1",
            "Bonus 1:1 revised to Bonus 2:1",
            "Bonus 1:1 / Bonus 2:1",
            "Bonus 1:1 or 2:1",
            "Recommended Bonus 1:1",
            "Bonus 1:1 deferred",
            "Split Preference Shares From Rs 10 To Rs 2",
            "Split From Rs 10 To Rs 5 / Split From Rs 5 To Rs 2",
            "Bonus 1:1 / Rights 7:50",
            "Bonus 1:1 / Scheme of Arrangement")) {
      Result r = classify(purpose);
      assertThat(r.fullyClassified()).as(purpose).isFalse();
      assertThat(r.components()).as(purpose).allMatch(c -> c.factor() == null);
    }
  }

  @Test
  void emptyResultIsNotFullyClassified() {
    assertThat(new Result("", java.util.List.of()).fullyClassified()).isFalse();
  }
}
