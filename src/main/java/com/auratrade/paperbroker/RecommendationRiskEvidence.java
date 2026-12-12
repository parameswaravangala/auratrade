package com.auratrade.paperbroker;

import com.auratrade.marketdata.CalendarNotCoveredException;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.time.MarketZones;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Point-in-time evidence for the read-only recommendation preview. */
@Service
public class RecommendationRiskEvidence {
  private static final int LIQUIDITY_SESSIONS = DecisionBrief.LIQUIDITY_SESSIONS;

  public record Check(
      String blocker,
      LocalDate expectedDailySession,
      LocalDate dailySession,
      BigDecimal averageTradedValue,
      BigDecimal minimumTradedValue,
      Instant latestCompleteMinute) {}

  private record Daily(LocalDate session, BigDecimal tradedValue) {}

  record Minute(Instant start, boolean complete) {}

  private final JdbcClient jdbc;
  private final TradingCalendar calendar;
  private final String dailySource;
  private final BigDecimal minimum;

  public RecommendationRiskEvidence(
      JdbcClient jdbc,
      TradingCalendar calendar,
      MarketDataProvider dailyProvider,
      @Value("${auratrade.screener.min-traded-value:10000000}") BigDecimal minimum) {
    this.jdbc = jdbc;
    this.calendar = calendar;
    this.dailySource = dailyProvider.name();
    this.minimum = minimum;
  }

  Map<Long, Check> check(List<Long> instruments, AccountExecutionPolicy.Style style, Instant now) {
    if (instruments.isEmpty()) return Map.of();
    var local = now.atZone(MarketZones.IST);
    boolean intraday = style == AccountExecutionPolicy.Style.INTRADAY;
    LocalDate expected;
    List<LocalDate> sessions;
    try {
      LocalDate today = local.toLocalDate();
      if (calendar.isSpecialSession(today)) {
        return sameBlock(instruments, "SESSION_HOURS_UNAVAILABLE");
      }
      if (intraday && !calendar.isWithinSession(now)) {
        return sameBlock(instruments, "OUTSIDE_REGULAR_SESSION");
      }
      expected =
          calendar.isTradingDay(today)
                  && !local.toLocalTime().isBefore(TradingCalendar.SESSION_CLOSE)
              ? today
              : calendar.previousTradingDay(today);
      sessions = new ArrayList<>();
      sessions.add(expected);
      while (sessions.size() < LIQUIDITY_SESSIONS) {
        sessions.add(calendar.previousTradingDay(sessions.getLast()));
      }
    } catch (CalendarNotCoveredException unavailable) {
      return sameBlock(instruments, "TRADING_CALENDAR_UNAVAILABLE");
    }

    Map<Long, List<Daily>> daily = daily(instruments, sessions, now);
    Map<Long, List<Minute>> minutes = intraday ? minutes(instruments, now) : Map.of();
    var results = new HashMap<Long, Check>();
    for (long id : instruments) {
      var rows = daily.getOrDefault(id, List.of());
      var observed = rows.isEmpty() ? null : rows.getFirst().session();
      if (!expected.equals(observed)) {
        results.put(id, new Check("STALE_DAILY_DATA", expected, observed, null, minimum, null));
        continue;
      }
      if (rows.size() < LIQUIDITY_SESSIONS) {
        results.put(
            id, new Check("LIQUIDITY_HISTORY_INCOMPLETE", expected, observed, null, minimum, null));
        continue;
      }
      var average =
          rows.stream()
              .map(Daily::tradedValue)
              .reduce(BigDecimal.ZERO, BigDecimal::add)
              .divide(BigDecimal.valueOf(LIQUIDITY_SESSIONS));
      var bars = minutes.getOrDefault(id, List.of());
      String blocker =
          average.compareTo(minimum) < 0
              ? "BELOW_MINIMUM_TRADED_VALUE"
              : intraday ? minuteBlocker(bars, now) : null;
      Instant latestComplete =
          !bars.isEmpty() && bars.getFirst().complete()
              ? bars.getFirst().start().plusSeconds(60)
              : null;
      results.put(id, new Check(blocker, expected, observed, average, minimum, latestComplete));
    }
    return results;
  }

