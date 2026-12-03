package com.auratrade.overview;

import com.auratrade.marketdata.Candle;
import com.auratrade.overview.OpportunityBoard.Card;
import com.auratrade.overview.OpportunityBoard.Engine;
import com.auratrade.overview.OpportunityBoard.Factor;
import com.auratrade.overview.OpportunityBoard.Price;
import com.auratrade.selection.DiscoveryScorer;
import com.auratrade.selection.OpportunityDiscoveryService.Run;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;

/** Builds the opportunity board from discovery runs and stored closes. Pure; no I/O. */
final class OpportunityBoardCalculator {

  /** Cards per group: the best overall, and the best of each tag, so every filter has cards. */
  static final int PER_GROUP = 5;

  /** Closes in a card's sparkline. */
  static final int SPARK = 30;

  private OpportunityBoardCalculator() {}

  /** A qualifying share and its 1-based rank in today's run. */
  record Ranked(int rank, DiscoveryScorer.Result result) {}

  /** The best {@link #PER_GROUP} overall plus the best of each tag, in rank order. */
  static List<Ranked> select(Run today) {
    List<DiscoveryScorer.Result> all = today.candidates();
    TreeSet<Integer> picked = new TreeSet<>();
    for (int i = 0; i < Math.min(PER_GROUP, all.size()); i++) picked.add(i);
    for (String tag : DiscoveryScorer.PATTERN_RULES.keySet()) {
      int n = 0;
      for (int i = 0; i < all.size() && n < PER_GROUP; i++) {
        if (all.get(i).strategyPatterns().contains(tag)) {
          picked.add(i);
          n++;
        }
      }
    }
    return picked.stream().map(i -> new Ranked(i + 1, all.get(i))).toList();
  }

  static OpportunityBoard assemble(
      Run today,
      Optional<Run> previous,
      LocalDate previousSession,
      List<Ranked> picked,
      Map<String, List<Candle>> bars,
      TagEvidence evidence,
      Instant now,
      List<String> notes) {
    List<String> caveats = new ArrayList<>(notes);
    Map<String, Integer> previousRanks = new HashMap<>();
    previous.ifPresent(p -> {
      for (int i = 0; i < p.candidates().size(); i++) {
        previousRanks.putIfAbsent(p.candidates().get(i).symbol(), i + 1);
      }
    });

    List<String> stalePrices = new ArrayList<>();
    List<String> noPrices = new ArrayList<>();
    List<Card> cards = new ArrayList<>();
    for (Ranked r : picked) {
      DiscoveryScorer.Result c = r.result();
      Integer before = previous.isPresent() ? previousRanks.get(c.symbol()) : null;
      Price price = price(bars.getOrDefault(c.symbol(), List.of()));
      if (price == null) noPrices.add(c.symbol());
      else if (!price.session().equals(today.asOf())) stalePrices.add(c.symbol());
      cards.add(
          new Card(
              r.rank(),
              before,
              before == null ? null : before - r.rank(),
              previous.isPresent() && before == null,
              c.symbol(),
              c.name(),
              c.discoveryScore(),
              c.strategyPatterns(),
              price,
              bestTag(c.strategyPatterns(), evidence).orElse(null),
              c.availableFactors().stream()
                  .map(f -> new Factor(f.id(), f.score(), f.evidence()))
                  .toList(),
              c.unavailableFactors(),
              c.return20d(),
              c.relativeStrength60d(),
              c.volumeRatio20d(),
              c.rsi14(),
              c.distanceFrom52wHigh()));
    }
    if (!noPrices.isEmpty()) caveats.add("No stored closes for: " + String.join(", ", noPrices));
    if (!stalePrices.isEmpty()) {
      caveats.add("Last close older than the session for: " + String.join(", ", stalePrices));
    }

    Map<String, Integer> tagCounts = new LinkedHashMap<>();
    DiscoveryScorer.PATTERN_RULES.keySet().forEach(t -> tagCounts.put(t, 0));
    today
        .candidates()
        .forEach(c -> c.strategyPatterns().forEach(t -> tagCounts.merge(t, 1, Integer::sum)));
    Integer newToday =
        previous
            .map(p ->
                (int)
                    today.candidates().stream()
                        .filter(c -> !previousRanks.containsKey(c.symbol()))
                        .count())
            .orElse(null);

    return new OpportunityBoard(
        today.asOf(),
        previous.isPresent() ? previousSession : null,
        now,
        today.source(),
        new Engine(
            today.evaluated(),
            today.scored(),
            today.discovered(),
            today.minScore(),
            newToday,
            tagCounts),
        List.copyOf(cards),
        evidence,
        List.copyOf(caveats));
  }

  /** The card's tag with the highest measured hit rate; empty when no tag was measured. */
  static Optional<TagEvidence.Stat> bestTag(List<String> tags, TagEvidence evidence) {
    return tags.stream()
        .map(evidence::of)
        .flatMap(Optional::stream)
        .max(Comparator.comparing(TagEvidence.Stat::hitRatePct));
  }

  /** Last close, change on the previous close, and up to {@link #SPARK} closes; null if none. */
  static Price price(List<Candle> bars) {
    List<Candle> withClose = bars.stream().filter(b -> b.close() != null).toList();
    if (withClose.isEmpty()) return null;
    Candle last = withClose.get(withClose.size() - 1);
    BigDecimal close = last.close();
    BigDecimal prev = withClose.size() > 1 ? withClose.get(withClose.size() - 2).close() : null;
    List<BigDecimal> closes =
        withClose.subList(Math.max(0, withClose.size() - SPARK), withClose.size()).stream()
            .map(Candle::close)
            .filter(Objects::nonNull)
            .toList();
    return new Price(
        last.tradingDate(),
        close,
        prev == null ? null : close.subtract(prev).setScale(2, RoundingMode.HALF_UP),
        prev == null ? null : MarketOverviewCalculator.pct(close, prev),
        closes);
  }
}
