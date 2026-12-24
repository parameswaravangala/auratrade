package com.auratrade.marketdata;

import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Checks a series of candles (one instrument, one interval, oldest first) before it is used.
 *
 * <p>ERROR codes: NON_POSITIVE_PRICE, OHLC_INCONSISTENT, NEGATIVE_VOLUME, DUPLICATE_TIMESTAMP,
 * OUT_OF_ORDER, NOT_TRADING_DAY, OUTSIDE_SESSION, DAY_NOT_AT_MIDNIGHT. WARNING codes:
 * MISSING_TRADING_DAY (DAY only), PLACEHOLDER_BAR_DROPPED (from {@link #dropPlaceholderBars}),
 * CLOSING_AUCTION_BAR_DROPPED (from {@link #dropClosingAuctionBars}), EXTREME_MOVE, STALE_PRICE
 * (DAY only).
 *
 * <p>An EXTREME_MOVE is expected around splits and bonuses until corporate-action adjustment exists
 * (see the backlog), so it is a warning, not an error. Throws CalendarNotCoveredException if the
 * data touches a year the calendar does not cover.
 */
public final class CandleValidator {

  private final TradingCalendar calendar;
  private final QualityRules rules;

  public CandleValidator(TradingCalendar calendar, QualityRules rules) {
    this.calendar = calendar;
    this.rules = rules;
  }

  /** Candles kept after removing provider placeholders, and a warning for each one removed. */
  public record Cleaned(List<Candle> kept, List<QualityIssue> dropped) {}

  /**
   * Removes daily placeholder bars: a bar on a day the calendar says was closed, with zero volume
   * and open = high = low = close. Such a bar cannot be a trade; Upstox returns them on some closed
   * days (seen on Saturday 2025-04-26). Each removal is a PLACEHOLDER_BAR_DROPPED warning. A bar on
   * a closed day that has volume is kept, so {@link #validate} still reports NOT_TRADING_DAY.
   */
  public Cleaned dropPlaceholderBars(Interval interval, List<Candle> candles) {
    if (interval != Interval.DAY) {
      return new Cleaned(candles, List.of());
    }
    Map<Instant, List<Candle>> byTs = groupByTimestamp(candles);
    List<Candle> kept = new ArrayList<>(candles.size());
    List<QualityIssue> dropped = new ArrayList<>();
    Set<Instant> warned = new HashSet<>();
    for (Candle c : candles) {
      List<Candle> copies = byTs.get(c.ts());
      // A placeholder group is dropped only when every copy at that timestamp is the same
      // placeholder. Zero-price bars are malformed evidence and conflicting copies are kept, so
      // both reach validate() as errors rather than being removed silently.
      boolean placeholderGroup =
          isFlatAndEmpty(c)
              && isPositive(c)
              && !calendar.isTradingDay(c.tradingDate())
              && copies.stream().allMatch(other -> identicalBar(c, other));
      if (placeholderGroup) {
        if (warned.add(c.ts())) {
          dropped.add(
              warning(
                  "PLACEHOLDER_BAR_DROPPED",
                  c.ts(),
                  "flat zero-volume bar on closed day "
                      + c.tradingDate()
                      + " removed ("
                      + copies.size()
                      + " identical copies)"));
        }
      } else {
        kept.add(c);
      }
    }
    return new Cleaned(List.copyOf(kept), List.copyOf(dropped));
  }

  /** NSE's closing auction runs 15:30 to 15:40 IST from this date; before it, no bar is dropped. */
  static final LocalDate CLOSING_AUCTION_FROM = LocalDate.of(2026, 12, 7);

  static final java.time.LocalTime CLOSING_AUCTION_END = java.time.LocalTime.of(15, 40);

  /**
   * Removes intraday bars of the closing auction (15:30 to 15:40 IST) on an ordinary trading day
   * from {@link #CLOSING_AUCTION_FROM}. Upstox sends them for the shares that have the auction. Our
   * intraday series is continuous trading, 09:15 to 15:30; the daily bar carries the official
   * close. Any other bar outside the session is kept, so {@link #validate} still refuses it.
   */
  public Cleaned dropClosingAuctionBars(Interval interval, List<Candle> candles) {
    if (!interval.isIntraday()) {
      return new Cleaned(candles, List.of());
    }
    List<Candle> kept = new ArrayList<>(candles.size());
    List<QualityIssue> dropped = new ArrayList<>();
    for (Candle c : candles) {
      java.time.LocalTime t = c.ts().atZone(MarketZones.IST).toLocalTime();
      LocalDate date = c.tradingDate();
      if (!date.isBefore(CLOSING_AUCTION_FROM)
          && !t.isBefore(TradingCalendar.SESSION_CLOSE)
          && t.isBefore(CLOSING_AUCTION_END)
          && calendar.isTradingDay(date)
          && !calendar.isSpecialSession(date)) {
        dropped.add(warning("CLOSING_AUCTION_BAR_DROPPED", c.ts(), "closing auction bar left out"));
      } else {
        kept.add(c);
      }
    }
    return new Cleaned(List.copyOf(kept), List.copyOf(dropped));
  }

  /**
   * Checks raw records before any normalization: null fields (MALFORMED_CANDLE), daily bars not at
   * IST midnight (DAY_NOT_AT_MIDNIGHT), records out of order (OUT_OF_ORDER) and copies at one
   * timestamp that differ (DUPLICATE_TIMESTAMP). Every check runs on the provider's records as
   * received, so a placeholder removal or collapse cannot hide them. Returns ERROR issues only; an
   * empty list means the raw records are sound.
   */
  public List<QualityIssue> preflight(Interval interval, List<Candle> raw) {
    List<QualityIssue> issues = new ArrayList<>();
    for (int i = 0; i < raw.size(); i++) {
      Candle c = raw.get(i);
      if (c == null
          || c.ts() == null
          || c.open() == null
          || c.high() == null
          || c.low() == null
          || c.close() == null) {
        issues.add(
            error(
                "MALFORMED_CANDLE",
                c == null ? null : c.ts(),
                "record " + i + " has a missing field; the batch is refused"));
        return issues;
      }
      if (interval == Interval.DAY
          && !c.ts().equals(c.tradingDate().atStartOfDay(MarketZones.IST).toInstant())) {
        issues.add(
            error("DAY_NOT_AT_MIDNIGHT", c.ts(), "daily candle not stamped at IST midnight"));
      }
    }
    for (int i = 1; i < raw.size(); i++) {
      if (raw.get(i).ts().isBefore(raw.get(i - 1).ts())) {
        issues.add(
            error(
                "OUT_OF_ORDER",
                raw.get(i).ts(),
                "record " + i + " is earlier than record " + (i - 1)));
      }
    }
    for (Map.Entry<Instant, List<Candle>> group : groupByTimestamp(raw).entrySet()) {
      List<Candle> copies = group.getValue();
      Candle first = copies.get(0);
      if (copies.size() > 1 && copies.stream().anyMatch(other -> !identicalBar(first, other))) {
        issues.add(
            error(
                "DUPLICATE_TIMESTAMP",
                group.getKey(),
                copies.size() + " copies at " + group.getKey() + " differ; none is chosen"));
      }
    }
    return issues;
  }

  private static Map<Instant, List<Candle>> groupByTimestamp(List<Candle> candles) {
    Map<Instant, List<Candle>> groups = new HashMap<>();
    for (Candle c : candles) {
      groups.computeIfAbsent(c.ts(), k -> new ArrayList<>()).add(c);
    }
    return groups;
  }

  /**
   * Collapses adjacent exact duplicates: consecutive candles with the same timestamp and identical
   * OHLCV values (prices compared by value, so 1.5 and 1.50 are equal). One copy is kept and an
   * EXACT_DUPLICATE_COLLAPSED warning records the timestamp and the number of copies removed.
   *
   * <p>Only adjacent copies collapse. Conflicting copies at the same timestamp are all kept, so
   * {@link #validate} reports DUPLICATE_TIMESTAMP as an ERROR and the batch is not stored. Copies
   * separated by another candle are not collapsed either, so out-of-order evidence is preserved. No
   * winner is chosen between conflicting copies. Identical copies have the same validity, so the
   * one kept is still validated.
   */
  public Cleaned collapseExactDuplicates(Interval interval, List<Candle> candles) {
    List<Candle> kept = new ArrayList<>(candles.size());
    List<QualityIssue> collapsed = new ArrayList<>();
    int i = 0;
    while (i < candles.size()) {
      Candle first = candles.get(i);
      int j = i + 1;
      while (j < candles.size() && identicalBar(first, candles.get(j))) {
        j++;
      }
      kept.add(first);
      int copies = j - i;
      if (copies > 1) {
        collapsed.add(
            warning(
                "EXACT_DUPLICATE_COLLAPSED",
                first.ts(),
                copies
                    + " identical copies at "
                    + first.ts()
                    + " collapsed to one; "
                    + (copies - 1)
                    + " removed"));
      }
      i = j;
    }
    return new Cleaned(List.copyOf(kept), List.copyOf(collapsed));
  }

  private static boolean identicalBar(Candle a, Candle b) {
    return a.ts().equals(b.ts())
        && a.volume() == b.volume()
        && a.open().compareTo(b.open()) == 0
        && a.high().compareTo(b.high()) == 0
        && a.low().compareTo(b.low()) == 0
        && a.close().compareTo(b.close()) == 0;
  }

  private static boolean isPositive(Candle c) {
    return c.open().signum() > 0
        && c.high().signum() > 0
        && c.low().signum() > 0
        && c.close().signum() > 0;
  }

  public QualityReport validate(Interval interval, List<Candle> candles) {
    List<QualityIssue> issues = new ArrayList<>();
    Candle prev = null;
    int flatRun = 0;

    for (Candle c : candles) {
      checkPrices(c, issues);
      if (c.volume() < 0) {
        issues.add(error("NEGATIVE_VOLUME", c.ts(), "volume " + c.volume()));
      }

      LocalDate date = c.tradingDate();
      if (interval == Interval.DAY
          && !c.ts()
              .equals(date.atStartOfDay(com.auratrade.platform.time.MarketZones.IST).toInstant())) {
        issues.add(
            error("DAY_NOT_AT_MIDNIGHT", c.ts(), "daily candle not stamped at IST midnight"));
      }
      if (!calendar.isTradingDay(date)) {
        issues.add(error("NOT_TRADING_DAY", c.ts(), date + " is not a trading day"));
      } else if (interval.isIntraday() && !calendar.isWithinSession(c.ts())) {
        issues.add(error("OUTSIDE_SESSION", c.ts(), "candle outside 09:15-15:30 IST"));
      }

      if (prev != null) {
        int order = c.ts().compareTo(prev.ts());
        if (order == 0) {
          issues.add(error("DUPLICATE_TIMESTAMP", c.ts(), "same timestamp as previous candle"));
        } else if (order < 0) {
          issues.add(error("OUT_OF_ORDER", c.ts(), "earlier than the previous candle"));
        } else {
          if (interval == Interval.DAY) {
            checkMissingDays(prev, c, issues);
          }
          checkMove(interval, prev, c, issues);
        }
      }

      if (interval == Interval.DAY) {
        flatRun = isFlatAndEmpty(c) ? flatRun + 1 : 0;
        if (flatRun == rules.staleRun()) {
          issues.add(
              warning(
                  "STALE_PRICE",
                  c.ts(),
                  flatRun + " consecutive flat candles with no volume (suspended or bad feed?)"));
        }
      }
      prev = c;
    }
    return new QualityReport(issues);
  }

  private void checkPrices(Candle c, List<QualityIssue> issues) {
    if (c.open().signum() <= 0
        || c.high().signum() <= 0
        || c.low().signum() <= 0
        || c.close().signum() <= 0) {
      issues.add(error("NON_POSITIVE_PRICE", c.ts(), "a price is zero or negative"));
      return;
    }
    BigDecimal top = c.open().max(c.close());
    BigDecimal bottom = c.open().min(c.close());
    if (c.high().compareTo(top) < 0
        || c.low().compareTo(bottom) > 0
        || c.high().compareTo(c.low()) < 0) {
      issues.add(error("OHLC_INCONSISTENT", c.ts(), "high/low do not bracket open and close"));
    }
  }

  private void checkMissingDays(Candle prev, Candle c, List<QualityIssue> issues) {
    LocalDate from = prev.tradingDate().plusDays(1);
    LocalDate to = c.tradingDate().minusDays(1);
    int missing = calendar.tradingDaysBetween(from, to).size();
    if (missing > 0) {
      issues.add(
          warning(
              "MISSING_TRADING_DAY",
              c.ts(),
              missing + " trading day(s) missing before " + c.tradingDate()));
    }
  }

  private void checkMove(Interval interval, Candle prev, Candle c, List<QualityIssue> issues) {
    if (prev.close().signum() <= 0 || c.close().signum() <= 0) {
      return;
    }
    BigDecimal move =
        c.close().divide(prev.close(), MathContext.DECIMAL64).subtract(BigDecimal.ONE).abs();
    BigDecimal limit = interval == Interval.DAY ? rules.maxDailyMove() : rules.maxIntradayMove();
    if (move.compareTo(limit) > 0) {
      issues.add(
          warning(
              "EXTREME_MOVE",
              c.ts(),
              "close moved "
                  + move.movePointRight(2).setScale(1, java.math.RoundingMode.HALF_UP)
                  + "%"));
    }
  }

  private static boolean isFlatAndEmpty(Candle c) {
    return c.volume() == 0
        && c.open().compareTo(c.high()) == 0
        && c.open().compareTo(c.low()) == 0
        && c.open().compareTo(c.close()) == 0;
  }

  private static QualityIssue error(String code, Instant ts, String message) {
    return new QualityIssue(Severity.ERROR, code, ts, message);
  }

  private static QualityIssue warning(String code, Instant ts, String message) {
    return new QualityIssue(Severity.WARNING, code, ts, message);
  }
}
