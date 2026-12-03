package com.auratrade.overview;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * The market on the last stored session (ADR 0070): indices, sectors, breadth, the regime with the
 * conditions behind it, and a narrative built in code from those numbers. Every value comes from
 * stored end-of-day candles; nothing is estimated, and anything not loaded says so.
 *
 * @param session the regime index's last stored session
 * @param market whether the exchange session is open now (from the trading calendar)
 * @param indices key indices in configured order; {@code loaded} is false when none are stored
 * @param volatility the volatility index, or null when not configured
 * @param breadth advances, declines and shares above their 50-session average; null without data
 * @param sectors sector indices, best day first; unloaded ones last
 * @param caveats what the numbers do not cover
 */
public record MarketOverview(
    LocalDate session,
    MarketStatus market,
    Instant computedAt,
    String source,
    List<IndexQuote> indices,
    IndexQuote volatility,
    Breadth breadth,
    List<SectorMove> sectors,
    Regime regime,
    Story story,
    List<String> caveats) {

  public enum MarketStatus {
    PRE_OPEN,
    OPEN,
    CLOSED,
    NON_TRADING_DAY,
    UNKNOWN
  }

  /**
   * @param spark up to the last 30 closes, oldest first, for a sparkline
   * @param loaded false when no candles are stored for the index (all values null)
   */
  public record IndexQuote(
      String symbol,
      String label,
      boolean loaded,
      LocalDate session,
      BigDecimal close,
      BigDecimal change,
      BigDecimal changePct,
      List<BigDecimal> spark) {}

  /**
   * @param changePct one-session change in percent
   * @param change5Pct five-session change in percent
   * @param aboveEma50 close above its 50-session EMA, or null with too little history
   */
  public record SectorMove(
      String label,
      String symbol,
      boolean loaded,
      LocalDate session,
      BigDecimal changePct,
      BigDecimal change5Pct,
      Boolean aboveEma50) {}

  /**
   * Shares with a bar on the session. A one-day move over 40% is counted as {@code skipped}
   * (possible corporate action), as the screener does.
   */
  public record Breadth(
      LocalDate session,
      int advances,
      int declines,
      int unchanged,
      int skipped,
      int aboveSma50,
      int withSma50,
      BigDecimal advancingPct,
      BigDecimal aboveSma50Pct) {}

  /**
   * One check behind the regime. {@code met} is null when the input is not loaded.
   *
   * @param evidence the numbers that decided it
   */
  public record Condition(String id, String label, Boolean met, String evidence) {}

  /**
   * @param label BULLISH, SIDEWAYS, BEARISH (NIFTY rules, ADR 0048) or UNAVAILABLE
   * @param met conditions that hold; {@code known} conditions had data, {@code total} were asked
   */
  public record Regime(
      String label, String evidence, List<Condition> conditions, int met, int known, int total) {}

  /** A narrative written by code from the numbers above (not by a model). */
  public record Story(String headline, String body, List<Tag> tags) {}

  /**
   * @param tone positive, negative or neutral
   */
  public record Tag(String label, String tone) {}
}
