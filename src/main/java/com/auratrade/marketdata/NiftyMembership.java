package com.auratrade.marketdata;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Historical NIFTY 500 membership, month by month (OM-27 item 4). Pure: no I/O, no network.
 *
 * <p>Two different things are kept apart. A <b>structural</b> snapshot is a parsed constituent list
 * whose invariants hold; it says nothing about history. A <b>verified</b> snapshot is one whose
 * digest, publication date, size and effective interval match a manifest entry. Only verified
 * snapshots answer membership questions, and nothing here certifies a result.
 *
 * <p>Rules, all fail closed:
 *
 * <ul>
 *   <li>A snapshot holds exactly {@link #SIZE} members with valid, unique ISINs and unique symbols.
 *       A different size needs an evidence reference (a period-specific methodology), and is never
 *       accepted by default. The invariants hold for the direct constructor too.
 *   <li>The source digest is computed from the file bytes when the CSV is parsed. A manifest entry
 *       must match it; a mismatch is refused.
 *   <li>A month with no snapshot is MISSING, and a month with two is CONFLICT. Neither is filled
 *       from a neighbour or from today's constituents.
 *   <li>Membership on a date needs a verified snapshot of that month, published strictly before the
 *       date (end-of-day convention), and an evidenced effective interval that contains the date.
 *       Otherwise the answer is UNKNOWN. There is no carry-forward.
 *   <li>A transition between two verified snapshots never states a change date. Only adjacent
 *       months are flagged as adjacent; a non-adjacent pair says nothing about when a change
 *       happened.
 * </ul>
 */
public final class NiftyMembership {

  /** NIFTY 500 has exactly this many constituents. */
  public static final int SIZE = 500;

  private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

  private NiftyMembership() {}

  public enum Status {
    /** Digest, publication and effective interval matched a manifest entry. */
    VERIFIED,
    /**
     * Parsed and invariant-checked, but not matched to a manifest entry. Not membership evidence.
     */
    STRUCTURAL,
    MISSING,
    CONFLICT,
    UNKNOWN
  }

  public record Member(String symbol, String isin) {
    public Member {
      if (symbol == null || symbol.isBlank()) {
        throw new IllegalArgumentException("member symbol is required");
      }
      if (!Isin.isValid(isin)) {
        throw new IllegalArgumentException("member " + symbol + " has an invalid ISIN");
      }
    }
  }

  /** Thrown when a file or a symbol list cannot be verified as a snapshot. Nothing is stored. */
  public static final class RejectedSnapshotException extends RuntimeException {
    RejectedSnapshotException(String message) {
      super(message);
    }
  }

  /**
   * One month's constituent list. Only a manifest match sets {@code manifestRef}, {@code
   * effectiveFrom} and {@code effectiveTo}; a structural snapshot has all three null.
   *
   * @param expectedSize the size the source was checked against; {@link #SIZE} unless {@code
   *     sizeEvidenceRef} documents another size
   * @param effectiveTo null when the end of the evidenced interval is not known
   */
  public record Snapshot(
      YearMonth month,
      LocalDate publishedOn,
      String sourceSha256,
      int expectedSize,
      String sizeEvidenceRef,
      List<Member> members,
      String manifestRef,
      LocalDate effectiveFrom,
      LocalDate effectiveTo) {

    public Snapshot {
      if (month == null || publishedOn == null) {
        throw new IllegalArgumentException("month and publishedOn are required");
      }
      if (sourceSha256 == null || !SHA256.matcher(sourceSha256).matches()) {
        throw new IllegalArgumentException("sourceSha256 must be 64 lowercase hex characters");
      }
      if (expectedSize != SIZE && isBlank(sizeEvidenceRef)) {
        throw new IllegalArgumentException(
            "a size other than " + SIZE + " needs a documented size evidence reference");
      }
      if (members == null || members.size() != expectedSize) {
        throw new IllegalArgumentException(
            "snapshot must hold exactly " + expectedSize + " members");
      }
      requireDistinct(members);
      members = List.copyOf(members);
      if (manifestRef == null) {
        if (effectiveFrom != null || effectiveTo != null) {
          throw new IllegalArgumentException("a structural snapshot has no effective interval");
        }
      } else {
        if (isBlank(manifestRef) || effectiveFrom == null) {
          throw new IllegalArgumentException("a verified snapshot needs a manifest and a start");
        }
        if (!YearMonth.from(effectiveFrom).equals(month)) {
          throw new IllegalArgumentException("effectiveFrom must fall inside the snapshot month");
        }
        if (effectiveTo != null && effectiveTo.isBefore(effectiveFrom)) {
          throw new IllegalArgumentException("effectiveTo is before effectiveFrom");
        }
      }
    }

    /** True only after a manifest entry matched this snapshot. */
    public boolean verified() {
      return manifestRef != null;
    }
  }

  /** One manifest entry: what a month's source must be, and where it is documented. */
  public record ManifestEntry(
      YearMonth month,
      String sourceSha256,
      LocalDate publishedOn,
      int expectedSize,
      String sizeEvidenceRef,
      LocalDate effectiveFrom,
      LocalDate effectiveTo,
      String manifestRef) {}

  public record MonthCoverage(YearMonth month, Status status, int snapshots) {}

  public record Change(String isin, String fromSymbol, String toSymbol) {}

  /**
   * Changes between two verified snapshots. {@code adjacent} is true only for consecutive months;
   * no change date is ever stated, because intra-month changes are not evidenced.
   */
  public record Transition(
      YearMonth from,
      YearMonth to,
      boolean adjacent,
      List<Member> added,
      List<Member> removed,
      List<Change> renamed) {}

  /** Membership on a date: members only when VERIFIED; otherwise the reason it is not known. */
  public record Membership(LocalDate asOf, Status status, List<Member> members, String reason) {}

  /** Symbol-only identity evidence from one contemporaneous source (exchange or bhavcopy). */
  public record IdentityEvidence(
      String symbol,
      String series,
      String isin,
      LocalDate validFrom,
      LocalDate validTo,
      String sourceSha256) {
    public IdentityEvidence {
      if (isBlank(symbol) || isBlank(series)) {
        throw new IllegalArgumentException("identity evidence needs a symbol and a series");
      }
      if (!Isin.isValid(isin)) {
        throw new IllegalArgumentException("identity evidence has an invalid ISIN");
      }
      if (validFrom == null || validTo == null || validTo.isBefore(validFrom)) {
        throw new IllegalArgumentException("identity evidence needs a valid interval");
      }
      if (sourceSha256 == null || !SHA256.matcher(sourceSha256).matches()) {
        throw new IllegalArgumentException("identity evidence needs a source digest");
      }
    }
  }

  public enum IdentityStatus {
    RESOLVED,
    AMBIGUOUS,
    UNMAPPED
  }

  /** The identity of one symbol in one month. Only RESOLVED ones may become members. */
  public record Identity(String symbol, IdentityStatus status, String isin, String reason) {}

  /** A symbol list resolved to members, with every other symbol quarantined. */
  public record SymbolResolution(List<Member> resolved, List<Identity> quarantined) {}

  /**
   * Parses a constituent CSV and computes its digest from the bytes. The header must contain the
   * columns {@code Symbol}, {@code Series} and {@code ISIN Code}; every data row must have the same
   * number of fields as the header. Nothing is repaired; any fault rejects the file.
   */
  public static Snapshot parseCsv(
      YearMonth month,
      LocalDate publishedOn,
      int expectedSize,
      String sizeEvidenceRef,
      String csv) {
    if (csv == null) {
      throw new RejectedSnapshotException("file is empty");
    }
    String sha = sha256Hex(csv.getBytes(StandardCharsets.UTF_8));
    List<String> rows = new ArrayList<>();
    for (String line : csv.split("\\R")) {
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
    if (dataRows != expectedSize) {
      throw new RejectedSnapshotException(
          "expected " + expectedSize + " constituents, found " + dataRows);
    }
    List<Member> members = new ArrayList<>(expectedSize);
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
    return new Snapshot(
        month, publishedOn, sha, expectedSize, sizeEvidenceRef, members, null, null, null);
  }

  /**
   * Resolves a symbol-only list (for example the symbols printed in a historical PDF) to ISINs,
   * using contemporaneous identity evidence for the month. A symbol with no evidence is UNMAPPED,
   * one with two ISINs is AMBIGUOUS, and two symbols on one ISIN quarantine both. Quarantined
   * symbols never become members.
   */
  public static SymbolResolution resolveSymbols(
      YearMonth month, List<String> symbols, List<IdentityEvidence> evidence) {
    Map<String, Set<String>> isinsBySymbol = new HashMap<>();
    for (IdentityEvidence e : evidence) {
      boolean covers =
          e.validFrom().isBefore(month.atEndOfMonth().plusDays(1))
              && !e.validTo().isBefore(month.atDay(1));
      if (covers && "EQ".equals(e.series())) {
        isinsBySymbol.computeIfAbsent(e.symbol(), k -> new HashSet<>()).add(e.isin());
      }
    }
    Map<String, Integer> symbolsByIsin = new HashMap<>();
    List<Identity> identities = new ArrayList<>();
    for (String symbol : symbols) {
      Set<String> isins = isinsBySymbol.getOrDefault(symbol, Set.of());
      if (isins.isEmpty()) {
        identities.add(new Identity(symbol, IdentityStatus.UNMAPPED, null, "no identity evidence"));
      } else if (isins.size() > 1) {
        identities.add(
            new Identity(
                symbol, IdentityStatus.AMBIGUOUS, null, isins.size() + " ISINs for symbol"));
      } else {
        String isin = isins.iterator().next();
        symbolsByIsin.merge(isin, 1, Integer::sum);
        identities.add(new Identity(symbol, IdentityStatus.RESOLVED, isin, ""));
      }
    }
    List<Member> resolved = new ArrayList<>();
    List<Identity> quarantined = new ArrayList<>();
    for (Identity id : identities) {
      if (id.status() != IdentityStatus.RESOLVED) {
        quarantined.add(id);
      } else if (symbolsByIsin.get(id.isin()) > 1) {
        quarantined.add(
            new Identity(
                id.symbol(), IdentityStatus.AMBIGUOUS, id.isin(), "two symbols map to one ISIN"));
      } else {
        resolved.add(new Member(id.symbol(), id.isin()));
      }
    }
    return new SymbolResolution(List.copyOf(resolved), List.copyOf(quarantined));
  }

  /**
   * Builds a structural snapshot from a symbol-only source. Any quarantined symbol rejects the
   * whole month: a partial list would be a silent gap. {@code sourceSha256} is the caller's digest
   * of the source document; it is trusted only after a manifest entry matches it.
   */
  public static Snapshot fromSymbols(
      YearMonth month,
      LocalDate publishedOn,
      int expectedSize,
      String sizeEvidenceRef,
      String sourceSha256,
      List<String> symbols,
      List<IdentityEvidence> evidence) {
    SymbolResolution resolution = resolveSymbols(month, symbols, evidence);
    if (!resolution.quarantined().isEmpty()) {
      throw new RejectedSnapshotException(
          resolution.quarantined().size()
              + " symbols quarantined (first: "
              + resolution.quarantined().get(0).symbol()
              + ", "
              + resolution.quarantined().get(0).reason()
              + ")");
    }
    return new Snapshot(
        month,
        publishedOn,
        sourceSha256,
        expectedSize,
        sizeEvidenceRef,
        resolution.resolved(),
        null,
        null,
        null);
  }

  /**
   * Matches a structural snapshot to its manifest entry. Every field must agree: month, digest,
   * publication date, size and size evidence. The effective interval is taken from the manifest. A
   * mismatch is refused, not downgraded.
   */
  public static Snapshot verify(Snapshot snapshot, ManifestEntry entry) {
    if (snapshot.verified()) {
      throw new IllegalArgumentException("snapshot is already verified");
    }
    if (!snapshot.month().equals(entry.month())) {
      throw new RejectedSnapshotException("manifest mismatch: month");
    }
    if (!snapshot.sourceSha256().equals(entry.sourceSha256())) {
      throw new RejectedSnapshotException("manifest mismatch: sourceSha256");
    }
    if (!snapshot.publishedOn().equals(entry.publishedOn())) {
      throw new RejectedSnapshotException("manifest mismatch: publishedOn");
    }
    if (snapshot.expectedSize() != entry.expectedSize()
        || !java.util.Objects.equals(snapshot.sizeEvidenceRef(), entry.sizeEvidenceRef())) {
      throw new RejectedSnapshotException("manifest mismatch: size or size evidence");
    }
    return new Snapshot(
        snapshot.month(),
        snapshot.publishedOn(),
        snapshot.sourceSha256(),
        snapshot.expectedSize(),
        snapshot.sizeEvidenceRef(),
        snapshot.members(),
        entry.manifestRef(),
        entry.effectiveFrom(),
        entry.effectiveTo());
  }

  /** One row per month in the range, oldest first. Gaps are MISSING, never inferred. */
  public static List<MonthCoverage> coverage(
      YearMonth from, YearMonth toInclusive, List<Snapshot> snapshots) {
    if (from.isAfter(toInclusive)) {
      throw new IllegalArgumentException("range must be ordered");
    }
    Map<YearMonth, List<Snapshot>> byMonth = new LinkedHashMap<>();
    for (Snapshot s : snapshots) {
      byMonth.computeIfAbsent(s.month(), k -> new ArrayList<>()).add(s);
    }
    List<MonthCoverage> out = new ArrayList<>();
    for (YearMonth m = from; !m.isAfter(toInclusive); m = m.plusMonths(1)) {
      List<Snapshot> here = byMonth.getOrDefault(m, List.of());
      Status status;
      if (here.isEmpty()) {
        status = Status.MISSING;
      } else if (here.size() > 1) {
        status = Status.CONFLICT;
      } else {
        status = here.get(0).verified() ? Status.VERIFIED : Status.STRUCTURAL;
      }
      out.add(new MonthCoverage(m, status, here.size()));
    }
    return List.copyOf(out);
  }

  /**
   * Membership on {@code asOf}. VERIFIED only when the month has exactly one snapshot, it is
   * verified, it was published strictly before {@code asOf}, and {@code asOf} lies in its evidenced
   * effective interval. Everything else is UNKNOWN or CONFLICT, with the reason.
   */
  public static Membership membershipAsOf(LocalDate asOf, List<Snapshot> snapshots) {
    YearMonth month = YearMonth.from(asOf);
    List<Snapshot> here = snapshots.stream().filter(s -> s.month().equals(month)).toList();
    if (here.isEmpty()) {
      return unknown(asOf, "no snapshot for " + month);
    }
    if (here.size() > 1) {
      return new Membership(
          asOf, Status.CONFLICT, List.of(), here.size() + " snapshots for " + month);
    }
    Snapshot s = here.get(0);
    if (!s.verified()) {
      return unknown(asOf, "snapshot for " + month + " is structural only (no manifest match)");
    }
    if (!s.publishedOn().isBefore(asOf)) {
      return unknown(asOf, "snapshot for " + month + " not published before " + asOf);
    }
    if (asOf.isBefore(s.effectiveFrom())) {
      return unknown(asOf, "before the evidenced effective start " + s.effectiveFrom());
    }
    if (s.effectiveTo() == null || asOf.isAfter(s.effectiveTo())) {
      return unknown(asOf, "outside the evidenced effective interval for " + month);
    }
    return new Membership(asOf, Status.VERIFIED, s.members(), "");
  }

  private static Membership unknown(LocalDate asOf, String reason) {
    return new Membership(asOf, Status.UNKNOWN, List.of(), reason);
  }

  /**
   * Additions, removals and symbol changes for the same ISIN between two verified snapshots. Both
   * must be verified and in time order. {@code adjacent} says whether the months are consecutive;
   * the change date is never stated.
   */
  public static Transition transition(Snapshot from, Snapshot to) {
    if (!from.verified() || !to.verified()) {
      throw new IllegalArgumentException("a transition needs two verified snapshots");
    }
    if (!to.month().isAfter(from.month())) {
      throw new IllegalArgumentException("snapshots must be in time order");
    }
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
        from.month(),
        to.month(),
        to.month().equals(from.month().plusMonths(1)),
        List.copyOf(added),
        List.copyOf(removed),
        List.copyOf(renamed));
  }

  private static void requireDistinct(List<Member> members) {
    Set<String> isins = new HashSet<>();
    Set<String> symbols = new HashSet<>();
    for (Member m : members) {
      if (m == null) {
        throw new IllegalArgumentException("a snapshot member is missing");
      }
      if (!isins.add(m.isin())) {
        throw new IllegalArgumentException("duplicate ISIN " + m.isin());
      }
      if (!symbols.add(m.symbol())) {
        throw new IllegalArgumentException("duplicate symbol " + m.symbol());
      }
    }
  }

  private static int indexOf(String[] header, String name) {
    for (int i = 0; i < header.length; i++) {
      if (header[i].trim().equals(name)) {
        return i;
      }
    }
    return -1;
  }

  private static Map<String, Member> byIsin(List<Member> members) {
    Map<String, Member> map = new LinkedHashMap<>();
    for (Member m : members) {
      map.put(m.isin(), m);
    }
    return map;
  }

  private static boolean isBlank(String s) {
    return s == null || s.isBlank();
  }

  private static String sha256Hex(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
