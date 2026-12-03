package com.auratrade.overview;

import com.auratrade.indicators.Indicators;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.MarketRegimeClassifier;
import com.auratrade.overview.MarketOverview.Breadth;
import com.auratrade.overview.MarketOverview.Condition;
import com.auratrade.overview.MarketOverview.IndexQuote;
import com.auratrade.overview.MarketOverview.MarketStatus;
import com.auratrade.overview.MarketOverview.Regime;
import com.auratrade.overview.MarketOverview.SectorMove;
import com.auratrade.overview.MarketOverview.Story;
import com.auratrade.overview.MarketOverview.Tag;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure: stored daily bars and breadth counts in, the market overview out (ADR 0070). Code computes
 * every number and writes the narrative from them; no model is involved.
 */
public final class MarketOverviewCalculator {

  /** Sessions in a sparkline. */
  static final int SPARK = 30;

  /** Shares above their 50-session average that count as broad participation, in percent. */
  static final BigDecimal BROAD = new BigDecimal("50");

  /** Fewest volatility-index closes for a median: about six months. */
  static final int MIN_VOL_HISTORY = 120;

  /** Volatility median window: about one year of sessions. */
  static final int VOL_WINDOW = 250;

  private static final BigDecimal HUNDRED = new BigDecimal("100");

  /** A sector index and the name shown for it. */
  public record SectorDef(String label, String symbol) {}

  /**
   * @param regimeIndex the index the regime and the session come from (NIFTY)
   * @param volatilityIndex INDIA VIX, or null
   */
  public record Settings(
      String regimeIndex,
      List<String> keyIndices,
      String volatilityIndex,
      List<SectorDef> sectors) {}

  private MarketOverviewCalculator() {}

  /**
   * @param bars daily bars per index trading symbol, oldest first; missing means not loaded
   * @param breadth counts for the regime index's session, or null when not available
   * @throws IllegalStateException when the regime index has no bars
   */
  public static MarketOverview compute(
      Settings settings,
      Map<String, List<Candle>> bars,
      Breadth breadth,
      MarketStatus status,
      Instant now,
      String source) {
    List<Candle> regimeBars = bars.getOrDefault(settings.regimeIndex(), List.of());
    if (regimeBars.isEmpty()) {
      throw new IllegalStateException(
          settings.regimeIndex() + " has no stored daily candles; load the benchmark first");
    }
    LocalDate session = regimeBars.get(regimeBars.size() - 1).tradingDate();

    List<IndexQuote> indices =
        settings.keyIndices().stream().map(s -> quote(s, bars.getOrDefault(s, List.of()))).toList();
    IndexQuote volatility =
        settings.volatilityIndex() == null
            ? null
            : quote(
                settings.volatilityIndex(),
                bars.getOrDefault(settings.volatilityIndex(), List.of()));
    List<SectorMove> sectors =
        settings.sectors().stream()
            .map(d -> sector(d, bars.getOrDefault(d.symbol(), List.of())))
            .sorted(
                Comparator.comparing((SectorMove m) -> !m.loaded())
                    .thenComparing(
                        SectorMove::changePct, Comparator.nullsLast(Comparator.reverseOrder())))
            .toList();

    Regime regime =
        regime(
            closes(regimeBars),
            breadth,
            sectors,
            settings.volatilityIndex() == null
                ? List.of()
                : closes(bars.getOrDefault(settings.volatilityIndex(), List.of())),
            settings.volatilityIndex());
    IndexQuote regimeQuote = quote(settings.regimeIndex(), regimeBars);
    Story story = story(regimeQuote, breadth, sectors, volatility, regime);

    List<String> caveats = new ArrayList<>();
    caveats.add("End-of-day data from stored candles; no intraday quotes.");
    caveats.add(
        "Breadth counts today's listed shares on raw closes; a one-day move over 40% is skipped as"
            + " a possible corporate action.");
    caveats.add("Conditions met is a count of checks, not a probability.");
    List<String> missing = new ArrayList<>();
    indices.stream().filter(q -> !q.loaded()).forEach(q -> missing.add(q.symbol()));
    if (volatility != null && !volatility.loaded()) missing.add(volatility.symbol());
    sectors.stream().filter(m -> !m.loaded()).forEach(m -> missing.add(m.symbol()));
    if (!missing.isEmpty()) {
      caveats.add("Not loaded yet: " + String.join(", ", missing) + ".");
    }
    List<String> stale = new ArrayList<>();
    indices.stream()
        .filter(q -> q.loaded() && !session.equals(q.session()))
        .forEach(q -> stale.add(q.symbol() + " (" + q.session() + ")"));
    sectors.stream()
        .filter(m -> m.loaded() && !session.equals(m.session()))
        .forEach(m -> stale.add(m.symbol() + " (" + m.session() + ")"));
    if (!stale.isEmpty()) {
      caveats.add("Older than " + session + ": " + String.join(", ", stale) + ".");
    }
    return new MarketOverview(
        session,
        status,
        now,
        source,
        indices,
        volatility,
        breadth,
        sectors,
        regime,
        story,
        List.copyOf(caveats));
  }

