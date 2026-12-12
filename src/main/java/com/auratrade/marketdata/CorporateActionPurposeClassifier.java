package com.auratrade.marketdata;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the raw NSE corporate-action "PURPOSE" text into typed components (OM-27, 10631 / 10647).
 *
 * <p>Pure and offline: no I/O, no provider calls, no data. The raw text is always kept on the
 * result. A component carries a price factor only when the ratio is stated and unambiguous, and
 * only the kinds that the price-adjustment contract may use. Anything else is quarantined, with the
 * reason recorded, and never converted into a factor by guesswork.
 *
 * <p>Factor conventions (applied to bars before the ex-date): bonus A:B gives B/(A+B); a split from
 * face value {@code old} to {@code new} gives new/old.
 */
public final class CorporateActionPurposeClassifier {

  private static final MathContext MC = MathContext.DECIMAL64;

  /** Kinds a component can take. Only BONUS and SPLIT carry a price factor. */
  public enum Kind {
    BONUS,
    SPLIT,
    DIVIDEND,
    BUYBACK,
    RIGHTS,
    MERGER_OR_DEMERGER,
    SCHEME_OF_ARRANGEMENT,
    NON_EQUITY_BONUS,
    AGM_INFORMATIONAL,
    UNRECOGNIZED
  }

  /** Lexical classification only; QUARANTINED components must not feed any factor. */
  public enum Status {
    CLASSIFIED,
    QUARANTINED
  }

  /**
   * One component of a row. {@code factor} is set only for a CLASSIFIED BONUS or SPLIT. {@code
   * reason} explains a quarantine and is blank otherwise.
   */
  public record Component(Kind kind, Status status, BigDecimal factor, String reason) {}

  /** Every component of one raw purpose string, with that string kept verbatim. */
  public record Result(String rawPurpose, List<Component> components) {

    public Result {
      components = List.copyOf(components);
    }

    /** Lexical completeness only; not evidence of event validity or economic readiness. */
    public boolean fullyClassified() {
      return !components.isEmpty()
          && components.stream().allMatch(c -> c.status() == Status.CLASSIFIED);
    }
  }

  private static final Pattern BONUS_RATIO = Pattern.compile("BONUS\\s*(\\d+)\\s*:\\s*(\\d+)");

  /** "From Rs 10/- ... To Rs 2/-": old and new face values, in that order. */
  private static final Pattern SPLIT_FROM_TO =
      Pattern.compile(
          "(?:FROM|FRM)\\s*RS\\.?\\s*(\\d+(?:\\.\\d+)?).*?\\bTO\\s*RS\\.?\\s*(\\d+(?:\\.\\d+)?)");

  private CorporateActionPurposeClassifier() {}

