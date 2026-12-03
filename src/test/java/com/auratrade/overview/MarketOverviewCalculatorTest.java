package com.auratrade.overview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auratrade.marketdata.Candle;
import com.auratrade.overview.MarketOverview.Breadth;
import com.auratrade.overview.MarketOverview.Condition;
import com.auratrade.overview.MarketOverview.MarketStatus;
import com.auratrade.overview.MarketOverviewCalculator.SectorDef;
import com.auratrade.overview.MarketOverviewCalculator.Settings;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Test;

class MarketOverviewCalculatorTest {

  private static final LocalDate START = LocalDate.parse("2025-01-01");
  private static final Instant NOW = Instant.parse("2026-01-23T14:00:00Z");

  private static final Settings SETTINGS =
      new Settings(
          "NIFTY",
          List.of("NIFTY", "BANKNIFTY"),
          "INDIA VIX",
          List.of(
              new SectorDef("Alpha", "ALPHA"),
              new SectorDef("Beta", "BETA"),
              new SectorDef("Gamma", "GAMMA")));

  /** One bar per calendar day (weekends do not matter to the calculator). */
  static List<Candle> bars(int n, IntFunction<String> close) {
    List<Candle> out = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      BigDecimal c = new BigDecimal(close.apply(i));
      out.add(Candle.daily(START.plusDays(i), c, c, c, c, 0));
    }
    return out;
  }

  static final Breadth BROAD =
      MarketOverviewRepository.count(
          START.plusDays(259),
          List.of(
              row("110", "100", "105"),
              row("110", "100", "105"),
              row("110", "100", "105"),
              row("90", "100", "95")));

  static MarketOverviewRepository.Row row(String close, String prev, String sma) {
    return new MarketOverviewRepository.Row(
        new BigDecimal(close), new BigDecimal(prev), new BigDecimal(sma), 50);
  }

  private Map<String, List<Candle>> market() {
    Map<String, List<Candle>> m = new HashMap<>();
    m.put("NIFTY", bars(260, i -> String.valueOf(1000 + i * 2)));
    m.put("ALPHA", bars(260, i -> String.valueOf(400 + i))); // rising, +1 on the day
    m.put("BETA", bars(260, i -> String.valueOf(900 - i))); // falling
    // VIX: high for a year, low on the last session.
    m.put("INDIA VIX", bars(260, i -> i == 259 ? "11" : String.valueOf(15 + (i % 5))));
    return m;
  }

  @Test
  void bullishMarketWithBroadBreadthAndALeadingSector() {
    var o =
        MarketOverviewCalculator.compute(
            SETTINGS, market(), BROAD, MarketStatus.CLOSED, NOW, "FAKE");

    assertThat(o.session()).isEqualTo(START.plusDays(259));
    assertThat(o.regime().label()).isEqualTo("BULLISH");
    assertThat(o.regime().conditions())
        .extracting(Condition::id, Condition::met)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("index_above_ema20", true),
            org.assertj.core.groups.Tuple.tuple("index_above_ema50", true),
            org.assertj.core.groups.Tuple.tuple("index_above_ema200", true),
            org.assertj.core.groups.Tuple.tuple("breadth", true),
            org.assertj.core.groups.Tuple.tuple("sectors", true), // 1 of 2 above: half counts
            org.assertj.core.groups.Tuple.tuple("volatility", true));
    assertThat(o.regime().met()).isEqualTo(6);
    assertThat(o.regime().known()).isEqualTo(6);

    assertThat(o.sectors())
        .extracting(MarketOverview.SectorMove::symbol)
        .containsExactly("ALPHA", "BETA", "GAMMA"); // best first, unloaded last
    assertThat(o.sectors().get(2).loaded()).isFalse();

    assertThat(o.indices().get(0).label()).isEqualTo("NIFTY 50");
    assertThat(o.indices().get(0).close()).isEqualByComparingTo("1518");
    assertThat(o.indices().get(0).change()).isEqualByComparingTo("2");
    assertThat(o.indices().get(0).spark()).hasSize(MarketOverviewCalculator.SPARK);
    assertThat(o.indices().get(1).loaded()).isFalse();

    assertThat(o.story().headline()).isEqualTo("Uptrend intact with broad buying; Alpha leads");
    assertThat(o.story().body())
        .contains("NIFTY 50 closed at 1518.00 on " + START.plusDays(259) + ", +0.13% on the day.")
        .contains("3 shares advanced and 1 declined (75.0% advancing)")
        .contains("Strongest sectors: Alpha +0.15%, Beta -0.16%. Weakest: Beta -0.16%.")
        .contains("at or below its 1-year median")
        .contains("Regime BULLISH: 6 of 6 conditions with data hold.");
    assertThat(o.story().tags())
        .extracting(MarketOverview.Tag::label)
        .containsExactly("BULLISH", "Broad buying", "Alpha leads", "Volatility calm");
    assertThat(o.caveats()).anyMatch(c -> c.equals("Not loaded yet: BANKNIFTY, GAMMA."));
  }

  @Test
  void missingInputsAreUnknownNotFalse() {
    Map<String, List<Candle>> m = new HashMap<>();
    m.put("NIFTY", bars(30, i -> String.valueOf(1000 - i)));

    var o = MarketOverviewCalculator.compute(SETTINGS, m, null, MarketStatus.OPEN, NOW, "FAKE");

    assertThat(o.regime().label()).isEqualTo("UNAVAILABLE");
    assertThat(o.regime().conditions())
        .extracting(Condition::id, Condition::met)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("index_above_ema20", false),
            org.assertj.core.groups.Tuple.tuple("index_above_ema50", null),
            org.assertj.core.groups.Tuple.tuple("index_above_ema200", null),
            org.assertj.core.groups.Tuple.tuple("breadth", null),
            org.assertj.core.groups.Tuple.tuple("sectors", null),
            org.assertj.core.groups.Tuple.tuple("volatility", null));
    assertThat(o.regime().known()).isEqualTo(1);
    assertThat(o.story().headline()).isEqualTo("Regime not available");
    assertThat(o.volatility().loaded()).isFalse();
  }

  @Test
  void noSectorGainingIsSaid() {
    Map<String, List<Candle>> m = market();
    m.put("ALPHA", bars(260, i -> String.valueOf(800 - i)));

    var o = MarketOverviewCalculator.compute(SETTINGS, m, BROAD, MarketStatus.OPEN, NOW, "FAKE");

    assertThat(o.story().headline()).endsWith("; no sector gained");
    assertThat(o.regime().conditions().get(4).met()).isFalse();
  }

  @Test
  void elevatedVolatilityFailsItsCondition() {
    Map<String, List<Candle>> m = market();
    m.put("INDIA VIX", bars(260, i -> i == 259 ? "30" : "15"));

    var o = MarketOverviewCalculator.compute(SETTINGS, m, BROAD, MarketStatus.OPEN, NOW, "FAKE");

    assertThat(o.regime().conditions().get(5).met()).isFalse();
    assertThat(o.regime().conditions().get(5).evidence())
        .isEqualTo("INDIA VIX 30.00 vs 1-year median 15.00");
    assertThat(o.story().tags())
        .extracting(MarketOverview.Tag::label)
        .contains("Volatility elevated");
  }

  @Test
  void olderIndexSessionsAreFlagged() {
    Map<String, List<Candle>> m = market();
    m.put("BANKNIFTY", bars(250, i -> "100"));

    var o = MarketOverviewCalculator.compute(SETTINGS, m, BROAD, MarketStatus.OPEN, NOW, "FAKE");

    assertThat(o.caveats())
        .anyMatch(c -> c.startsWith("Older than " + o.session() + ": BANKNIFTY ("));
  }

  @Test
  void withoutTheRegimeIndexThereIsNoOverview() {
    assertThatThrownBy(() ->
            MarketOverviewCalculator.compute(
                SETTINGS, Map.of(), null, MarketStatus.OPEN, NOW, "FAKE"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("NIFTY has no stored daily candles");
  }

  @Test
  void breadthSkipsPossibleCorporateActionsAndShortHistory() {
    var b =
        MarketOverviewRepository.count(
            START,
            List.of(
                row("110", "100", "100"),
                row("50", "100", "100"), // -50%: possible split, skipped
                new MarketOverviewRepository.Row(
                    new BigDecimal("100"), null, null, 1), // first bar, skipped
                new MarketOverviewRepository.Row(
                    new BigDecimal("100"), new BigDecimal("100"), new BigDecimal("90"), 20)));

    assertThat(b.advances()).isEqualTo(1);
    assertThat(b.unchanged()).isEqualTo(1);
    assertThat(b.skipped()).isEqualTo(2);
    assertThat(b.withSma50()).isEqualTo(1); // the 20-session share has no 50-day average
    assertThat(b.advancingPct()).isEqualByComparingTo("50.0");
    assertThat(b.aboveSma50Pct()).isEqualByComparingTo("100.0");
  }

  @Test
  void sectorEntriesAreLabelEqualsSymbol() {
    assertThat(OverviewConfig.sectors(List.of(" IT = NIFTY IT", "", "Banking=BANKNIFTY")))
        .containsExactly(new SectorDef("IT", "NIFTY IT"), new SectorDef("Banking", "BANKNIFTY"));
    assertThatThrownBy(() -> OverviewConfig.sectors(List.of("NIFTY IT")))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
