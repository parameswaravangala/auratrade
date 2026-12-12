package com.auratrade.marketdata;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Effective-dated identity ledger (OM-27, 10635). Pure, offline, no I/O.
 *
 * <p>Each interval ties one security ID to an exchange symbol and series, and to an ISIN, over a
 * half-open validity window {@code [validFrom, validTo)}. A window with no end is open. Each
 * interval also records when it became known ({@code knownAt}), so a query made as of an earlier
 * time never sees a later correction.
 *
 * <p>Resolution fails closed. It returns UNRESOLVED when nothing matches, and AMBIGUOUS when two
 * different securities match. It never joins by name or by current symbol alone, never infers a
 * listing or delisting date, and never merges two security IDs implicitly. Overlapping windows for
 * the same symbol and series, under different security IDs, are rejected when the ledger is built.
 */
public final class IdentityLedger {

  /** One validity window for one security under one symbol, series and ISIN. */
  public record Interval(
      String securityId,
      String isin,
      String symbol,
      String series,
      LocalDate validFrom,
      LocalDate validTo,
      Instant knownAt) {

    public Interval {
      Objects.requireNonNull(securityId, "securityId");
      Objects.requireNonNull(isin, "isin");
      Objects.requireNonNull(symbol, "symbol");
      Objects.requireNonNull(series, "series");
      Objects.requireNonNull(validFrom, "validFrom");
      Objects.requireNonNull(knownAt, "knownAt");
      if (securityId.isBlank() || isin.isBlank() || symbol.isBlank() || series.isBlank()) {
        throw new IllegalArgumentException("identity fields must not be blank");
      }
      if (validTo != null && !validTo.isAfter(validFrom)) {
        throw new IllegalArgumentException("validTo must be after validFrom for " + securityId);
      }
    }

    boolean covers(LocalDate date) {
      return !date.isBefore(validFrom) && (validTo == null || date.isBefore(validTo));
    }

    boolean known(Instant asOf) {
      return !knownAt.isAfter(asOf);
    }
  }

  /** Outcome of a lookup. Only RESOLVED carries a security ID. */
  public sealed interface Resolution permits Resolved, Unresolved, Ambiguous {}

  public record Resolved(String securityId) implements Resolution {}

  public record Unresolved(String reason) implements Resolution {}

  public record Ambiguous(Set<String> securityIds) implements Resolution {}

  private final List<Interval> intervals;

  private IdentityLedger(List<Interval> intervals) {
    this.intervals = List.copyOf(intervals);
  }

  /** Builds a ledger and rejects overlapping windows that would give two security IDs. */
  public static IdentityLedger of(List<Interval> input) {
    List<Interval> sorted = new ArrayList<>(input);
    for (int i = 0; i < sorted.size(); i++) {
      for (int j = i + 1; j < sorted.size(); j++) {
        Interval a = sorted.get(i);
        Interval b = sorted.get(j);
        if (!a.symbol().equals(b.symbol()) || !a.series().equals(b.series())) continue;
        if (a.securityId().equals(b.securityId())) {
          if (!a.isin().equals(b.isin()) && windowsOverlap(a, b)) {
            throw new IllegalArgumentException("conflicting ISINs for " + a.securityId());
          }
          continue;
        }
        if (windowsOverlap(a, b)) {
          throw new IllegalArgumentException(
              "overlapping windows for "
                  + a.symbol()
                  + "/"
                  + a.series()
                  + " under "
                  + a.securityId()
                  + " and "
                  + b.securityId());
        }
      }
    }
    return new IdentityLedger(sorted);
  }

  /** Resolves a symbol and series on a trading date, using only intervals known by {@code asOf}. */
  public Resolution resolveBySymbol(String symbol, String series, LocalDate date, Instant asOf) {
    if (intervals.isEmpty()) return new Unresolved("no identity baseline loaded");
    Set<String> ids = new TreeSet<>();
    for (Interval iv : intervals) {
      if (iv.symbol().equals(symbol)
          && iv.series().equals(series)
          && iv.covers(date)
          && iv.known(asOf)) {
        ids.add(iv.securityId());
      }
    }
    return toResolution(ids, symbol + "/" + series + " on " + date);
  }

  /** Resolves an ISIN on a trading date, using only intervals known by {@code asOf}. */
  public Resolution resolveByIsin(String isin, LocalDate date, Instant asOf) {
    if (intervals.isEmpty()) return new Unresolved("no identity baseline loaded");
    Set<String> ids = new TreeSet<>();
    for (Interval iv : intervals) {
      if (iv.isin().equals(isin) && iv.covers(date) && iv.known(asOf)) {
        ids.add(iv.securityId());
      }
    }
    return toResolution(ids, "ISIN " + isin + " on " + date);
  }

  private static Resolution toResolution(Set<String> ids, String what) {
    if (ids.isEmpty()) return new Unresolved("no interval for " + what);
    if (ids.size() > 1) return new Ambiguous(Set.copyOf(ids));
    return new Resolved(ids.iterator().next());
  }

  private static boolean windowsOverlap(Interval a, Interval b) {
    boolean aStartsBeforeBEnds = b.validTo() == null || a.validFrom().isBefore(b.validTo());
    boolean bStartsBeforeAEnds = a.validTo() == null || b.validFrom().isBefore(a.validTo());
    return aStartsBeforeBEnds && bStartsBeforeAEnds;
  }
}
