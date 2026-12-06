package com.auratrade.news;

import java.util.EnumSet;
import java.util.Set;
import java.util.regex.Pattern;

/** Structural check for a proposed evidence summary before any publication. */
public final class EvidenceTextValidation {
  public enum Finding {
    MISSING_CITATION,
    UNKNOWN_CITATION,
    UNKNOWN_SLOT,
    DIGIT_OUTSIDE_SLOT
  }

  private static final Pattern TOKEN = Pattern.compile("\\{[Ff]\\p{Nd}+}|\\[[Ee]\\p{Nd}+\\]");
  private static final Pattern SENTENCE = Pattern.compile("(?<=[.!?])\\s+");

  private EvidenceTextValidation() {}

  /** Each sentence needs a reference. Known slots and citations are the only allowed digits. */
  public static Set<Finding> validate(String output, Set<String> factIds, Set<String> evidenceIds) {
    var findings = EnumSet.noneOf(Finding.class);
    if (output == null || output.isBlank()) {
      return Set.of(Finding.MISSING_CITATION);
    }
    for (String sentence : SENTENCE.split(output.strip())) {
      var tokens = TOKEN.matcher(sentence);
      boolean cited = false;
      while (tokens.find()) {
        String token = tokens.group();
        String id = token.substring(1, token.length() - 1);
        if (token.startsWith("[")) {
          cited = true;
          if (!evidenceIds.contains(id)) findings.add(Finding.UNKNOWN_CITATION);
        } else if (!factIds.contains(id)) {
          findings.add(Finding.UNKNOWN_SLOT);
        }
      }
      if (!cited) findings.add(Finding.MISSING_CITATION);
      if (tokens.replaceAll("").codePoints().anyMatch(Character::isDigit)) {
        findings.add(Finding.DIGIT_OUTSIDE_SLOT);
      }
    }
    return Set.copyOf(findings);
  }
}
