package com.auratrade.overview;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.overview.MarketOverview.MarketStatus;
import com.auratrade.overview.MarketOverviewCalculator.Settings;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Synthetic data only. */
class GroundedCopilotTest {

  @Test
  void numbersFromTheFactsPassInAnyCommonFormatAndInventedOnesAreFlagged() {
    String facts = "NIFTY 50 closed at 25670.25 (-0.86%); 1361 shares scanned; hit rate 50.4%";
    String answer =
        "NIFTY fell 0.86% to 25,670.25. Of 1,361 shares, about 50% qualified."
            + " 1. Expect 27,000 by March, a 5.2% gain. Top 3 picks.";

    assertThat(GroundedCopilot.unverifiedNumbers(answer, facts)).containsExactly("27,000", "5.2");
  }

  @Test
  void aNumberTheQuestionSuppliedIsStillFlaggedWhenTheFactsLackIt() {
    assertThat(GroundedCopilot.unverifiedNumbers("NIFTY will reach 30000", "NIFTY closed at 25670"))
        .containsExactly("30000");
  }

  @Test
  void roundedNumbersFromTheFactsAreAccepted() {
    assertThat(GroundedCopilot.unverifiedNumbers("about 50.4% and 25670", "50.42 and 25670.25"))
        .isEmpty();
  }

  @Test
  void numbersInsideIdentifiersAreNotNumbers() {
    assertThat(GroundedCopilot.unverifiedNumbers("above EMA200 and EMA50", "nothing")).isEmpty();
  }

  @Test
  void theFactSheetSaysWhatIsMissingInsteadOfLeavingItOut() {
    var health = new StrategyHealth(Instant.EPOCH, List.of(), List.of(), List.of());

    var facts = GroundedCopilot.facts(Optional.empty(), Optional.empty(), health);

    assertThat(facts)
        .containsExactly(
            "Market overview: not computed yet", "Opportunity board: not computed yet");
  }

  @Test
  void theFactSheetCarriesTheOverviewNumbers() {
    var overview =
        MarketOverviewCalculator.compute(
            new Settings("NIFTY", List.of("NIFTY"), null, List.of()),
            Map.of("NIFTY", MarketOverviewCalculatorTest.bars(260, i -> String.valueOf(1000 + i))),
            null,
            MarketStatus.CLOSED,
            Instant.EPOCH,
            "FAKE");
    var health = new StrategyHealth(Instant.EPOCH, List.of(), List.of(), List.of());

    var facts = GroundedCopilot.facts(Optional.of(overview), Optional.empty(), health);

    assertThat(facts).anyMatch(f -> f.startsWith("Regime "));
    assertThat(facts).anyMatch(f -> f.startsWith("NIFTY 50 closed at 1259"));
    assertThat(facts).anyMatch(f -> f.startsWith("Market story: "));
  }
}
