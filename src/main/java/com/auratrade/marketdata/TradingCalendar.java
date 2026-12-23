package com.auratrade.marketdata;

import com.auratrade.platform.time.MarketZones;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * NSE equity trading days. Weekends and listed holidays are closed; special sessions (for example a
 * Saturday session) are open. A year with no COVERS entry is unknown, and every query for it throws
 * CalendarNotCoveredException rather than guessing.
 *
 * <p>File format, one row per line, # starts a comment: COVERS,2026 / HOLIDAY,2026-01-26,reason /
 * SPECIAL,2026-03-14,reason
 */
public final class TradingCalendar {

  public static final LocalTime SESSION_OPEN = LocalTime.of(9, 15);
  public static final LocalTime SESSION_CLOSE = LocalTime.of(15, 30);

  /** Published hours of a special session, IST; the close itself is outside the session. */
  public record SessionHours(LocalTime opens, LocalTime closes) {
    @Override
    public String toString() {
      return opens + "-" + closes;
    }
  }

  private record Days(
      Set<LocalDate> holidays,
      Set<LocalDate> specialSessions,
      Set<Integer> coveredYears,
      java.util.Map<LocalDate, String> names,
      java.util.Map<LocalDate, SessionHours> hours) {}

  // Replaced as a whole when the owner imports a circular (ADR 0090), so every holder of this
  // object sees the new year at once and never half of it.
  private volatile Days days;

  /** A holiday or special session with the description from the calendar file. */
  public record NamedDay(LocalDate date, String name) {}

  public TradingCalendar(
      Set<LocalDate> holidays, Set<LocalDate> specialSessions, Set<Integer> coveredYears) {
    this(holidays, specialSessions, coveredYears, java.util.Map.of());
  }

  /**
   * @param names descriptions of holidays and special sessions, by date (may be partial)
   */
  public TradingCalendar(
      Set<LocalDate> holidays,
      Set<LocalDate> specialSessions,
      Set<Integer> coveredYears,
      java.util.Map<LocalDate, String> names) {
    this(
        new Days(
            Set.copyOf(holidays),
            Set.copyOf(specialSessions),
            Set.copyOf(coveredYears),
            java.util.Map.copyOf(names),
            java.util.Map.of()));
  }

  private TradingCalendar(Days days) {
    this.days = days;
  }

  /** A copy in which {@code year} has exactly these days. An hours value may be null (unknown). */
  TradingCalendar withYear(
      int year,
      Set<LocalDate> newHolidays,
      java.util.Map<LocalDate, SessionHours> newSpecials,
      java.util.Map<LocalDate, String> newNames) {
    Days d = days;
    Set<LocalDate> h = new HashSet<>(d.holidays());
    Set<LocalDate> s = new HashSet<>(d.specialSessions());
    Set<Integer> y = new HashSet<>(d.coveredYears());
    var n = new java.util.HashMap<>(d.names());
    var t = new java.util.HashMap<>(d.hours());
    h.removeIf(x -> x.getYear() == year);
    s.removeIf(x -> x.getYear() == year);
    n.keySet().removeIf(x -> x.getYear() == year);
    t.keySet().removeIf(x -> x.getYear() == year);
    h.addAll(newHolidays);
    s.addAll(newSpecials.keySet());
    y.add(year);
    n.putAll(newNames);
    newSpecials.forEach((day, hours) -> {
      if (hours != null) {
        t.put(day, hours);
      }
    });
    return new TradingCalendar(
        new Days(
            Set.copyOf(h),
            Set.copyOf(s),
            Set.copyOf(y),
            java.util.Map.copyOf(n),
            java.util.Map.copyOf(t)));
  }

  /** Takes over the days of {@code other}. */
  void become(TradingCalendar other) {
    this.days = other.days;
  }

  /** The published hours of a special session, if known. */
  public java.util.Optional<SessionHours> specialHours(LocalDate date) {
    return java.util.Optional.ofNullable(days.hours().get(date));
  }

  /** Covered years, ascending. */
  public List<Integer> coveredYears() {
    return days.coveredYears().stream().sorted().toList();
  }

  /** Weekday closures in a covered year, by date. */
  public List<NamedDay> holidaysIn(int year) {
    return named(days.holidays(), year);
  }

  /** Sessions on days that would otherwise be closed, or extra sessions, in a covered year. */
  public List<NamedDay> specialSessionsIn(int year) {
    return named(days.specialSessions(), year);
  }

