package com.auratrade.shadow;

import com.auratrade.backtest.GateRunService.ForwardDay;
import com.auratrade.backtest.GateRunService.ForwardTrade;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Compares a night's forward replay with what earlier nights booked (ADR 0074). Booked rows are
 * never rewritten: new trades and sessions are booked, and anything an earlier night booked that
 * the replay now shows differently is reported as drift. Drift means stored data changed underneath
 * the account (for example a price re-sync after a split), which a reader must see. Pure and
 * I/O-free.
 */
final class ShadowBooking {

  /** Equity differences below this are rounding, not drift. */
  static final BigDecimal EQUITY_TOLERANCE = BigDecimal.ONE;

  enum DriftKind {
    TRADE_CHANGED,
    TRADE_VANISHED,
    EQUITY_CHANGED
  }

  record Drift(DriftKind kind, String detail) {}

  record Plan(List<ForwardTrade> newTrades, List<ForwardDay> newDays, List<Drift> drift) {}

  record TradeKey(String symbol, LocalDate entryDate) {
    static TradeKey of(ForwardTrade t) {
      return new TradeKey(t.symbol(), t.entryDate());
    }
  }

  private ShadowBooking() {}

  static Plan reconcile(
      List<ForwardTrade> booked,
      List<ForwardDay> bookedDays,
      List<ForwardTrade> replayed,
      List<ForwardDay> replayedDays) {
    Map<TradeKey, ForwardTrade> bookedByKey = new HashMap<>();
    booked.forEach(t -> bookedByKey.put(TradeKey.of(t), t));
    List<ForwardTrade> newTrades = new ArrayList<>();
    List<Drift> drift = new ArrayList<>();
    Set<TradeKey> seen = new HashSet<>();
    for (ForwardTrade t : replayed) {
      TradeKey key = TradeKey.of(t);
      if (!seen.add(key)) {
        // Two closed trades in one share entered the same session cannot be told apart by the
        // key; book the first and report the second rather than lose it silently.
        drift.add(
            new Drift(DriftKind.TRADE_CHANGED, "second trade with the same key not booked: " + t));
        continue;
      }
      ForwardTrade before = bookedByKey.get(key);
      if (before == null) {
        newTrades.add(t);
      } else if (!sameTrade(before, t)) {
        drift.add(new Drift(DriftKind.TRADE_CHANGED, "booked " + before + ", now " + t));
      }
    }
    for (var e : bookedByKey.entrySet()) {
      if (!seen.contains(e.getKey())) {
        drift.add(new Drift(DriftKind.TRADE_VANISHED, "booked " + e.getValue()));
      }
    }

    Map<LocalDate, ForwardDay> bookedDayByDate = new HashMap<>();
    bookedDays.forEach(d -> bookedDayByDate.put(d.date(), d));
    List<ForwardDay> newDays = new ArrayList<>();
    for (ForwardDay d : replayedDays) {
      ForwardDay before = bookedDayByDate.get(d.date());
      if (before == null) {
        newDays.add(d);
      } else if (before.equity().subtract(d.equity()).abs().compareTo(EQUITY_TOLERANCE) >= 0
          || before.positions() != d.positions()) {
        drift.add(new Drift(DriftKind.EQUITY_CHANGED, "booked " + before + ", now " + d));
      }
    }
    return new Plan(List.copyOf(newTrades), List.copyOf(newDays), List.copyOf(drift));
  }

  /**
   * Same trade: the entry price at the stored scale (4 places, as NUMERIC(18,4) keeps it), net to
   * the rupee. Without the rounding every booked trade would look changed on the next night.
   */
  static boolean sameTrade(ForwardTrade a, ForwardTrade b) {
    return Objects.equals(a.signalDate(), b.signalDate())
        && stored(a.entryPrice()).compareTo(stored(b.entryPrice())) == 0
        && a.quantity() == b.quantity()
        && Objects.equals(a.exitDate(), b.exitDate())
        && Objects.equals(a.exitReason(), b.exitReason())
        && a.sessionsHeld() == b.sessionsHeld()
        && a.netPnl().subtract(b.netPnl()).abs().compareTo(EQUITY_TOLERANCE) < 0;
  }

  static BigDecimal stored(BigDecimal price) {
    return price.setScale(4, java.math.RoundingMode.HALF_UP);
  }
}
