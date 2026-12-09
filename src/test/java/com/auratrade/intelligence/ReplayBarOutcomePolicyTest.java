package com.auratrade.intelligence;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.marketdata.Candle;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class ReplayBarOutcomePolicyTest {
  private static BigDecimal p(String value) {
    return new BigDecimal(value);
  }

  private static Candle bar(String open, String high, String low, String close) {
    return new Candle(Instant.EPOCH, p(open), p(high), p(low), p(close), 100);
  }

  @Test
  void entryRequiresCloseWithinRangeNotJustHigh() {
    assertThat(ReplayBarOutcomePolicy.entry(bar("99", "103", "98", "99"), p("100"), p("101")))
        .isEmpty();
    assertThat(ReplayBarOutcomePolicy.entry(bar("99", "103", "98", "100"), p("100"), p("101")))
        .contains(new ReplayBarOutcomePolicy.Decision("ENTRY_CLOSE", p("100")));
  }

  @Test
  void ambiguousBarHasNoInventedExitPrice() {
    assertThat(
            ReplayBarOutcomePolicy.exit(bar("100", "110", "90", "101"), p("95"), p("105"), false))
        .contains(new ReplayBarOutcomePolicy.Decision("AMBIGUOUS", null));
  }

  @Test
  void gapThroughStopUsesObservedOpen() {
    assertThat(ReplayBarOutcomePolicy.exit(bar("90", "110", "89", "100"), p("95"), p("105"), false))
        .contains(new ReplayBarOutcomePolicy.Decision("STOP_GAP", p("90")));
  }
}
