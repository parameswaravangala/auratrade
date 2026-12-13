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
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Point-in-time research series built from NSE raw daily bars (OM-27 item 3). Pure: no I/O.
 *
 * <p>Three outputs, kept apart:
 *
 * <ul>
 *   <li><b>execution</b>: the raw traded prices as of the cutoff. Fills and costs use these.
 *   <li><b>research</b>: split and bonus adjusted as of the cutoff, volume scaled to match.
 *   <li><b>totalReturn</b>: research prices further adjusted for cash dividends (ex-date factor
 *       {@code (prevClose - cash) / prevClose}). Dividends never change the research series.
 * </ul>
 *
 * <p>Point-in-time rules: only bars on or before the cutoff are used, and only actions whose {@code
 * observedOn} is on or before the cutoff. An action learned later is ignored, even when its ex-date
 * is earlier, so no later knowledge leaks back into the past. Known actions that cannot be priced
 * (rights, demerger or merger, quarantined purposes, invalid factors, dividends without a cash
 * amount or a prior session, or a dividend on the same ex-date as a split or bonus) block the whole
 * result: the research and total-return series are empty and the reasons are listed. The execution
 * series is still returned, because it needs no adjustment.
 */
public final class NsePitSeries {

  /**
   * Version of this computation. Changing the logic means a new version, never an edit in place.
   */
  public static final String VERSION = "nse-pit-v1";

  private static final MathContext MC = MathContext.DECIMAL64;

  private NsePitSeries() {}

  public enum Outcome {
    READY,
    BLOCKED
  }

  /**
   * A corporate action as the research pipeline knows it. {@code priceFactor} applies to BONUS and
   * SPLIT (0 &lt; factor &lt; 1). {@code cashPerShare} applies to DIVIDEND (positive). {@code
   * observedOn} is the date it became public, which decides whether it is known at a cutoff.
   */
  public record Action(
      LocalDate exDate,
      LocalDate observedOn,
      Kind kind,
      Status status,
      BigDecimal priceFactor,
      BigDecimal cashPerShare,
      String reason) {}

  /**
   * A factor that was applied. {@code quantityFactor} is the share multiplier (price factor's
   * inverse).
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

  public static Result build(List<Candle> rawBars, List<Action> actions, LocalDate cutoff) {
    if (cutoff == null) {
      throw new IllegalArgumentException("cutoff is required");
    }
    requireOrdered(rawBars);
    List<Candle> bars = rawBars.stream().filter(c -> !c.tradingDate().isAfter(cutoff)).toList();
    int barsAfter = rawBars.size() - bars.size();
    List<Action> known =
        actions.stream()
            .filter(a -> a.observedOn() != null && !a.observedOn().isAfter(cutoff))
            .sorted(
                Comparator.comparing(
                        Action::exDate, Comparator.nullsLast(Comparator.<LocalDate>naturalOrder()))
                    .thenComparing(a -> String.valueOf(a.kind())))
            .toList();
    int actionsAfter = actions.size() - known.size();

    List<String> blocks = new ArrayList<>();
    List<Action> priceActions = new ArrayList<>();
    List<Action> dividends = new ArrayList<>();
    for (Action a : known) {
      if (a.exDate() == null || a.kind() == null) {
        blocks.add("action with no ex-date or kind");
        continue;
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
            dividends.add(a);
          }
        }
        default -> blocks.add(a.kind() + " on " + a.exDate() + " is not modelled: " + a.reason());
      }
    }
    Set<LocalDate> priceDates =
        priceActions.stream().map(Action::exDate).collect(Collectors.toSet());
    for (Action d : dividends) {
      if (priceDates.contains(d.exDate())) {
        blocks.add("dividend and split or bonus share ex-date " + d.exDate() + "; not modelled");
      }
    }

    String hash = inputHash(bars, known, cutoff);
    List<Candle> execution = List.copyOf(bars);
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

    List<PriceAdjustments.Factor> split = new ArrayList<>();
    List<AppliedFactor> applied = new ArrayList<>();
    for (Action a : priceActions) {
      split.add(new PriceAdjustments.Factor(a.exDate(), a.priceFactor()));
      applied.add(
          new AppliedFactor(
              a.exDate(),
              a.kind(),
              a.priceFactor(),
              BigDecimal.ONE.divide(a.priceFactor(), 8, RoundingMode.HALF_UP)));
    }
    List<Candle> research = PriceAdjustments.apply(bars, split);

    List<PriceAdjustments.Factor> total = new ArrayList<>(split);
    for (Action d : dividends) {
      int index = indexOfFirstOnOrAfter(bars, d.exDate());
      if (index <= 0) {
        return blocked(
            List.of("dividend on " + d.exDate() + " has no prior session in the series"),
            execution,
            barsAfter,
            actionsAfter,
            hash,
            cutoff);
      }
      BigDecimal prev = bars.get(index - 1).close();
      BigDecimal factor = prev.subtract(d.cashPerShare()).divide(prev, MC);
      if (factor.signum() <= 0 || factor.compareTo(BigDecimal.ONE) >= 0) {
        return blocked(
            List.of("dividend on " + d.exDate() + " gives no valid total-return factor"),
            execution,
            barsAfter,
            actionsAfter,
            hash,
            cutoff);
      }
      total.add(new PriceAdjustments.Factor(d.exDate(), factor));
      applied.add(new AppliedFactor(d.exDate(), Kind.DIVIDEND, factor, null));
    }
    List<Candle> totalReturn = PriceAdjustments.apply(bars, total);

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

  private static Result blocked(
      List<String> reasons,
      List<Candle> execution,
      int barsAfter,
      int actionsAfter,
      String hash,
      LocalDate cutoff) {
    return new Result(
        VERSION,
        Outcome.BLOCKED,
        reasons,
        cutoff,
        execution,
        Optional.empty(),
        Optional.empty(),
        List.of(),
        barsAfter,
        actionsAfter,
        hash);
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
   * SHA-256 over the produced output: outcome, block reasons and each series that exists, in a
   * fixed text form. The same inputs must give the same value; the evidence writer checks this.
   */
  public static String outputHash(Result r) {
    StringBuilder text =
        new StringBuilder(r.version()).append('\n').append(r.outcome()).append('\n');
    for (String reason : r.blockReasons()) {
      text.append("R|").append(reason).append('\n');
    }
    appendSeries(text, "E", r.execution());
    r.research().ifPresent(s -> appendSeries(text, "S", s));
    r.totalReturn().ifPresent(s -> appendSeries(text, "T", s));
    return sha256(text.toString());
  }

  private static void appendSeries(StringBuilder text, String tag, List<Candle> series) {
    for (Candle c : series) {
      text.append(tag)
          .append('|')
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
  }

  private static String sha256(String text) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * SHA-256 over the inputs that were used (bars up to the cutoff, known actions), in a fixed text
   * form. Later bars and later actions do not change it, which is the point-in-time property.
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
      text.append("A|")
          .append(a.exDate())
          .append('|')
          .append(a.observedOn())
          .append('|')
          .append(a.kind())
          .append('|')
          .append(a.status())
          .append('|')
          .append(a.priceFactor() == null ? "" : a.priceFactor().toPlainString())
          .append('|')
          .append(a.cashPerShare() == null ? "" : a.cashPerShare().toPlainString())
          .append('\n');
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