  /** Classifies one raw purpose string. Blank input is quarantined, never classified. */
  public static Result classify(String rawPurpose) {
    String raw = rawPurpose == null ? "" : rawPurpose;
    String text = raw.trim().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
    if (text.isEmpty() || text.equals("-")) {
      return new Result(raw, List.of(quarantine(Kind.UNRECOGNIZED, "blank purpose")));
    }

    if (containsAny(
        text,
        "CANCEL",
        "WITHDRAW",
        "REVIS",
        "PROPOS",
        "SUBJECT TO",
        "RESCHEDUL",
        "CORRIGENDUM",
        "POSTPON",
        "DEFER",
        "RECOMMEND")) {
      return new Result(
          raw, List.of(quarantine(Kind.UNRECOGNIZED, "event status needs verification")));
    }

    boolean hasBonus = text.contains("BONUS");
    boolean hasSplit = containsAny(text, "SPLT", "SPLIT", "SUB-DIVISION", "SUBDIVISION");
    boolean hasDividend = containsAny(text, "DIVIDEND", " DIV ", "DIV-", "DIV ");
    boolean nonEquity = containsAny(text, "DEBENTURE", "PREFERENCE", "PREF SHARE");

    // Combined bonus and split: the order and basis are not verified, so the whole row is held.
    if (hasBonus && hasSplit) {
      return new Result(
          raw,
          List.of(quarantine(Kind.UNRECOGNIZED, "combined bonus and split: order not verified")));
    }

    List<Component> out = new ArrayList<>();

    if (containsAny(text, "SCHEME OF ARRANGEMENT", "SCHEME OF AMALGAMATION")) {
      out.add(quarantine(Kind.SCHEME_OF_ARRANGEMENT, "scheme needs additional filings"));
    } else if (containsAny(text, "DEMERGER", "MERGER", "AMALGAMATION")) {
      out.add(quarantine(Kind.MERGER_OR_DEMERGER, "successor and cash accounting not verified"));
    }

    if (hasBonus) {
      if (nonEquity) {
        out.add(quarantine(Kind.NON_EQUITY_BONUS, "bonus debentures or preference shares"));
      } else {
        out.add(bonusComponent(text));
      }
    }

    if (hasSplit) {
      out.add(nonEquity ? quarantine(Kind.SPLIT, "non-equity split terms") : splitComponent(text));
    }

    if (containsAny(text, "BUY BACK", "BUYBACK", "BUY-BACK")) {
      out.add(new Component(Kind.BUYBACK, Status.CLASSIFIED, null, ""));
    }

    if (containsAny(text, "RIGHTS")) {
      out.add(quarantine(Kind.RIGHTS, "issue price needed; premium alone is not enough"));
    }

    if (hasDividend) {
      out.add(new Component(Kind.DIVIDEND, Status.CLASSIFIED, null, ""));
    }

    if (containsAny(text, "ANNUAL GENERAL MEETING", "AGM") && out.isEmpty()) {
      out.add(new Component(Kind.AGM_INFORMATIONAL, Status.CLASSIFIED, null, ""));
    }

    if (out.isEmpty()) {
      out.add(quarantine(Kind.UNRECOGNIZED, "no known action keyword"));
    }
    if (out.stream().anyMatch(c -> c.status() == Status.QUARANTINED)) {
      out.replaceAll(
          c -> c.factor() == null ? c : quarantine(c.kind(), "another component is unresolved"));
    }
    return new Result(raw, List.copyOf(out));
  }

  private static Component bonusComponent(String text) {
    Matcher m = BONUS_RATIO.matcher(text);
    if (!m.find()) {
      return quarantine(Kind.BONUS, "bonus ratio not stated");
    }
    BigDecimal a = new BigDecimal(m.group(1));
    BigDecimal b = new BigDecimal(m.group(2));
    if (a.signum() <= 0 || b.signum() <= 0) {
      return quarantine(Kind.BONUS, "bonus ratio not positive");
    }
    if (Pattern.compile("\\d+\\s*:\\s*\\d+").matcher(text).results().count() != 1) {
      return quarantine(Kind.BONUS, "multiple or ambiguous ratios");
    }
    BigDecimal factor = b.divide(a.add(b), MC);
    return new Component(Kind.BONUS, Status.CLASSIFIED, factor, "");
  }

  private static Component splitComponent(String text) {
    Matcher m = SPLIT_FROM_TO.matcher(text);
    if (!m.find()) {
      return quarantine(Kind.SPLIT, "split face values not stated");
    }
    BigDecimal oldFv = new BigDecimal(m.group(1));
    BigDecimal newFv = new BigDecimal(m.group(2));
    if (oldFv.signum() <= 0 || newFv.signum() <= 0) {
      return quarantine(Kind.SPLIT, "split face value not positive");
    }
    if (newFv.compareTo(oldFv) >= 0) {
      return quarantine(Kind.SPLIT, "split does not reduce face value");
    }
    if (m.find()) {
      return quarantine(Kind.SPLIT, "multiple split terms");
    }
    return new Component(Kind.SPLIT, Status.CLASSIFIED, newFv.divide(oldFv, MC), "");
  }

  private static Component quarantine(Kind kind, String reason) {
    return new Component(kind, Status.QUARANTINED, null, reason);
  }

  private static boolean containsAny(String text, String... needles) {
    for (String n : needles) {
      if (text.contains(n)) return true;
    }
    return false;
  }
}
