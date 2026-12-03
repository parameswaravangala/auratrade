package com.auratrade.paperbroker;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * An account's trading settings (ADR 0079 slice 5). Fractions: riskPerTrade 0.01 is 1% of equity.
 * Pure; the rules are the same as when an account is opened.
 */
public record AccountSettings(
    String screen,
    int maxPositions,
    BigDecimal riskPerTrade,
    BigDecimal maxPosition,
    BigDecimal atrMultiple,
    int maxHoldSessions,
    boolean regimeFilter,
    int slippageBps) {

  /** One stored version. */
  public record Version(
      long accountId,
      int version,
      AccountSettings settings,
      LocalDate effectiveFrom,
      String reason,
      String createdBy,
      Instant createdAt) {}

  /** A field that differs between two versions, for the audit log and the screen. */
  public record Change(String field, String from, String to) {}

  public static AccountSettings of(PaperRepository.Account a) {
    return new AccountSettings(
        a.screen(),
        a.maxPositions(),
        a.riskPerTrade(),
        a.maxPosition(),
        a.atrMultiple(),
        a.maxHoldSessions(),
        a.regimeFilter(),
        a.slippageBps());
  }

  /** The account with these settings in place of its own, for processing one session. */
  public PaperRepository.Account applyTo(PaperRepository.Account a) {
    return new PaperRepository.Account(
        a.id(),
        a.name(),
        screen,
        a.initialCapital(),
        a.cash(),
        maxPositions,
        riskPerTrade,
        maxPosition,
        atrMultiple,
        maxHoldSessions,
        regimeFilter,
        slippageBps,
        a.goLiveCriteria(),
        a.startedOn(),
        a.active(),
        a.status());
  }

  /** The broken rule, or null. Limits are deliberately loose; the owner sets real policy. */
  public String problem() {
    if (screen == null || screen.isBlank()) return "a screen is required";
    if (maxPositions < 1 || maxPositions > 50) return "max positions is 1 to 50";
    if (riskPerTrade.signum() <= 0 || riskPerTrade.compareTo(new BigDecimal("0.05")) > 0) {
      return "risk per trade is above 0% and at most 5%";
    }
    if (maxPosition.signum() <= 0 || maxPosition.compareTo(BigDecimal.ONE) > 0) {
      return "max position is above 0% and at most 100%";
    }
    if (atrMultiple.signum() <= 0 || atrMultiple.compareTo(BigDecimal.TEN) > 0) {
      return "the ATR multiple is above 0 and at most 10";
    }
    if (maxHoldSessions < 1 || maxHoldSessions > 500) return "the holding limit is 1 to 500";
    if (slippageBps < 0 || slippageBps > 500) return "slippage is 0 to 500 basis points";
    return null;
  }

  /** Fields that differ, in a fixed order. */
  public List<Change> changesTo(AccountSettings next) {
    List<Change> out = new ArrayList<>();
    add(out, "screen", screen, next.screen);
    add(out, "maxPositions", maxPositions, next.maxPositions);
    add(out, "riskPerTrade", riskPerTrade, next.riskPerTrade);
    add(out, "maxPosition", maxPosition, next.maxPosition);
    add(out, "atrMultiple", atrMultiple, next.atrMultiple);
    add(out, "maxHoldSessions", maxHoldSessions, next.maxHoldSessions);
    add(out, "regimeFilter", regimeFilter, next.regimeFilter);
    add(out, "slippageBps", slippageBps, next.slippageBps);
    return List.copyOf(out);
  }

  private static void add(List<Change> out, String field, Object from, Object to) {
    String a =
        from instanceof BigDecimal b ? b.stripTrailingZeros().toPlainString() : from.toString();
    String b = to instanceof BigDecimal c ? c.stripTrailingZeros().toPlainString() : to.toString();
    if (!a.equals(b)) {
      out.add(new Change(field, a, b));
    }
  }
}