  static IndexQuote quote(String symbol, List<Candle> bars) {
    String label = label(symbol);
    if (bars.isEmpty()) {
      return new IndexQuote(symbol, label, false, null, null, null, null, List.of());
    }
    List<BigDecimal> closes = closes(bars);
    BigDecimal close = closes.get(closes.size() - 1);
    BigDecimal prev = closes.size() > 1 ? closes.get(closes.size() - 2) : null;
    return new IndexQuote(
        symbol,
        label,
        true,
        bars.get(bars.size() - 1).tradingDate(),
        close,
        prev == null ? null : close.subtract(prev).setScale(2, RoundingMode.HALF_UP),
        prev == null ? null : pct(close, prev),
        List.copyOf(closes.subList(Math.max(0, closes.size() - SPARK), closes.size())));
  }

  static SectorMove sector(SectorDef def, List<Candle> bars) {
    if (bars.isEmpty()) {
      return new SectorMove(def.label(), def.symbol(), false, null, null, null, null);
    }
    List<BigDecimal> closes = closes(bars);
    int n = closes.size();
    BigDecimal close = closes.get(n - 1);
    return new SectorMove(
        def.label(),
        def.symbol(),
        true,
        bars.get(n - 1).tradingDate(),
        n > 1 ? pct(close, closes.get(n - 2)) : null,
        n > 5 ? pct(close, closes.get(n - 6)) : null,
        Indicators.ema(closes, 50).map(e -> close.compareTo(e) > 0).orElse(null));
  }

  static Regime regime(
      List<BigDecimal> index,
      Breadth breadth,
      List<SectorMove> sectors,
      List<BigDecimal> vol,
      String volSymbol) {
    var snapshot = MarketRegimeClassifier.classify(index);
    BigDecimal close = index.get(index.size() - 1);
    List<Condition> conditions = new ArrayList<>();
    for (int n : new int[] {20, 50, 200}) {
      var ema = Indicators.ema(index, n);
      conditions.add(
          new Condition(
              "index_above_ema" + n,
              "NIFTY above " + n + " EMA",
              ema.map(e -> close.compareTo(e) > 0).orElse(null),
              ema.map(e -> "close " + money(close) + " vs EMA" + n + " " + money(e))
                  .orElse("fewer than " + n + " sessions stored")));
    }
    conditions.add(
        breadth == null || breadth.withSma50() == 0
            ? new Condition(
                "breadth", "Broad participation", null, "no share breadth for the session")
            : new Condition(
                "breadth",
                "Broad participation",
                breadth.aboveSma50Pct().compareTo(BROAD) >= 0,
                breadth.aboveSma50()
                    + " of "
                    + breadth.withSma50()
                    + " shares ("
                    + breadth.aboveSma50Pct().toPlainString()
                    + "%) above their 50-day average"));
    List<SectorMove> known = sectors.stream().filter(m -> m.aboveEma50() != null).toList();
    long above = known.stream().filter(SectorMove::aboveEma50).count();
    conditions.add(
        known.isEmpty()
            ? new Condition(
                "sectors", "Sector participation", null, "no sector index history loaded")
            : new Condition(
                "sectors",
                "Sector participation",
                above * 2 >= known.size(),
                above + " of " + known.size() + " sector indices above their 50 EMA"));
    if (volSymbol != null) {
      if (vol.size() < MIN_VOL_HISTORY) {
        conditions.add(
            new Condition(
                "volatility",
                "Volatility under control",
                null,
                volSymbol
                    + ": "
                    + vol.size()
                    + " sessions stored, "
                    + MIN_VOL_HISTORY
                    + " needed"));
      } else {
        BigDecimal v = vol.get(vol.size() - 1);
        BigDecimal median = median(vol.subList(Math.max(0, vol.size() - VOL_WINDOW), vol.size()));
        conditions.add(
            new Condition(
                "volatility",
                "Volatility under control",
                v.compareTo(median) <= 0,
                volSymbol + " " + money(v) + " vs 1-year median " + money(median)));
      }
    }
    int met = (int) conditions.stream().filter(c -> Boolean.TRUE.equals(c.met())).count();
    int knownCount = (int) conditions.stream().filter(c -> c.met() != null).count();
    return new Regime(
        snapshot.map(s -> s.regime().name()).orElse("UNAVAILABLE"),
        snapshot
            .map(MarketRegimeClassifier.Snapshot::evidence)
            .orElse(
                "fewer than "
                    + MarketRegimeClassifier.MIN_HISTORY
                    + " sessions of NIFTY stored; regime unknown"),
        List.copyOf(conditions),
        met,
        knownCount,
        conditions.size());
  }

