package com.auratrade.marketdata;

import com.auratrade.marketdata.CorporateActionPurposeClassifier.Kind;
import com.auratrade.marketdata.CorporateActionPurposeClassifier.Status;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Point-in-time research series built from NSE raw daily bars (OM-27 item 3). Pure: no I/O. The
 * calendar is an in-memory value.
 *
 * <p>Three outputs, kept apart:
 *
 * <ul>
 *   <li><b>execution</b>: the raw traded prices as of the cutoff. Fills and costs use these.
 *   <li><b>research</b>: split and bonus adjusted as of the cutoff, volume scaled to match.
 *   <li><b>totalReturn</b>: research prices further adjusted for cash dividends by a price-only
 *       factor {@code (prevClose - cash) / prevClose}, with volume unchanged. This is a dividend
 *       adjustment, not an exact reinvested total-return index (see {@link #TOTAL_RETURN_METHOD}).
 * </ul>
 *
 * <p>Decision contract (end of day only): the cutoff is a trading session and the decision is taken
 * after its close. An action is known at the cutoff only when its {@code observedOn} is strictly
 * before the cutoff session, so an announcement made on the cutoff day itself is not used. An
 * action with no {@code observedOn} has unknown provenance and blocks the result. Only actions
 * whose ex-date is on or before the cutoff are applied; a known action effective later is recorded
 * in the hash but does not change any bar.
 *
 * <p>Coverage gate: the result is READY only when the bars on or before the cutoff are exactly the
 * trading sessions of the calendar (no gaps, no non-session bars) and every year is covered. Known
 * actions that cannot be priced block the adjusted series, and the reasons are listed. The
 * execution series is still returned, because it needs no adjustment.
 */
public final class NsePitSeries {

  /**
   * Version of this computation. Changing the logic means a new version, never an edit in place.
   */
  public static final String VERSION = "nse-pit-v2";

  /** How the total-return series is built, recorded for review. Not an exact reinvested TRI. */
  public static final String TOTAL_RETURN_METHOD =
      "cash dividend as price-only factor (prevClose - cash) / prevClose on the raw previous close;"
          + " volume unchanged; not an exact reinvested total-return index";

  private static final MathContext MC = MathContext.DECIMAL64;

  private NsePitSeries() {}

  public enum Outcome {
    READY,
    BLOCKED
  }

  /**
   * A corporate action as the research pipeline knows it. {@code priceFactor} applies to BONUS and
   * SPLIT (0 &lt; factor &lt; 1). {@code cashPerShare} applies to DIVIDEND (positive). {@code
   * observedOn} is the trading session on whose close the action became public (null = unknown).
   * {@code sourceRef} identifies the source record, so two records are the same action only when
   * they agree on it.
   */
  public record Action(
      LocalDate exDate,
      LocalDate observedOn,
      Kind kind,
      Status status,
      BigDecimal priceFactor,
      BigDecimal cashPerShare,
      String reason,
      String sourceRef) {}

  /**
   * A factor that was applied. {@code quantityFactor} is the share multiplier (price factor's
   * inverse); null for a dividend, which never changes share quantity.
   */
  public record AppliedFactor(
      LocalDate exDate, Kind kind, BigDecimal priceFactor, BigDecimal quantityFactor) {}

  public record Result(
      String version,
      Outcome outcome,
      List<String> blockReasons,
      LocalDate cutoff,
      List<Candle> execution,
      Optional<List<Candle>> research,
      Optional<List<Candle>> totalReturn,
      List<AppliedFactor> factors,
      int barsAfterCutoff,
      int actionsAfterCutoff,
      String inputSha256) {}

  public static Result build(
      List<Candle> rawBars, List<Action> actions, LocalDate cutoff, TradingCalendar calendar) {
    if (cutoff == null || calendar == null) {
      throw new IllegalArgumentException("cutoff and calendar are required");
    }
    requireOrdered(rawBars);
    List<Candle> bars = rawBars.stream().filter(c -> !c.tradingDate().isAfter(cutoff)).toList();
    int barsAfter = rawBars.size() - bars.size();

    List<String> blocks = new ArrayList<>();
    List<Action> knownForHash = new ArrayList<>();
    int actionsAfter = 0;
    for (Action a : actions) {
      if (a.observedOn() == null) {
        blocks.add(
            (a.kind() == null ? "action" : a.kind())
                + " on "
                + a.exDate()
                + " has no observation date: provenance unknown");
        knownForHash.add(a);
      } else if (a.observedOn().isBefore(cutoff)) {
        knownForHash.add(a);
      } else {
        actionsAfter++;
      }
    }
    // Duplicates of the same record are one action; order is canonical so the hash is stable.
    List<Action> known =
        new ArrayList<>(
            new LinkedHashSet<>(knownForHash)
                .stream().sorted(Comparator.comparing(NsePitSeries::canonicalLine)).toList());

    blocks.addAll(coverageBlocks(bars, cutoff, calendar));

    List<Action> priceActions = new ArrayList<>();
    Map<LocalDate, List<Action>> dividendsByDate = new TreeMap<>();
    for (Action a : known) {
      if (a.observedOn() == null) {
        continue; // already blocked above
      }
      if (a.exDate() == null || a.kind() == null) {
        blocks.add("action with no ex-date or kind");
        continue;
      }
      if (a.exDate().isAfter(cutoff)) {
        continue; // known but not effective yet: applies to no bar at this cutoff
      }
      if (a.status() != Status.CLASSIFIED) {
        blocks.add(a.kind() + " on " + a.exDate() + " is not classified: " + a.reason());
        continue;
      }
      switch (a.kind()) {
        case BONUS, SPLIT -> {
          if (a.priceFactor() == null
              || a.priceFactor().signum() <= 0
              || a.priceFactor().compareTo(BigDecimal.ONE) >= 0) {
            blocks.add(a.kind() + " on " + a.exDate() + " has no valid price factor");
          } else {
            priceActions.add(a);
          }
        }
        case DIVIDEND -> {
          if (a.cashPerShare() == null || a.cashPerShare().signum() <= 0) {
            blocks.add("dividend on " + a.exDate() + " has no cash amount");
          } else {
            dividendsByDate.computeIfAbsent(a.exDate(), k -> new ArrayList<>()).add(a);
          }
        }
        default -> blocks.add(a.kind() + " on " + a.exDate() + " is not modelled: " + a.reason());
      }
    }

    Map<LocalDate, Long> priceCountByDate =
        priceActions.stream()
            .collect(Collectors.groupingBy(Action::exDate, TreeMap::new, Collectors.counting()));
    priceCountByDate.forEach((date, count) -> {
      if (count > 1) {
        blocks.add("more than one split or bonus on " + date + "; not modelled");
      }
    });
    for (LocalDate date : dividendsByDate.keySet()) {
      if (priceCountByDate.containsKey(date)) {
        blocks.add("dividend and split or bonus share ex-date " + date + "; not modelled");
      }
    }

    String hash = inputHash(bars, known, cutoff);
    List<Candle> execution = List.copyOf(bars);
    List<AppliedFactor> applied = new ArrayList<>();
    List<PriceAdjustments.Factor> split = new ArrayList<>();
    for (Action a : priceActions) {
      split.add(new PriceAdjustments.Factor(a.exDate(), a.priceFactor()));
      applied.add(
          new AppliedFactor(
              a.exDate(),
              a.kind(),
              a.priceFactor(),
              BigDecimal.ONE.divide(a.priceFactor(), 8, RoundingMode.HALF_UP)));
    }

    List<PriceAdjustments.Factor> dividendFactors = new ArrayList<>();
    if (blocks.isEmpty()) {
      for (Map.Entry<LocalDate, List<Action>> entry : dividendsByDate.entrySet()) {
        LocalDate exDate = entry.getKey();
        BigDecimal cash =
            entry.getValue().stream()
                .map(Action::cashPerShare)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (!calendar.isTradingDay(exDate)) {
          blocks.add("dividend ex-date " + exDate + " is not a trading session");
          continue;
        }
        int index = indexOfFirstOnOrAfter(bars, exDate);
        if (index >= bars.size() || !bars.get(index).tradingDate().equals(exDate)) {
          blocks.add("dividend ex-date " + exDate + " has no bar on it");
          continue;
        }
        if (index == 0
            || !bars.get(index - 1).tradingDate().equals(calendar.previousTradingDay(exDate))) {
          blocks.add("dividend on " + exDate + " has no previous trading session in the series");
          continue;
        }
        BigDecimal prev = bars.get(index - 1).close();
        BigDecimal factor = prev.subtract(cash).divide(prev, MC);
        if (factor.signum() <= 0 || factor.compareTo(BigDecimal.ONE) >= 0) {
          blocks.add("dividend on " + exDate + " gives no valid total-return factor");
          continue;
        }
        dividendFactors.add(new PriceAdjustments.Factor(exDate, factor));
        applied.add(new AppliedFactor(exDate, Kind.DIVIDEND, factor, null));
      }
    }

    if (!blocks.isEmpty()) {
      return new Result(
          VERSION,
          Outcome.BLOCKED,
          List.copyOf(blocks),
          cutoff,
          execution,
          Optional.empty(),
          Optional.empty(),
          List.of(),
          barsAfter,
          actionsAfter,
          hash);
    }

    List<Candle> research = PriceAdjustments.apply(bars, split);
    List<Candle> totalReturn = applyPriceOnly(research, dividendFactors);
    return new Result(
        VERSION,
        Outcome.READY,
        List.of(),
        cutoff,
        execution,
        Optional.of(research),
        Optional.of(totalReturn),
        List.copyOf(applied),
        barsAfter,
        actionsAfter,
        hash);
  }

  /**
   * Bars on or before the cutoff must be exactly the calendar's trading sessions from the first bar
   * to the cutoff, in every covered year. Empty bars, gaps, non-session bars and uncovered years
   * all block.
   */
  private static List<String> coverageBlocks(
      List<Candle> bars, LocalDate cutoff, TradingCalendar calendar) {
    if (bars.isEmpty()) {
      return List.of("no bars on or before the cutoff");
    }
    LocalDate first = bars.get(0).tradingDate();
    for (int year = first.getYear(); year <= cutoff.getYear(); year++) {
      if (!calendar.covers(year)) {
        return List.of("calendar does not cover " + year + "; certification refused");
      }
    }
    List<LocalDate> expected = calendar.tradingDaysBetween(first, cutoff);
    for (int i = 0; i < Math.max(expected.size(), bars.size()); i++) {
      LocalDate want = i < expected.size() ? expected.get(i) : null;
      LocalDate have = i < bars.size() ? bars.get(i).tradingDate() : null;
      if (want == null || have == null || !want.equals(have)) {
        LocalDate at = want != null ? want : have;
        return List.of(
            "bars do not match the trading sessions to the cutoff: first difference at " + at);
      }
    }
    return List.of();
  }

  /** Price-only adjustment: prices move, volume does not. Same rounding as PriceAdjustments. */
  private static List<Candle> applyPriceOnly(
      List<Candle> candles, List<PriceAdjustments.Factor> factors) {
    if (factors.isEmpty() || candles.isEmpty()) {
      return candles;
    }
    List<PriceAdjustments.Factor> newestFirst =
        factors.stream()
            .sorted(Comparator.comparing(PriceAdjustments.Factor::exDate).reversed())
            .toList();
    List<Candle> out = new ArrayList<>(candles.size());
    BigDecimal cumulative = BigDecimal.ONE;
    int next = 0;
    for (int i = candles.size() - 1; i >= 0; i--) {
      Candle c = candles.get(i);
      while (next < newestFirst.size()
          && c.tradingDate().isBefore(newestFirst.get(next).exDate())) {
        cumulative = cumulative.multiply(newestFirst.get(next).factor(), MC);
        next++;
      }
      out.add(
          cumulative.compareTo(BigDecimal.ONE) == 0
              ? c
              : new Candle(
                  c.ts(),
                  scalePrice(c.open(), cumulative),
                  scalePrice(c.high(), cumulative),
                  scalePrice(c.low(), cumulative),
                  scalePrice(c.close(), cumulative),
                  c.volume()));
    }
    List<Candle> ordered = new ArrayList<>(out);
    java.util.Collections.reverse(ordered);
    return List.copyOf(ordered);
  }

  private static BigDecimal scalePrice(BigDecimal raw, BigDecimal factor) {
    return raw.multiply(factor, MC).setScale(PriceAdjustments.PRICE_SCALE, RoundingMode.HALF_UP);
  }

  private static int indexOfFirstOnOrAfter(List<Candle> bars, LocalDate date) {
    for (int i = 0; i < bars.size(); i++) {
      if (!bars.get(i).tradingDate().isBefore(date)) {
        return i;
      }
    }
    return bars.size();
  }

  private static void requireOrdered(List<Candle> bars) {
    for (int i = 1; i < bars.size(); i++) {
      if (!bars.get(i).ts().isAfter(bars.get(i - 1).ts())) {
        throw new IllegalArgumentException("raw bars must be strictly ascending by time");
      }
    }
  }

  /** One action as a fixed text line; fields escaped so no value can imitate another field. */
  static String canonicalLine(Action a) {
    return "A|"
        + a.exDate()
        + "|"
        + a.observedOn()
        + "|"
        + a.kind()
        + "|"
        + a.status()
        + "|"
        + (a.priceFactor() == null ? "" : a.priceFactor().stripTrailingZeros().toPlainString())
        + "|"
        + (a.cashPerShare() == null ? "" : a.cashPerShare().stripTrailingZeros().toPlainString())
        + "|"
        + escape(a.sourceRef())
        + "|"
        + escape(a.reason());
  }

  private static String escape(String value) {
    if (value == null) {
      return "";
    }
    return value.replace("\\", "\\\\").replace("|", "\\|").replace("\n", "\\n");
  }

  /**
   * SHA-256 over the inputs that were used: the version, the cutoff, the bars up to the cutoff and
   * the known actions in canonical order (including their source and reason). Later bars and later
   * actions do not change it, which is the point-in-time property.
   */
  static String inputHash(List<Candle> bars, List<Action> known, LocalDate cutoff) {
    StringBuilder text = new StringBuilder(VERSION).append('\n').append(cutoff).append('\n');
    for (Candle c : bars) {
      text.append("B|")
          .append(c.ts())
          .append('|')
          .append(c.open().toPlainString())
          .append('|')
          .append(c.high().toPlainString())
          .append('|')
          .append(c.low().toPlainString())
          .append('|')
          .append(c.close().toPlainString())
          .append('|')
          .append(c.volume())
          .append('\n');
    }
    for (Action a : known) {
      text.append(canonicalLine(a)).append('\n');
    }
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256")
              .digest(text.toString().getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
