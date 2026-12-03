package com.auratrade.overview;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.selection.DiscoveryScorer;
import com.auratrade.selection.OpportunityDiscoveryService.Run;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Synthetic symbols, scores and closes only. */
class OpportunityBoardTest {

  // 2026-01-23 is a Friday, 2026-01-22 the Thursday before.
  static final LocalDate SESSION = LocalDate.parse("2026-01-23");
  static final LocalDate PREVIOUS = LocalDate.parse("2026-01-22");
  static final TagEvidence EVIDENCE = TagEvidence.parse(TagEvidenceTest.SYNTHETIC);

  static DiscoveryScorer.Result share(String symbol, String score, String... tags) {
    return new DiscoveryScorer.Result(
        symbol.hashCode(),
        symbol,
        symbol + " Ltd",
        new BigDecimal(score),
        List.of(tags),
        List.of(new DiscoveryScorer.Factor("trend", BigDecimal.TEN, BigDecimal.ONE, "synthetic")),
        List.of("volume"),
        null,
        null,
        null,
        null,
        null,
        null);
  }

  static Run run(LocalDate asOf, DiscoveryScorer.Result... qualified) {
    return new Run(
        asOf,
        "FAKE",
        100,
        Map.of(),
        80,
        new BigDecimal("60"),
        qualified.length,
        List.of(qualified));
  }

  static List<Candle> closes(LocalDate last, String... values) {
    List<Candle> out = new ArrayList<>();
    for (int i = 0; i < values.length; i++) {
      BigDecimal c = new BigDecimal(values[i]);
      out.add(Candle.daily(last.minusDays(values.length - 1 - i), c, c, c, c, 0));
    }
    return out;
  }

  @Test
  void picksTheBestOverallAndTheBestOfEachTagSoEveryFilterHasCards() {
    List<DiscoveryScorer.Result> shares = new ArrayList<>();
    IntStream.range(0, 8)
        .forEach(i -> shares.add(share("TOP" + i, "90", DiscoveryScorer.VOLUME_EXPANSION)));
    shares.add(share("LATE", "61", DiscoveryScorer.TREND_REVERSAL));

    var picked =
        OpportunityBoardCalculator.select(
            run(SESSION, shares.toArray(DiscoveryScorer.Result[]::new)));

    assertThat(picked)
        .extracting(r -> r.result().symbol())
        .containsExactly("TOP0", "TOP1", "TOP2", "TOP3", "TOP4", "LATE");
    assertThat(picked.get(5).rank()).isEqualTo(9);
  }

  @Test
  void ranksAgainstThePreviousSessionAndMarksNewShares() {
    var today =
        run(
            SESSION,
            share("RISER", "90", "alpha"),
            share("FALLER", "80", "beta"),
            share("NEWBIE", "70", "alpha", "beta"));
    var before = run(PREVIOUS, share("FALLER", "95"), share("OTHER", "85"), share("RISER", "75"));

    var board =
        OpportunityBoardCalculator.assemble(
            today,
            Optional.of(before),
            PREVIOUS,
            OpportunityBoardCalculator.select(today),
            Map.of("RISER", closes(SESSION, "100", "110")),
            EVIDENCE,
            Instant.EPOCH,
            List.of());

    var cards = board.cards();
    assertThat(cards.get(0).rankChange()).isEqualTo(2); // 3rd -> 1st
    assertThat(cards.get(1).rankChange()).isEqualTo(-1); // 1st -> 2nd
    assertThat(cards.get(2).previousRank()).isNull();
    assertThat(cards.get(2).newToday()).isTrue();
    assertThat(board.engine().newToday()).isEqualTo(1);
    assertThat(board.previousSession()).isEqualTo(PREVIOUS);

    // The best measured tag of the card, never an invented probability.
    assertThat(cards.get(2).bestTag().tag()).isEqualTo("alpha");
    assertThat(cards.get(0).price().close()).isEqualByComparingTo("110");
    assertThat(cards.get(0).price().changePct()).isEqualByComparingTo("10.00");
    assertThat(cards.get(0).price().spark()).hasSize(2);
    assertThat(cards.get(1).price()).isNull();
    assertThat(board.caveats()).anyMatch(c -> c.contains("No stored closes for: FALLER, NEWBIE"));
  }

  @Test
  void withoutAPreviousRunNoShareIsCalledNewAndTheCountIsUnknown() {
    var today = run(SESSION, share("ALPHA", "90", "alpha"));

    var board =
        OpportunityBoardCalculator.assemble(
            today,
            Optional.empty(),
            null,
            OpportunityBoardCalculator.select(today),
            Map.of("ALPHA", closes(PREVIOUS, "100", "101")),
            EVIDENCE,
            Instant.EPOCH,
            List.of("Rank change unavailable: test"));

    assertThat(board.cards().get(0).newToday()).isFalse();
    assertThat(board.cards().get(0).rankChange()).isNull();
    assertThat(board.engine().newToday()).isNull();
    assertThat(board.previousSession()).isNull();
    assertThat(board.engine().tagCounts()).containsEntry("alpha", 1);
    assertThat(board.caveats())
        .contains("Rank change unavailable: test")
        .anyMatch(c -> c.contains("older than the session for: ALPHA"));
  }

  @Test
  void theServiceRanksThePreviousTradingDayAndReadsClosesForTheCardsOnly() {
    Map<Optional<LocalDate>, Run> runs = new HashMap<>();
    runs.put(Optional.empty(), run(SESSION, share("ALPHA", "90", "alpha")));
    runs.put(Optional.of(PREVIOUS), run(PREVIOUS, share("ALPHA", "90")));
    List<List<String>> asked = new ArrayList<>();
    var service =
        new OpportunityBoardService(
            runs::get,
            (symbols, asOf, lookback) -> {
              asked.add(symbols);
              return Map.of();
            },
            new TradingCalendar(Set.of(), Set.of(), Set.of(2026)),
            Clock.fixed(Instant.parse("2026-01-23T12:00:00Z"), ZoneOffset.UTC),
            EVIDENCE);

    var board = service.board();

    assertThat(board.cards().get(0).rankChange()).isZero();
    assertThat(asked).containsExactly(List.of("ALPHA"));
  }

  @Test
  void anUncoveredCalendarLeavesRankChangesOutInsteadOfGuessing() {
    var service =
        new OpportunityBoardService(
            session -> run(SESSION, share("ALPHA", "90", "alpha")),
            (symbols, asOf, lookback) -> Map.of(),
            new TradingCalendar(Set.of(), Set.of(), Set.of(2025)),
            Clock.fixed(Instant.parse("2026-01-23T12:00:00Z"), ZoneOffset.UTC),
            EVIDENCE);

    var board = service.board();

    assertThat(board.engine().newToday()).isNull();
    assertThat(board.caveats()).anyMatch(c -> c.startsWith("Rank change unavailable"));
  }
}