  static Story story(
      IndexQuote index, Breadth breadth, List<SectorMove> sectors, IndexQuote vol, Regime regime) {
    List<Tag> tags = new ArrayList<>();
    String trend =
        switch (regime.label()) {
          case "BULLISH" -> "Uptrend intact";
          case "BEARISH" -> "Downtrend in force";
          case "SIDEWAYS" -> "Market in a range";
          default -> "Regime not available";
        };
    tags.add(
        new Tag(
            regime.label(),
            switch (regime.label()) {
              case "BULLISH" -> "positive";
              case "BEARISH" -> "negative";
              default -> "neutral";
            }));

    String breadthPhrase = "";
    if (breadth != null && breadth.advances() + breadth.declines() > 0) {
      int cmpHigh = breadth.advancingPct().compareTo(new BigDecimal("60"));
      int cmpLow = breadth.advancingPct().compareTo(new BigDecimal("40"));
      if (cmpHigh >= 0) {
        breadthPhrase = " with broad buying";
        tags.add(new Tag("Broad buying", "positive"));
      } else if (cmpLow <= 0) {
        breadthPhrase = " with broad selling";
        tags.add(new Tag("Broad selling", "negative"));
      } else {
        breadthPhrase = " with mixed breadth";
        tags.add(new Tag("Mixed breadth", "neutral"));
      }
    }

    List<SectorMove> loaded =
        sectors.stream().filter(m -> m.loaded() && m.changePct() != null).toList();
    String leaderPhrase = "";
    if (!loaded.isEmpty()) {
      SectorMove top = loaded.get(0);
      if (top.changePct().signum() > 0) {
        leaderPhrase = "; " + top.label() + " leads";
        tags.add(new Tag(top.label() + " leads", "positive"));
      } else {
        leaderPhrase = "; no sector gained";
        tags.add(new Tag("No sector gained", "negative"));
      }
    }

    List<String> body = new ArrayList<>();
    body.add(
        "NIFTY 50 closed at "
            + money(index.close())
            + " on "
            + index.session()
            + (index.changePct() == null
                ? "."
                : ", " + signed(index.changePct()) + " on the day."));
    if (breadth != null && breadth.advances() + breadth.declines() > 0) {
      body.add(
          breadth.advances()
              + " shares advanced and "
              + breadth.declines()
              + " declined ("
              + breadth.advancingPct().toPlainString()
              + "% advancing); "
              + breadth.aboveSma50Pct().toPlainString()
              + "% of "
              + breadth.withSma50()
              + " shares are above their 50-day average.");
    }
    if (loaded.size() >= 2) {
      List<String> best =
          loaded.subList(0, Math.min(2, loaded.size())).stream()
              .map(m -> m.label() + " " + signed(m.changePct()))
              .toList();
      SectorMove worst = loaded.get(loaded.size() - 1);
      body.add(
          "Strongest sectors: "
              + String.join(", ", best)
              + ". Weakest: "
              + worst.label()
              + " "
              + signed(worst.changePct())
              + ".");
    }
    Condition volCondition =
        regime.conditions().stream()
            .filter(c -> c.id().equals("volatility") && c.met() != null)
            .findFirst()
            .orElse(null);
    if (vol != null && vol.loaded() && volCondition != null) {
      body.add(
          vol.label()
              + " at "
              + money(vol.close())
              + (vol.changePct() == null ? "" : " (" + signed(vol.changePct()) + ")")
              + ", "
              + (volCondition.met() ? "at or below" : "above")
              + " its 1-year median.");
      tags.add(
          volCondition.met()
              ? new Tag("Volatility calm", "positive")
              : new Tag("Volatility elevated", "negative"));
    }
    body.add(
        "Regime "
            + regime.label()
            + ": "
            + regime.met()
            + " of "
            + regime.known()
            + " conditions with data hold.");
    return new Story(
        trend + breadthPhrase + leaderPhrase, String.join(" ", body), List.copyOf(tags));
  }

  static String label(String symbol) {
    return switch (symbol) {
      case "NIFTY" -> "NIFTY 50";
      case "BANKNIFTY" -> "BANK NIFTY";
      case "FINNIFTY" -> "NIFTY FIN SERVICE";
      case "NIFTY SMLCAP 100" -> "NIFTY SMALLCAP 100";
      default -> symbol;
    };
  }

  static BigDecimal pct(BigDecimal now, BigDecimal before) {
    if (before.signum() == 0) return null;
    return now.divide(before, Indicators.MC)
        .subtract(BigDecimal.ONE)
        .multiply(HUNDRED)
        .setScale(2, RoundingMode.HALF_UP);
  }

  static BigDecimal median(List<BigDecimal> values) {
    List<BigDecimal> sorted = values.stream().sorted().toList();
    int n = sorted.size();
    return n % 2 == 1
        ? sorted.get(n / 2)
        : sorted.get(n / 2 - 1).add(sorted.get(n / 2)).divide(new BigDecimal("2"), Indicators.MC);
  }

  private static List<BigDecimal> closes(List<Candle> bars) {
    return bars.stream().map(Candle::close).filter(Objects::nonNull).toList();
  }

  private static String money(BigDecimal v) {
    return v.setScale(2, RoundingMode.HALF_UP).toPlainString();
  }

  private static String signed(BigDecimal pct) {
    return (pct.signum() >= 0 ? "+" : "") + pct.toPlainString() + "%";
  }
}