  private Map<Long, List<Daily>> daily(List<Long> ids, List<LocalDate> sessions, Instant now) {
    var result = new HashMap<Long, List<Daily>>();
    jdbc.sql(
            """
            select instrument_id, (ts at time zone 'Asia/Kolkata')::date as session, close * volume as traded
            from candle
            where bar_interval = 'DAY' and source = :source and instrument_id in (:ids)
              and ts between :from and :through and ingested_at <= :now
              and (ts at time zone 'Asia/Kolkata')::date in (:sessions)
            order by instrument_id, ts desc
            """)
        .param("source", dailySource)
        .param("ids", ids)
        .param("from", Timestamp.from(sessions.getLast().atStartOfDay(MarketZones.IST).toInstant()))
        .param(
            "through",
            Timestamp.from(sessions.getFirst().atStartOfDay(MarketZones.IST).toInstant()))
        .param("now", Timestamp.from(now))
        .param("sessions", sessions)
        .query(rs -> {
          result
              .computeIfAbsent(rs.getLong("instrument_id"), id -> new ArrayList<>())
              .add(new Daily(rs.getObject("session", LocalDate.class), rs.getBigDecimal("traded")));
        });
    return result;
  }

  private Map<Long, List<Minute>> minutes(List<Long> ids, Instant now) {
    var result = new HashMap<Long, List<Minute>>();
    Instant boundary = now.truncatedTo(ChronoUnit.MINUTES);
    Instant open =
        now.atZone(MarketZones.IST)
            .toLocalDate()
            .atTime(TradingCalendar.SESSION_OPEN)
            .atZone(MarketZones.IST)
            .toInstant();
    Instant from = boundary.minusSeconds(180);
    jdbc.sql(
            """
            select c.instrument_id, c.ts, coalesce(q.volume_complete, false) as complete
            from candle c left join candle_quality q
              on q.instrument_id = c.instrument_id and q.bar_interval = c.bar_interval
              and q.source = c.source and q.ts = c.ts and q.recorded_at <= :now
            where c.bar_interval = 'MINUTE_1' and c.source = 'UPSTOX_LIVE'
              and c.instrument_id in (:ids) and c.ts >= :from and c.ts < :boundary
              and c.ingested_at <= :now
            order by c.instrument_id, c.ts desc
            """)
        .param("ids", ids)
        .param("from", Timestamp.from(from.isAfter(open) ? from : open))
        .param("boundary", Timestamp.from(boundary))
        .param("now", Timestamp.from(now))
        .query(rs -> {
          result
              .computeIfAbsent(rs.getLong("instrument_id"), id -> new ArrayList<>())
              .add(new Minute(rs.getTimestamp("ts").toInstant(), rs.getBoolean("complete")));
        });
    return result;
  }

  // Require a second consecutive complete minute before reopening after a feed gap.
  static String minuteBlocker(List<Minute> newestFirst, Instant now) {
    if (newestFirst.isEmpty() || newestFirst.getFirst().start().plusSeconds(180).isBefore(now))
      return "STALE_INTRADAY_DATA";
    if (!newestFirst.getFirst().complete()) return "INCOMPLETE_INTRADAY_DATA";
    if (newestFirst.size() < 2
        || !newestFirst.get(1).complete()
        || !newestFirst.get(1).start().plusSeconds(60).equals(newestFirst.getFirst().start())) {
      return "AWAITING_STABLE_INTRADAY_DATA";
    }
    return null;
  }

  private Map<Long, Check> sameBlock(List<Long> ids, String reason) {
    var result = new HashMap<Long, Check>();
    for (long id : ids) result.put(id, new Check(reason, null, null, null, minimum, null));
    return result;
  }
}