  private List<NamedDay> named(Set<LocalDate> which, int year) {
    if (!covers(year)) {
      throw new CalendarNotCoveredException(year);
    }
    return which.stream()
        .filter(d -> d.getYear() == year)
        .sorted()
        .map(d -> new NamedDay(d, days.names().getOrDefault(d, "")))
        .toList();
  }

  public boolean covers(int year) {
    return days.coveredYears().contains(year);
  }

  public boolean isTradingDay(LocalDate date) {
    requireCovered(date);
    if (days.specialSessions().contains(date)) {
      return true;
    }
    DayOfWeek day = date.getDayOfWeek();
    if (day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) {
      return false;
    }
    return !days.holidays().contains(date);
  }

  public boolean isSpecialSession(LocalDate date) {
    requireCovered(date);
    return days.specialSessions().contains(date);
  }

  public LocalDate nextTradingDay(LocalDate date) {
    LocalDate d = date.plusDays(1);
    while (!isTradingDay(d)) {
      d = d.plusDays(1);
    }
    return d;
  }

  public LocalDate previousTradingDay(LocalDate date) {
    LocalDate d = date.minusDays(1);
    while (!isTradingDay(d)) {
      d = d.minusDays(1);
    }
    return d;
  }

  /** Trading days from..toInclusive, in order. Empty if from is after to. */
  public List<LocalDate> tradingDaysBetween(LocalDate from, LocalDate toInclusive) {
    List<LocalDate> out = new ArrayList<>();
    for (LocalDate d = from; !d.isAfter(toInclusive); d = d.plusDays(1)) {
      if (isTradingDay(d)) {
        out.add(d);
      }
    }
    return out;
  }

  /**
   * True if the instant falls on a trading day within 09:15 to 15:30 IST. On a special session its
   * published hours count; while they are not known, any time on that day is accepted.
   */
  public boolean isWithinSession(Instant ts) {
    ZonedDateTime z = ts.atZone(MarketZones.IST);
    LocalDate date = z.toLocalDate();
    if (!isTradingDay(date)) {
      return false;
    }
    LocalTime t = z.toLocalTime();
    if (days.specialSessions().contains(date)) {
      SessionHours h = days.hours().get(date);
      return h == null || !t.isBefore(h.opens()) && t.isBefore(h.closes());
    }
    return !t.isBefore(SESSION_OPEN) && t.isBefore(SESSION_CLOSE);
  }

  private void requireCovered(LocalDate date) {
    if (!days.coveredYears().contains(date.getYear())) {
      throw new CalendarNotCoveredException(date.getYear());
    }
  }

  public static TradingCalendar fromCsv(Reader reader) throws IOException {
    Set<LocalDate> holidays = new HashSet<>();
    Set<LocalDate> specials = new HashSet<>();
    Set<Integer> covered = new HashSet<>();
    java.util.Map<LocalDate, String> names = new java.util.HashMap<>();

    BufferedReader in = new BufferedReader(reader);
    String line;
    int lineNo = 0;
    while ((line = in.readLine()) != null) {
      lineNo++;
      String trimmed = line.trim();
      if (trimmed.isEmpty() || trimmed.startsWith("#")) {
        continue;
      }
      try {
        String[] parts = trimmed.split(",", 3);
        String type = parts[0].trim().toUpperCase();
        if (parts.length < 2) {
          throw new IllegalArgumentException("expected TYPE,VALUE[,description]");
        }
        String value = parts[1].trim();
        if (parts.length == 3 && (type.equals("HOLIDAY") || type.equals("SPECIAL"))) {
          names.put(LocalDate.parse(value), parts[2].trim());
        }
        switch (type) {
          case "COVERS" -> covered.add(Integer.parseInt(value));
          case "HOLIDAY" -> holidays.add(LocalDate.parse(value));
          case "SPECIAL" -> specials.add(LocalDate.parse(value));
          default -> throw new IllegalArgumentException("unknown row type '" + type + "'");
        }
      } catch (RuntimeException e) {
        throw new IllegalArgumentException("calendar line " + lineNo + ": " + e.getMessage(), e);
      }
    }

    for (LocalDate d : concat(holidays, specials)) {
      if (!covered.contains(d.getYear())) {
        throw new IllegalArgumentException(
            "calendar has an entry on "
                + d
                + " but no COVERS,"
                + d.getYear()
                + " row; a partly filled year is not allowed");
      }
    }
    return new TradingCalendar(holidays, specials, covered, names);
  }

  private static List<LocalDate> concat(Set<LocalDate> a, Set<LocalDate> b) {
    List<LocalDate> all = new ArrayList<>(a);
    all.addAll(b);
    return all;
  }
}
