package com.auratrade.marketdata;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Historical NIFTY 500 membership, month by month (OM-27 item 4). Pure: no I/O, no network.
 *
 * <p>A {@link Structural} snapshot is a parsed constituent list whose invariants hold. It is not
 * membership evidence. A {@link Verified} snapshot exists only as the output of {@link #verify},
 * which matches it against a manifest entry: source digest over the raw bytes, canonical member
 * digest, identity digest for symbol-only sources, as-of, publication, size and effective interval.
 * The constructor of {@link Verified} is private, so nothing else can create one.
 *
 * <p>The manifest is trusted input at this stage. Its authenticity is a later gate, and nothing
 * here certifies historical truth.
 *
 * <p>Rules, all fail closed:
 *
 * <ul>
 *   <li>A list holds exactly {@link #SIZE} members. {@link #ALTERNATE_SIZE} is allowed only with a
 *       reviewed size exception in that month's manifest entry; no other size is ever accepted.
 *   <li>Symbols are canonical ({@code [A-Z0-9][A-Z0-9&-]*}) and ISINs are valid and unique. Nothing
 *       is trimmed or repaired; a non-canonical value rejects the file.
 *   <li>A month with no snapshot is MISSING and a month with two is CONFLICT. Neither is filled
 *       from a neighbour or from today's constituents.
 *   <li>Membership on a date needs a verified snapshot of that month, published strictly before the
 *       date (end-of-day convention), with an evidenced effective interval that contains the date.
 *       Otherwise UNKNOWN. There is no carry-forward.
 *   <li>Symbol-only identity resolves only from evidence available by the list's as-of date that
 *       covers the whole month. Overlapping or recycled mappings are ambiguous and quarantined.
 *   <li>A transition states no change date. Only adjacent months are flagged as adjacent.
 * </ul>
 */
public final class NiftyMembership {

  /** NIFTY 500 has exactly this many constituents. */
  public static final int SIZE = 500;

  /** The one other size that may appear, and only with a reviewed size exception. */
  public static final int ALTERNATE_SIZE = 501;

  private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
  private static final Pattern SYMBOL = Pattern.compile("[A-Z0-9][A-Z0-9&-]{0,19}");
  private static final String EQ = "EQ";
  private static final Pattern SERIES = Pattern.compile("[A-Z]{1,3}");

  private NiftyMembership() {}

  public enum Status {
    /** A manifest-verified snapshot whose evidenced interval answers the question. */
    VERIFIED,
    /**
     * Parsed and invariant-checked, but not matched to a manifest entry. Not membership evidence.
     */
    STRUCTURAL,
    MISSING,
    CONFLICT,
    UNKNOWN
  }

  /** One constituent. The symbol and ISIN are canonical and the ISIN is valid. */
  public record Member(String symbol, String isin) {
    public Member {
      requireSymbol(symbol);
      if (!Isin.isValid(isin)) {
        throw new IllegalArgumentException("member " + symbol + " has an invalid ISIN");
      }
    }
  }

  /**
   * Thrown when a file, a symbol list or a manifest match cannot be verified. Nothing is stored.
   */
  public static final class RejectedSnapshotException extends RuntimeException {
    RejectedSnapshotException(String message) {
      super(message);
    }
  }

  /**
   * A month's list as parsed from its own raw bytes, or from a symbol list bound to a raw source
   * document. It is not membership evidence. Only the factories in this class create one, so a
   * caller cannot copy in a source or identity digest without the bytes being checked.
   */
  public static final class Structural implements Snapshot {
    private final YearMonth month;
    private final LocalDate asOf;
    private final LocalDate publishedOn;
    private final String sourceSha256;
    private final String memberDigest;
    private final String identityDigest;
    private final String sizeEvidenceRef;
    private final List<Member> members;

    private Structural(
        YearMonth month,
        LocalDate asOf,
        LocalDate publishedOn,
        String sourceSha256,
        String memberDigest,
        String identityDigest,
        String sizeEvidenceRef,
        List<Member> members) {
      requireMonthDates(month, asOf, publishedOn);
      requireHex(sourceSha256, "sourceSha256");
      if (identityDigest != null) {
        requireHex(identityDigest, "identityDigest");
      }
      if (members == null) {
        throw new IllegalArgumentException("members are required");
      }
      requireDistinct(members);
      requireAllowedSize(members.size(), sizeEvidenceRef);
      if (!Objects.equals(memberDigest, NiftyMembership.memberDigest(members))) {
        throw new IllegalArgumentException("memberDigest does not match the members");
      }
      this.month = month;
      this.asOf = asOf;
      this.publishedOn = publishedOn;
      this.sourceSha256 = sourceSha256;
      this.memberDigest = memberDigest;
      this.identityDigest = identityDigest;
      this.sizeEvidenceRef = sizeEvidenceRef;
      this.members = List.copyOf(members);
    }

    @Override
    public YearMonth month() {
      return month;
    }

    /** The as-of date of the list. Always inside {@link #month()}. */
    public LocalDate asOf() {
      return asOf;
    }

    @Override
    public LocalDate publishedOn() {
      return publishedOn;
    }

    @Override
    public String sourceSha256() {
      return sourceSha256;
    }

    public String memberDigest() {
      return memberDigest;
    }

    /** Non-null only for the symbol path: the canonical digest of the identity evidence used. */
    public String identityDigest() {
      return identityDigest;
    }

    public String sizeEvidenceRef() {
      return sizeEvidenceRef;
    }

    @Override
    public List<Member> members() {
      return members;
    }
  }

  /**
   * A structural snapshot matched to its manifest entry. It can only be created by {@link #verify},
   * so verified membership cannot be built from a direct constructor call.
   */
  public static final class Verified implements Snapshot {
    private final Structural structural;
    private final String manifestRef;
    private final LocalDate effectiveFrom;
    private final LocalDate effectiveTo;

    private Verified(
        Structural structural, String manifestRef, LocalDate effectiveFrom, LocalDate effectiveTo) {
      this.structural = structural;
      this.manifestRef = manifestRef;
      this.effectiveFrom = effectiveFrom;
      this.effectiveTo = effectiveTo;
    }

    public Structural structural() {
      return structural;
    }

    public String manifestRef() {
      return manifestRef;
    }

    /** First date of the evidenced interval. Always inside the month. */
    public LocalDate effectiveFrom() {
      return effectiveFrom;
    }

    /** Last date of the evidenced interval, or null when the end is not evidenced. */
    public LocalDate effectiveTo() {
      return effectiveTo;
    }

    @Override
    public YearMonth month() {
      return structural.month();
    }

    @Override
    public LocalDate publishedOn() {
      return structural.publishedOn();
    }

    @Override
    public String sourceSha256() {
      return structural.sourceSha256();
    }

    @Override
    public List<Member> members() {
      return structural.members();
    }
  }

  /** A month's list in either state. Only {@link Verified} may answer membership questions. */
  public sealed interface Snapshot permits Structural, Verified {
    YearMonth month();

    LocalDate publishedOn();

    String sourceSha256();

    List<Member> members();
  }

  /**
   * One manifest entry: what a month's source must be, and where it is documented. {@code
   * sizeEvidenceRef} is required for {@link #ALTERNATE_SIZE} and must be null for {@link #SIZE}.
   */
  public record ManifestEntry(
      YearMonth month,
      LocalDate asOf,
      LocalDate publishedOn,
      String sourceSha256,
      String memberDigest,
      String identityDigest,
      int size,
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

  /**
   * Symbol-only identity evidence from one reference source. It counts for a list only when it was
   * {@code availableOn} by that list's as-of date.
   */
  public record IdentityEvidence(
      String symbol,
      String series,
      String isin,
      LocalDate availableOn,
      LocalDate validFrom,
      LocalDate validTo,
      String sourceSha256) {
    public IdentityEvidence {
      requireSymbol(symbol);
      if (series == null || !SERIES.matcher(series).matches()) {
        throw new IllegalArgumentException("identity evidence needs a canonical series code");
      }
      if (!Isin.isValid(isin)) {
        throw new IllegalArgumentException("identity evidence has an invalid ISIN");
      }
      if (availableOn == null
          || validFrom == null
          || validTo == null
          || validTo.isBefore(validFrom)) {
        throw new IllegalArgumentException("identity evidence needs a valid interval");
      }
      requireHex(sourceSha256, "identity source digest");
    }
  }

  public enum IdentityStatus {
    RESOLVED,
    /** Evidence exists for the month but does not cover all of it. */
    UNCOVERED,
    /** Two or more ISINs overlap the month for this symbol. */
    AMBIGUOUS,
    /** No evidence available by the as-of date. */
    UNMAPPED
  }

  /** The identity of one listed symbol. The source symbol and series are kept as given. */
  public record Identity(
      String symbol, String series, IdentityStatus status, String isin, String reason) {}

  /** A symbol list resolved to members, with every identity kept for the record. */
  public record SymbolResolution(List<Member> resolved, List<Identity> identities) {
    public List<Identity> quarantined() {
      return identities.stream().filter(i -> i.status() != IdentityStatus.RESOLVED).toList();
    }
  }

  /**
   * Parses a constituent CSV from its raw bytes. The digest is over those bytes. The bytes must be
   * valid UTF-8; the header must contain each of {@code Symbol}, {@code Series} and {@code ISIN
   * Code} exactly once; every row must have the header's field count; symbols must be canonical;
   * the series must be EQ; ISINs must be valid and unique. Anything else rejects the file.
   */
  public static Structural parseCsv(
      YearMonth month,
      LocalDate asOf,
      LocalDate publishedOn,
      int size,
      String sizeEvidenceRef,
      byte[] raw) {
    requireAllowedSize(size, sizeEvidenceRef);
    if (raw == null || raw.length == 0) {
      throw new RejectedSnapshotException("file is empty");
    }
    String sha = sha256Hex(raw);
    String text;
    try {
      text =
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(ByteBuffer.wrap(raw))
              .toString();
    } catch (CharacterCodingException e) {
      throw new RejectedSnapshotException("file is not valid UTF-8");
    }
    List<String> rows = new ArrayList<>();
    for (String line : text.split("\\R")) {
      if (!line.isBlank()) {
        rows.add(line);
      }
    }
    if (rows.isEmpty()) {
      throw new RejectedSnapshotException("file is empty");
    }
    String[] header = rows.get(0).split(",", -1);
    int symbolCol = uniqueColumn(header, "Symbol");
    int seriesCol = uniqueColumn(header, "Series");
    int isinCol = uniqueColumn(header, "ISIN Code");
    int dataRows = rows.size() - 1;
    if (dataRows != size) {
      throw new RejectedSnapshotException("expected " + size + " constituents, found " + dataRows);
    }
    List<Member> members = new ArrayList<>(size);
    Set<String> isins = new HashSet<>();
    Set<String> symbols = new HashSet<>();
    for (int r = 1; r < rows.size(); r++) {
      String[] f = rows.get(r).split(",", -1);
      if (f.length != header.length) {
        throw new RejectedSnapshotException("row " + r + " has " + f.length + " fields");
      }
      String symbol = f[symbolCol];
      String series = f[seriesCol];
      String isin = f[isinCol];
      if (!SYMBOL.matcher(symbol).matches()) {
        throw new RejectedSnapshotException("row " + r + " has a non-canonical symbol");
      }
      if (!EQ.equals(series)) {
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
    return new Structural(
        month, asOf, publishedOn, sha, memberDigest(members), null, sizeEvidenceRef, members);
  }

  /**
   * Resolves a symbol-only list (for example the symbols printed in a historical PDF) to ISINs.
   * Only evidence available by {@code asOf} counts. A symbol is RESOLVED when exactly one ISIN
   * overlaps the month and its evidence covers the whole month; AMBIGUOUS when more than one ISIN
   * overlaps it; UNCOVERED when the only evidence does not cover the month; UNMAPPED when there is
   * none. Two symbols on one ISIN quarantine both.
   */
  public static SymbolResolution resolveSymbols(
      YearMonth month, LocalDate asOf, List<String> symbols, List<IdentityEvidence> evidence) {
    LocalDate monthStart = month.atDay(1);
    LocalDate monthEnd = month.atEndOfMonth();
    Map<String, List<IdentityEvidence>> available = new HashMap<>();
    for (IdentityEvidence e : evidence) {
      if (EQ.equals(e.series()) && !e.availableOn().isAfter(asOf)) {
        available.computeIfAbsent(e.symbol(), k -> new ArrayList<>()).add(e);
      }
    }
    List<Identity> identities = new ArrayList<>();
    Map<String, Integer> symbolsPerIsin = new HashMap<>();
    for (String symbol : symbols) {
      requireSymbol(symbol);
      List<IdentityEvidence> candidates = available.getOrDefault(symbol, List.of());
      Set<String> overlapping = new HashSet<>();
      boolean covers = false;
      for (IdentityEvidence e : candidates) {
        if (!e.validFrom().isAfter(monthEnd) && !e.validTo().isBefore(monthStart)) {
          overlapping.add(e.isin());
          if (!e.validFrom().isAfter(monthStart) && !e.validTo().isBefore(monthEnd)) {
            covers = true;
          }
        }
      }
      Identity id;
      if (overlapping.size() > 1) {
        id =
            new Identity(
                symbol,
                EQ,
                IdentityStatus.AMBIGUOUS,
                null,
                overlapping.size() + " ISINs overlap " + month);
      } else if (overlapping.size() == 1 && covers) {
        String isin = overlapping.iterator().next();
        symbolsPerIsin.merge(isin, 1, Integer::sum);
        id = new Identity(symbol, EQ, IdentityStatus.RESOLVED, isin, "");
      } else if (overlapping.size() == 1) {
        id =
            new Identity(
                symbol,
                EQ,
                IdentityStatus.UNCOVERED,
                null,
                "evidence does not cover all of " + month);
      } else if (!candidates.isEmpty()) {
        id =
            new Identity(
                symbol, EQ, IdentityStatus.UNCOVERED, null, "evidence is outside " + month);
      } else {
        id = new Identity(symbol, EQ, IdentityStatus.UNMAPPED, null, "no evidence by " + asOf);
      }
      identities.add(id);
    }
    List<Identity> finalIdentities = new ArrayList<>();
    List<Member> resolved = new ArrayList<>();
    for (Identity id : identities) {
      if (id.status() == IdentityStatus.RESOLVED && symbolsPerIsin.get(id.isin()) > 1) {
        finalIdentities.add(
            new Identity(
                id.symbol(),
                id.series(),
                IdentityStatus.AMBIGUOUS,
                id.isin(),
                "two symbols map to one ISIN"));
      } else {
        finalIdentities.add(id);
        if (id.status() == IdentityStatus.RESOLVED) {
          resolved.add(new Member(id.symbol(), id.isin()));
        }
      }
    }
    return new SymbolResolution(List.copyOf(resolved), List.copyOf(finalIdentities));
  }

  /**
   * Builds a structural snapshot from a symbol-only source. The digest is computed here from the
   * raw source document bytes, never supplied by the caller. Any quarantined symbol rejects the
   * whole month: a partial list would be a silent gap. The symbols themselves are the reviewed
   * extraction; the manifest binds them through {@link Structural#memberDigest()}, and the identity
   * evidence through {@link Structural#identityDigest()}.
   */
  public static Structural fromSymbols(
      YearMonth month,
      LocalDate asOf,
      LocalDate publishedOn,
      byte[] sourceDocument,
      int size,
      String sizeEvidenceRef,
      List<String> symbols,
      List<IdentityEvidence> evidence) {
    requireAllowedSize(size, sizeEvidenceRef);
    if (sourceDocument == null || sourceDocument.length == 0) {
      throw new RejectedSnapshotException("source document is empty");
    }
    if (new HashSet<>(symbols).size() != symbols.size()) {
      throw new RejectedSnapshotException("duplicate symbol in the list");
    }
    SymbolResolution resolution = resolveSymbols(month, asOf, symbols, evidence);
    List<Identity> quarantined = resolution.quarantined();
    if (!quarantined.isEmpty()) {
      throw new RejectedSnapshotException(
          quarantined.size()
              + " symbols quarantined (first: "
              + quarantined.get(0).symbol()
              + ", "
              + quarantined.get(0).reason()
              + ")");
    }
    return new Structural(
        month,
        asOf,
        publishedOn,
        sha256Hex(sourceDocument),
        memberDigest(resolution.resolved()),
        identityDigest(evidence),
        sizeEvidenceRef,
        resolution.resolved());
  }

  /**
   * Matches a structural snapshot to its manifest entry. Every field must agree: month, as-of,
   * publication, source digest, member digest, identity digest, size and size evidence. The
   * effective interval is taken from the manifest. A mismatch is refused, not downgraded.
   */
  public static Verified verify(Structural s, ManifestEntry e) {
    mismatchIfNot("month", s.month(), e.month());
    mismatchIfNot("asOf", s.asOf(), e.asOf());
    mismatchIfNot("publishedOn", s.publishedOn(), e.publishedOn());
    mismatchIfNot("sourceSha256", s.sourceSha256(), e.sourceSha256());
    mismatchIfNot("memberDigest", s.memberDigest(), e.memberDigest());
    mismatchIfNot("identityDigest", s.identityDigest(), e.identityDigest());
    mismatchIfNot("size", s.members().size(), e.size());
    mismatchIfNot("sizeEvidenceRef", s.sizeEvidenceRef(), e.sizeEvidenceRef());
    if (e.size() == ALTERNATE_SIZE && isBlank(e.sizeEvidenceRef())) {
      throw new RejectedSnapshotException("manifest mismatch: size 501 without a size exception");
    }
    if (isBlank(e.manifestRef())) {
      throw new RejectedSnapshotException("manifest mismatch: manifestRef");
    }
    if (e.effectiveFrom() == null || !YearMonth.from(e.effectiveFrom()).equals(s.month())) {
      throw new RejectedSnapshotException("manifest mismatch: effectiveFrom outside the month");
    }
    if (e.effectiveTo() != null && e.effectiveTo().isBefore(e.effectiveFrom())) {
      throw new RejectedSnapshotException("manifest mismatch: effectiveTo before effectiveFrom");
    }
    if (e.effectiveTo() != null && e.effectiveTo().isAfter(s.month().atEndOfMonth())) {
      throw new RejectedSnapshotException("manifest mismatch: effectiveTo runs past the month");
    }
    return new Verified(s, e.manifestRef(), e.effectiveFrom(), e.effectiveTo());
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
        status = here.get(0) instanceof Verified ? Status.VERIFIED : Status.STRUCTURAL;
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
    if (!(here.get(0) instanceof Verified v)) {
      return unknown(asOf, "snapshot for " + month + " is structural only (no manifest match)");
    }
    if (!v.publishedOn().isBefore(asOf)) {
      return unknown(asOf, "snapshot for " + month + " not published before " + asOf);
    }
    if (asOf.isBefore(v.effectiveFrom())) {
      return unknown(asOf, "before the evidenced effective start " + v.effectiveFrom());
    }
    if (v.effectiveTo() == null || asOf.isAfter(v.effectiveTo())) {
      return unknown(asOf, "outside the evidenced effective interval for " + month);
    }
    return new Membership(asOf, Status.VERIFIED, v.members(), "");
  }

  private static Membership unknown(LocalDate asOf, String reason) {
    return new Membership(asOf, Status.UNKNOWN, List.of(), reason);
  }

  /**
   * Additions, removals and symbol changes for the same ISIN between two verified snapshots, in
   * time order. {@code adjacent} says whether the months are consecutive; the change date is never
   * stated.
   */
  public static Transition transition(Verified from, Verified to) {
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

  /**
   * Canonical digest of a member list: sorted by ISIN, then symbol. Order in the file does not
   * matter.
   */
  public static String memberDigest(List<Member> members) {
    StringBuilder sb = new StringBuilder();
    members.stream()
        .sorted(Comparator.comparing(Member::isin).thenComparing(Member::symbol))
        .forEach(m -> sb.append(m.isin()).append('|').append(m.symbol()).append('\n'));
    return sha256Hex(sb.toString().getBytes(StandardCharsets.UTF_8));
  }

  /** Canonical digest of the identity evidence a symbol-only list was resolved against. */
  public static String identityDigest(List<IdentityEvidence> evidence) {
    List<String> lines = new ArrayList<>();
    for (IdentityEvidence e : evidence) {
      lines.add(
          String.join(
              "|",
              e.symbol(),
              e.series(),
              e.isin(),
              e.availableOn().toString(),
              e.validFrom().toString(),
              e.validTo().toString(),
              e.sourceSha256()));
    }
    lines.sort(Comparator.naturalOrder());
    return sha256Hex(String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
  }

  /**
   * SIZE, or ALTERNATE_SIZE with a reviewed size exception. Nothing else, and no size exception for
   * SIZE.
   */
  static void requireAllowedSize(int size, String sizeEvidenceRef) {
    if (size == SIZE) {
      if (sizeEvidenceRef != null) {
        throw new IllegalArgumentException("size 500 needs no size exception");
      }
      return;
    }
    if (size == ALTERNATE_SIZE) {
      if (isBlank(sizeEvidenceRef)) {
        throw new IllegalArgumentException("size 501 needs a reviewed size exception");
      }
      return;
    }
    throw new IllegalArgumentException("size " + size + " is not an allowed constituent count");
  }

  private static void requireMonthDates(YearMonth month, LocalDate asOf, LocalDate publishedOn) {
    if (month == null || asOf == null || publishedOn == null) {
      throw new IllegalArgumentException("month, asOf and publishedOn are required");
    }
    if (!YearMonth.from(asOf).equals(month)) {
      throw new IllegalArgumentException("the as-of date must fall inside the snapshot month");
    }
    if (asOf.isAfter(publishedOn)) {
      throw new IllegalArgumentException("a list cannot be published before its as-of date");
    }
  }

  private static void requireDistinct(List<Member> members) {
    Set<String> isins = new HashSet<>();
    Set<String> symbols = new HashSet<>();
    for (Member m : members) {
      if (m == null) {
        throw new IllegalArgumentException("a member is missing");
      }
      if (!isins.add(m.isin())) {
        throw new IllegalArgumentException("duplicate ISIN " + m.isin());
      }
      if (!symbols.add(m.symbol())) {
        throw new IllegalArgumentException("duplicate symbol " + m.symbol());
      }
    }
  }

  private static int uniqueColumn(String[] header, String name) {
    int found = -1;
    for (int i = 0; i < header.length; i++) {
      if (header[i].equals(name)) {
        if (found >= 0) {
          throw new RejectedSnapshotException("duplicate column " + name);
        }
        found = i;
      }
    }
    if (found < 0) {
      throw new RejectedSnapshotException("header must contain " + name);
    }
    return found;
  }

  private static void mismatchIfNot(String field, Object expected, Object actual) {
    if (!Objects.equals(expected, actual)) {
      throw new RejectedSnapshotException("manifest mismatch: " + field);
    }
  }

  private static void requireSymbol(String symbol) {
    if (symbol == null || !SYMBOL.matcher(symbol).matches()) {
      throw new IllegalArgumentException("symbol is missing or not canonical: " + symbol);
    }
  }

  private static void requireHex(String value, String name) {
    if (value == null || !SHA256.matcher(value).matches()) {
      throw new IllegalArgumentException(name + " must be 64 lowercase hex characters");
    }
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
