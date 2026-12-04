package com.auratrade.llmgateway;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks a model's reply against the fact sheet it was given (ADR 0073): every number in the reply
 * that the facts do not contain is returned, so the page can flag it. Small whole numbers (list
 * numbering, counts in prose) are not checked. A number may be rounded to 0, 1 or 2 decimals.
 */
public final class NumberGrounding {

  /** Whole numbers up to this are list numbering and counts in prose; they are not checked. */
  public static final int SMALL = 10;

  private static final Pattern NUMBER = Pattern.compile("(?<![\\w.])[-+]?\\d[\\d,]*(?:\\.\\d+)?");

  private NumberGrounding() {}

  /** Numbers in the answer that the grounding text does not contain, in order of appearance. */
  public static List<String> unverifiedNumbers(String answer, String grounding) {
    Set<String> known = new LinkedHashSet<>();
    Matcher g = NUMBER.matcher(grounding == null ? "" : grounding);
    while (g.find()) {
      BigDecimal v = value(g.group());
      if (v == null) continue;
      for (BigDecimal x : List.of(v, v.abs())) {
        known.add(plain(x));
        for (int d = 0; d <= 2; d++) known.add(plain(x.setScale(d, RoundingMode.HALF_UP)));
      }
    }
    Set<String> out = new LinkedHashSet<>();
    Matcher a = NUMBER.matcher(answer == null ? "" : answer);
    while (a.find()) {
      BigDecimal v = value(a.group());
      if (v == null) continue;
      if (v.scale() <= 0 && v.abs().compareTo(BigDecimal.valueOf(SMALL)) <= 0) continue;
      if (!known.contains(plain(v)) && !known.contains(plain(v.abs()))) out.add(a.group());
    }
    return List.copyOf(out);
  }

  private static BigDecimal value(String token) {
    try {
      return new BigDecimal(token.replace(",", "").replace("+", ""));
    } catch (NumberFormatException e) {
      return null;
    }
  }

  private static String plain(BigDecimal v) {
    BigDecimal s = v.stripTrailingZeros();
    return (s.scale() < 0 ? s.setScale(0) : s).toPlainString();
  }
}
