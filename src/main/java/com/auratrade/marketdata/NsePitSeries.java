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
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Point-in-time research series built from NSE raw daily bars (OM-27 item 3). Pure: no I/O. The
 * calendar is an in-memory value.
 *
 * <p>Three outputs, kept apart:
 *
 * <ul>
 *   <li><b>execution</b>: the raw traded prices from the expected start to the cutoff. Fills and
 *       costs use these.
 *   <li><b>research</b>: split and bonus adjusted as of the cutoff, volume scaled to match.
 *   <li><b>totalReturn</b>: research prices further adjusted for cash dividends by a price-only
 *       factor {@code (prevClose - cash) / prevClose}, with volume unchanged. This is a dividend
 *       adjustment, not an exact reinvested total-return index (see {@link #TOTAL_RETURN_METHOD}).
 * </ul>
 *
 * <p>Output range: only bars from the expected start to the cutoff are used, so history before the
 * expected start is never adjusted, never validated and never returned. A caller that needs earlier
 * history must state an earlier expected start.
 *
 * <p>Structural READY is not certification. {@link Outcome#READY} means the inputs passed the
 * structural gates below. Certifying a series also needs independent evidence of the source and of
 * action completeness, which this class does not decide.
 *
 * <p>Decision contract (end of day only): the cutoff is a trading session and the decision is taken
 * after its close. An action is known at the cutoff only when its {@code observedOn} is strictly
 * before the cutoff session, so an announcement made on the cutoff day itself is not used. An
 * action with no {@code observedOn} has unknown provenance and blocks the result.
 *
 * <p>Structural gates, all of which must pass for READY:
 *
 * <ul>
 *   <li>the cutoff is a trading session, every covered year from the expected start to the cutoff
 *       is covered by the calendar, and the bars from the expected start to the cutoff are exactly
 *       the calendar's trading sessions (no leading gap, no internal gap, no non-session bars);
 *   <li>every known action has a source identity, and no source identity has two different
 *       revisions;
 *   <li>only actions whose ex-date is on or before the cutoff are applied; a known action effective
 *       later is recorded in the hash but changes no bar;
 *   <li>known actions that cannot be priced block the adjusted series, and the reasons are listed.
 * </ul>
 *
 * <p>The input hash covers everything the outcome depends on, including invalid known actions and
 * the calendar evidence for the interval, so two different inputs with different outcomes never
 * share a hash.
 */
public final class NsePitSeries {

  /**
   * Version of this computation. Changing the logic means a new version, never an edit in place.
   */
  public static final String VERSION = "nse-pit-v4";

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
   * {@code sourceRef} identifies the source record and must be non-blank.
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

  /**
   * A computed series. {@code expectedStart} is the interval the caller required; it is part of the
   * input hash, so a result carries the interval its identity was computed under.
   */
  public record Result(
      String version,
      Outcome outcome,
      List<String> blockReasons,
      LocalDate cutoff,
      LocalDate expectedStart,
      List<Candle> execution,
      Optional<List<Candle>> research,
      Optional<List<Candle>> totalReturn,
      List<AppliedFactor> factors,
      int barsAfterCutoff,
      int actionsAfterCutoff,
      String inputSha256) {}

  /**
   * Builds the series.
   *
   * @param expectedStart the first trading session the history must cover; bars before it are not
   *     part of the series
   */
  public static Result build(
      List<Candle> rawBars,
      List<Action> actions,
      LocalDate cutoff,
      LocalDate expectedStart,
      TradingCalendar calendar) {
    if (cutoff == null || expectedStart == null || calendar == null) {
      throw new IllegalArgumentException("cutoff, expectedStart and calendar are required");
    }
    if (expectedStart.isAfter(cutoff)) {
      // A caller error, not a data outcome: no series can be computed for it, so no Result exists.
      throw new IllegalArgumentException(
          "expected start " + expectedStart + " is after the cutoff " + cutoff);
    }
    requireOrdered(rawBars);
    List<Candle> bars =
        rawBars.stream()
            .filter(
                c -> !c.tradingDate().isBefore(expectedStart) && !c.tradingDate().isAfter(cutoff))
            .toList();
    int barsAfter = (int) rawBars.stream().filter(c -> c.tradingDate().isAfter(cutoff)).count();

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
    // Every known input is kept for the hash, including ones that are rejected below.
    List<Action> known = distinctKnown(knownForHash, blocks);

    List<String> coverage = coverageBlocks(bars, cutoff, expectedStart, calendar);
    blocks.addAll(coverage);
    List<String> calendarEvidence = calendarEvidence(expectedStart, cutoff, calendar);

    List<Action> priceActions = new ArrayList<>();
    Map<LocalDate, List<Action>> dividendsByDate = new TreeMap<>();
    for (Action a : known) {
      if (a.observedOn() == null || blank(a.sourceRef())) {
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

    String hash = inputHash(bars, known, cutoff, expectedStart, calendarEvidence);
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
    if (coverage.isEmpty()) {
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

    List<String> reasons = blocks.stream().distinct().sorted().toList();
    if (!reasons.isEmpty()) {
      return new Result(
          VERSION,
          Outcome.BLOCKED,
          reasons,
          cutoff,
          expectedStart,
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
        expectedStart,
        execution,
        Optional.of(research),
        Optional.of(totalReturn),
        List.copyOf(applied),
        barsAfter,
        actionsAfter,
        hash);
  }

  /**
   * One record per distinct action, in canonical order. Records that differ only in number scale
   * (1.0 and 1.00) are the same record. A blank source identity, or a source identity with two
   * different revisions, blocks the result rather than being summed or overwritten. The returned
   * list keeps every distinct record, so the hash covers the rejected ones too.
   */
  private static List<Action> distinctKnown(List<Action> knownForHash, List<String> blocks) {
    Map<String, Action> byLine = new TreeMap<>();
    for (Action a : knownForHash) {
      byLine.putIfAbsent(canonicalLine(a), a);
    }
    List<Action> distinct = List.copyOf(byLine.values());
    Map<String, Set<String>> linesBySource = new TreeMap<>();
    for (Action a : distinct) {
      if (blank(a.sourceRef())) {
        blocks.add(
            (a.kind() == null ? "action" : a.kind())
                + " on "
                + a.exDate()
                + " has no source identity");
        continue;
      }
      linesBySource.computeIfAbsent(a.sourceRef(), k -> new TreeSet<>()).add(canonicalLine(a));
    }
    linesBySource.forEach((source, lines) -> {
      if (lines.size() > 1) {
        blocks.add("conflicting revisions for source " + source + "; not modelled");
      }
    });
    return distinct;
  }

  private static boolean blank(String value) {
    return value == null || value.isBlank();
  }

  /**
   * Structural coverage gates. The cutoff must be a trading session; every covered year from the
   * expected start to the cutoff must be covered by the calendar; and the bars from the expected
   * start to the cutoff must be exactly the calendar's trading sessions in that interval.
   */
  private static List<String> coverageBlocks(
      List<Candle> bars, LocalDate cutoff, LocalDate expectedStart, TradingCalendar calendar) {
    for (int year = expectedStart.getYear(); year <= cutoff.getYear(); year++) {
      if (!calendar.covers(year)) {
        return List.of("calendar does not cover " + year + "; certification refused");
      }
    }
    if (!calendar.isTradingDay(cutoff)) {
      return List.of("cutoff " + cutoff + " is not a trading session");
    }
    List<LocalDate> expected = calendar.tradingDaysBetween(expectedStart, cutoff);
    List<LocalDate> have = bars.stream().map(Candle::tradingDate).toList();
    for (int i = 0; i < Math.max(expected.size(), have.size()); i++) {
      LocalDate want = i < expected.size() ? expected.get(i) : null;
      LocalDate actual = i < have.size() ? have.get(i) : null;
      if (want == null || actual == null || !want.equals(actual)) {
        LocalDate at = want != null ? want : actual;
        return List.of(
            "bars do not match the trading sessions from "
                + expectedStart
                + " to the cutoff: first difference at "
                + at);
      }
    }
    return List.of();
  }

  /**
   * The calendar as it bears on the interval, for the hash: one line per year (covered or not) and,
   * when every year is covered, the sessions the gate compares against. A different calendar, or a
   * calendar that does not cover the interval, therefore changes the hash.
   */
  private static List<String> calendarEvidence(
      LocalDate expectedStart, LocalDate cutoff, TradingCalendar calendar) {
    List<String> lines = new ArrayList<>();
    boolean allCovered = true;
    for (int year = expectedStart.getYear(); year <= cutoff.getYear(); year++) {
      boolean covered = calendar.covers(year);
      allCovered &= covered;
      lines.add("Y|" + year + "|" + (covered ? "covered" : "uncovered"));
    }
    if (allCovered && !expectedStart.isAfter(cutoff)) {
      for (LocalDate s : calendar.tradingDaysBetween(expectedStart, cutoff)) {
        lines.add("S|" + s);
      }
      lines.add("C|" + calendar.isTradingDay(cutoff));
    }
    return lines;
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
    Collections.reverse(out);
    return List.copyOf(out);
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

  /**
   * One action as a fixed text line. Prices and cash are normalised (no trailing zeros), so equal
   * values print the same. Free-text fields are escaped so no value can imitate another field.
   */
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
   * SHA-256 over the produced output: version, outcome, block reasons (length-prefixed, so no
   * reason can imitate another), the applied factors, and each series with an explicit presence
   * flag for the optional ones. Numbers are canonical (no trailing zeros), so equal values hash
   * equally. Audit-only counts (bars and actions after the cutoff) are deliberately not part of the
   * digest. Same inputs must give the same value; the evidence writer checks this.
   */
  public static String outputHash(Result r) {
    StringBuilder text =
        new StringBuilder("OUT|").append(r.version()).append('|').append(r.outcome()).append('\n');
    text.append("CUTOFF|").append(r.cutoff()).append('\n');
    text.append("EXPECTED|").append(r.expectedStart()).append('\n');
    text.append("REASONS|").append(r.blockReasons().size()).append('\n');
    for (String reason : r.blockReasons()) {
      text.append(reason.length()).append(':').append(reason).append('\n');
    }
    text.append("FACTORS|").append(r.factors().size()).append('\n');
    for (AppliedFactor f : r.factors()) {
      text.append("F|")
          .append(f.exDate())
          .append('|')
          .append(f.kind())
          .append('|')
          .append(canonical(f.priceFactor()))
          .append('|')
          .append(f.quantityFactor() == null ? "-" : canonical(f.quantityFactor()))
          .append('\n');
    }
    appendSeries(text, "E", r.execution());
    text.append("RESEARCH|").append(r.research().isPresent() ? "present" : "absent").append('\n');
    r.research().ifPresent(series -> appendSeries(text, "S", series));
    text.append("TOTAL|").append(r.totalReturn().isPresent() ? "present" : "absent").append('\n');
    r.totalReturn().ifPresent(series -> appendSeries(text, "T", series));
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256")
              .digest(text.toString().getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** A number with no trailing zeros, so 0.5 and 0.50 print the same. */
  static String canonical(BigDecimal value) {
    return value.stripTrailingZeros().toPlainString();
  }

  private static void appendSeries(StringBuilder text, String tag, List<Candle> series) {
    for (Candle c : series) {
      text.append(tag)
          .append('|')
          .append(c.ts())
          .append('|')
          .append(canonical(c.open()))
          .append('|')
          .append(canonical(c.high()))
          .append('|')
          .append(canonical(c.low()))
          .append('|')
          .append(canonical(c.close()))
          .append('|')
          .append(c.volume())
          .append('\n');
    }
  }

  /**
   * SHA-256 over the inputs that were used: the version, the cutoff, the expected start, the
   * calendar evidence for the interval, the bars in the series and every known action (including
   * rejected ones) in canonical order. Later bars and later actions do not change it.
   */
  static String inputHash(
      List<Candle> bars,
      List<Action> known,
      LocalDate cutoff,
      LocalDate expectedStart,
      List<String> calendarEvidence) {
    StringBuilder text =
        new StringBuilder(VERSION)
            .append('\n')
            .append("cutoff|")
            .append(cutoff)
            .append('\n')
            .append("expectedStart|")
            .append(expectedStart)
            .append('\n');
    for (String line : calendarEvidence) {
      text.append(line).append('\n');
    }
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
