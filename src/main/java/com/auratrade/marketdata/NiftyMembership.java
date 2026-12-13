package com.auratrade.marketdata;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Historical NIFTY 500 membership, verified month by month (OM-27 item 4). Pure: no I/O.
 *
 * <p>Rules, all fail closed:
 *
 * <ul>
 *   <li>A snapshot is one month's constituent file. It must have the exact header, exactly {@link
 *       #SIZE} EQ rows, valid and unique ISINs, and unique symbols. Anything else is rejected with
 *       a reason; nothing is repaired.
 *   <li>A month with no snapshot is MISSING. It is never filled from a neighbouring month or from
 *       today's constituents. A month with two snapshots is a CONFLICT.
 *   <li>Membership on a date uses only that month's snapshot, and only once it was published on or
 *       before that date. No carry-forward. Otherwise the answer is UNKNOWN.
 * </ul>
 */
public final class NiftyMembership {

  /** NIFTY 500 has exactly this many constituents. */
  public static final int SIZE = 500;

  private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

  private NiftyMembership() {}

  public enum Status {
    VERIFIED,
    MISSING,
    CONFLICT,
    UNKNOWN
  }

  public record Member(String symbol, String isin) {}

  /**
   * One month's verified constituent list. {@code effectiveOn} is inside {@code month}; {@code
   * publishedOn} is the date it became knowable, which is what point-in-time lookups use.
   */
  public record Snapshot(
      YearMonth month,
      LocalDate effectiveOn,
      LocalDate publishedOn,
      String sourceSha256,
      List<Member> members) {

    public Snapshot {
      if (month == null || effectiveOn == null || publishedOn == null) {
        throw new IllegalArgumentException("month, effectiveOn and publishedOn are required");
      }
      if (!YearMonth.from(effectiveOn).equals(month)) {
        throw new IllegalArgumentException("effectiveOn must fall inside the snapshot month");
      }
      if (sourceSha256 == null || !SHA256.matcher(sourceSha256).matches()) {
        throw new IllegalArgumentException("sourceSha256 must be 64 lowercase hex characters");
      }
      members = List.copyOf(members);
    }
  }

  public record MonthCoverage(YearMonth month, Status status, int snapshots) {}

  public record Change(String isin, String fromSymbol, String toSymbol) {}

  public record Transition(
      YearMonth from,
      YearMonth to,
      List<Member> added,
      List<Member> removed,
      List<Change> renamed) {}

  /** Membership on a date: members only when VERIFIED; otherwise the reason it is not known. */
  public record Membership(LocalDate asOf, Status status, List<Member> members, String reason) {}

  /** Thrown when a file cannot be verified as a snapshot. The file is not stored. */
  public static final class RejectedSnapshotException extends RuntimeException {
    RejectedSnapshotException(String message) {
      super(message);
    }
  }

  /**
   * Parses a constituent CSV. The header must contain the columns {@code Symbol}, {@code Series}
   * and {@code ISIN Code} (any order, other columns allowed). Every data row must have the same
   * number of fields as the header; a quoted comma therefore rejects the file, which is the safe
   * outcome.
   */
  public static Snapshot parseCsv(
      YearMonth month,
      LocalDate effectiveOn,
      LocalDate publishedOn,
      String sourceSha256,
      String csv) {
    String[] lines = csv.split("\\R");
    List<String> rows = new ArrayList<>();
    for (String line : lines) {
      if (!line.isBlank()) {
        rows.add(line);
      }
    }
    if (rows.isEmpty()) {
      throw new RejectedSnapshotException("file is empty");
    }
    String[] header = rows.get(0).split(",", -1);
    int symbolCol = indexOf(header, "Symbol");
    int seriesCol = indexOf(header, "Series");
    int isinCol = indexOf(header, "ISIN Code");
    if (symbolCol < 0 || seriesCol < 0 || isinCol < 0) {
      throw new RejectedSnapshotException("header must contain Symbol, Series and ISIN Code");
    }
    int dataRows = rows.size() - 1;
    if (dataRows != SIZE) {
      throw new RejectedSnapshotException("expected " + SIZE + " constituents, found " + dataRows);
    }
    List<Member> members = new ArrayList<>(SIZE);
    Set<String> isins = new HashSet<>();
    Set<String> symbols = new HashSet<>();
    for (int r = 1; r < rows.size(); r++) {
      String[] f = rows.get(r).split(",", -1);
      if (f.length != header.length) {
        throw new RejectedSnapshotException("row " + r + " has " + f.length + " fields");
      }
      String symbol = f[symbolCol].trim();
      String series = f[seriesCol].trim();
      String isin = f[isinCol].trim();
      if (symbol.isEmpty()) {
        throw new RejectedSnapshotException("row " + r + " has no symbol");
      }
      if (!"EQ".equals(series)) {
        throw new RejectedSnapshotException("row " + r + " series is not EQ");
      }
      if (!Isin.isValid(isin)) {
        throw new RejectedSnapshotException("row " + r + " has an invalid ISIN");
      }
      if (!isins.add(isin)) {
        throw new RejectedSnapshotException("duplicate ISIN " + isin);
      }
      if (!symbols.add(symbol)) {
        throw new RejectedSnapshotException("duplicate symbol " + symbol);
      }
      members.add(new Member(symbol, isin));
    }
    return new Snapshot(month, effectiveOn, publishedOn, sourceSha256, members);
  }

