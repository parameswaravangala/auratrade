package com.auratrade.overview;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Strategy health for the Intelligence Center (ADR 0073): each registered strategy with its latest
 * stored gate result (ADR 0042) and lifecycle status, and each paper account against NIFTY since it
 * started. Read from stored results; nothing is recomputed and nothing is approved here.
 */
public record StrategyHealth(
    Instant computedAt, List<StrategyRow> strategies, List<PaperRow> paper, List<String> caveats) {

  /**
   * @param lifecycle APPROVED, PAPER_TRADING, PAUSED, RETIRED, or null when never approved
   * @param validation the latest completed gate run, or null when none completed
   * @param lastAttempt the latest gate run of any status, or null when none was submitted
   */
  public record StrategyRow(
      String id, String name, String lifecycle, Validation validation, Attempt lastAttempt) {}

  /** A completed gate run. {@code checksPassed} of {@code checksTotal} is a count, not a score. */
  public record Validation(
      UUID jobId,
      String ref,
      Instant finishedAt,
      boolean passed,
      LocalDate from,
      LocalDate oosStart,
      LocalDate to,
      int checksPassed,
      int checksTotal,
      List<Check> checks,
      Integer oosTrades,
      BigDecimal oosWinRatePct,
      BigDecimal oosProfitFactor,
      BigDecimal oosExpectancyInr,
      BigDecimal maxDrawdownPct,
      Integer settingsBeatingNifty,
      Integer settingCount) {}

  public record Check(String name, boolean passed, String value, String threshold) {}

  public record Attempt(String status, Instant at, String error) {}

  /**
   * A paper account. Returns are since the account started, against NIFTY over the same sessions;
   * null when the data for either end is missing.
   */
  public record PaperRow(
      long id,
      String name,
      String screen,
      boolean active,
      LocalDate startedOn,
      BigDecimal initialCapital,
      LocalDate session,
      BigDecimal equity,
      Integer positions,
      BigDecimal returnPct,
      BigDecimal niftyReturnPct,
      int closedTrades,
      int winningTrades,
      String strategyRef) {}
}
