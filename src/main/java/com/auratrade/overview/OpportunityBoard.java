package com.auratrade.overview;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Today's discovery candidates as cards for the Intelligence Center (ADR 0071): rank and rank
 * change against the previous session, end-of-day price and sparkline, and each tag's measured hit
 * rate next to the all-share control. Research candidates, not trade approvals.
 */
public record OpportunityBoard(
    LocalDate session,
    LocalDate previousSession,
    Instant computedAt,
    String source,
    Engine engine,
    List<Card> cards,
    TagEvidence evidence,
    List<String> caveats) {

  /**
   * Counts over every qualifying share, not only the cards. {@code newToday} is null when the
   * previous session could not be ranked.
   */
  public record Engine(
      int scanned,
      int scored,
      int qualified,
      BigDecimal minScore,
      Integer newToday,
      Map<String, Integer> tagCounts) {}

  /**
   * {@code previousRank} is null when the share did not qualify in the previous session (or that
   * session is unknown); {@code rankChange} is positive when the share moved up.
   */
  public record Card(
      int rank,
      Integer previousRank,
      Integer rankChange,
      boolean newToday,
      String symbol,
      String name,
      BigDecimal score,
      List<String> tags,
      Price price,
      TagEvidence.Stat bestTag,
      List<Factor> factors,
      List<String> unavailableFactors,
      BigDecimal return20d,
      BigDecimal relativeStrength60d,
      BigDecimal volumeRatio20d,
      BigDecimal rsi14,
      BigDecimal distanceFrom52wHigh) {}

  /** End-of-day close (split- and bonus-adjusted, ADR 0068) and the last closes, oldest first. */
  public record Price(
      LocalDate session,
      BigDecimal close,
      BigDecimal change,
      BigDecimal changePct,
      List<BigDecimal> spark) {}

  public record Factor(String id, BigDecimal score, String evidence) {}
}