  private static int indexOf(String[] header, String name) {
    for (int i = 0; i < header.length; i++) {
      if (header[i].trim().equals(name)) {
        return i;
      }
    }
    return -1;
  }

  /** One row per month in the range, oldest first. Gaps are MISSING, never inferred. */
  public static List<MonthCoverage> coverage(
      YearMonth from, YearMonth toInclusive, List<Snapshot> snapshots) {
    if (from.isAfter(toInclusive)) {
      throw new IllegalArgumentException("range must be ordered");
    }
    Map<YearMonth, Integer> counts = new LinkedHashMap<>();
    for (Snapshot s : snapshots) {
      counts.merge(s.month(), 1, Integer::sum);
    }
    List<MonthCoverage> out = new ArrayList<>();
    for (YearMonth m = from; !m.isAfter(toInclusive); m = m.plusMonths(1)) {
      int n = counts.getOrDefault(m, 0);
      Status status = n == 0 ? Status.MISSING : n == 1 ? Status.VERIFIED : Status.CONFLICT;
      out.add(new MonthCoverage(m, status, n));
    }
    return List.copyOf(out);
  }

  /** Membership on {@code asOf}: only from the snapshot of that month, published by that date. */
  public static Membership membershipAsOf(LocalDate asOf, List<Snapshot> snapshots) {
    YearMonth month = YearMonth.from(asOf);
    List<Snapshot> candidates =
        snapshots.stream()
            .filter(s -> s.month().equals(month))
            .filter(s -> !s.publishedOn().isAfter(asOf) && !s.effectiveOn().isAfter(asOf))
            .toList();
    if (candidates.isEmpty()) {
      return new Membership(
          asOf, Status.UNKNOWN, List.of(), "no snapshot for " + month + " published by " + asOf);
    }
    if (candidates.size() > 1) {
      return new Membership(
          asOf, Status.CONFLICT, List.of(), candidates.size() + " snapshots for " + month);
    }
    return new Membership(asOf, Status.VERIFIED, candidates.get(0).members(), "");
  }

  /** Additions, removals and symbol changes for the same ISIN between two snapshots. */
  public static Transition transition(Snapshot from, Snapshot to) {
    Map<String, Member> before = byIsin(from.members());
    Map<String, Member> after = byIsin(to.members());
    List<Member> added = new ArrayList<>();
    List<Member> removed = new ArrayList<>();
    List<Change> renamed = new ArrayList<>();
    for (Member m : to.members()) {
      if (!before.containsKey(m.isin())) {
        added.add(m);
      } else if (!before.get(m.isin()).symbol().equals(m.symbol())) {
        renamed.add(new Change(m.isin(), before.get(m.isin()).symbol(), m.symbol()));
      }
    }
    for (Member m : from.members()) {
      if (!after.containsKey(m.isin())) {
        removed.add(m);
      }
    }
    return new Transition(
        from.month(), to.month(), List.copyOf(added), List.copyOf(removed), List.copyOf(renamed));
  }

  private static Map<String, Member> byIsin(List<Member> members) {
    Map<String, Member> map = new LinkedHashMap<>();
    for (Member m : members) {
      map.put(m.isin(), m);
    }
    return map;
  }
}
