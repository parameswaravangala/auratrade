package com.auratrade.marketdata;

import com.auratrade.marketdata.TradingCalendar.SessionHours;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.time.MarketZones;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Owner imports of the exchange's official holiday circular (ADR 0090). A person reads the circular
 * and enters its days; this checks them, keeps the document and its hash, shows what would change,
 * and only then applies them to the running {@link TradingCalendar} as well as the database.
 *
 * <p>What it cannot do is prove that the typed days match the document: the owner confirms that.
 * Days up to today never change, so past sessions and everything computed from them stay as they
 * are. A session the circular does not state is never added, and unknown hours stay unknown.
 */
public class ExchangeCalendars {

  static final int MAX_DOCUMENT = 5 * 1024 * 1024;
  private static final Pattern CIRCULAR = Pattern.compile("NSE/[A-Z]{2,10}/[0-9]{4,7}");

  public enum Kind {
    HOLIDAY,
    SPECIAL
  }

  public record Entry(LocalDate day, Kind kind, String name, LocalTime opens, LocalTime closes) {}

  /** What the owner entered from one circular. {@code document} is the circular's PDF. */
  public record Draft(
      int year,
      String segment,
      String timezone,
      String sourceUrl,
      String circularId,
      LocalDate circularDate,
      String documentName,
      byte[] document,
      String note,
      List<Entry> entries) {
    public Draft {
      entries = entries == null ? List.of() : List.copyOf(entries);
    }
  }

  public record Change(LocalDate day, String change, String before, String after) {}

  /**
   * @param unchanged true when the current version already says exactly this
   * @param errors why it cannot be imported
   */
  public record Preview(
      int year,
      int nextVersion,
      boolean unchanged,
      String documentSha256,
      int tradingDaysBefore,
      int tradingDaysAfter,
      List<Change> changes,
      List<String> errors,
      List<String> warnings,
      String digest) {}

  public record Version(
      long id,
      int year,
      int version,
      String circularId,
      LocalDate circularDate,
      String sourceUrl,
      String documentName,
      String documentSha256,
      String contentSha256,
      String note,
      String importedBy,
      Instant importedAt,
      List<Entry> entries) {}

  private final JdbcClient jdbc;
  private final TradingCalendar calendar;
  private final AuditLog audit;
  private final TransactionTemplate tx;
  private final Clock clock;

  ExchangeCalendars(
      JdbcClient jdbc,
      TradingCalendar calendar,
      AuditLog audit,
      TransactionTemplate tx,
      Clock clock) {
    this.jdbc = jdbc;
    this.calendar = calendar;
    this.audit = audit;
    this.tx = tx;
    this.clock = clock;
  }

  // ---------------------------------------------------------------- preview

  public Preview preview(Draft d) {
    List<String> errors = new ArrayList<>();
    List<String> warnings = new ArrayList<>();
    LocalDate today = LocalDate.ofInstant(clock.instant(), MarketZones.IST);
    source(d, today, errors);
    if (d.year() < today.getYear() || d.year() > today.getYear() + 1) {
      errors.add("Only this year or the next can be imported; earlier years are verified history.");
    }
    Map<LocalDate, Entry> entries = entries(d, errors, warnings);
    boolean covered = calendar.covers(d.year());
    List<Change> changes = changes(d.year(), covered, entries);
    for (Change c : changes) {
      if (!c.day().isAfter(today)) {
        errors.add(c.day() + " is not in the future; a day up to today cannot change.");
      }
    }
    if (entries.values().stream().noneMatch(e -> e.kind() == Kind.HOLIDAY)) {
      errors.add("There is no weekday holiday. A circular always lists some.");
    }
    recurring(d.year(), entries, warnings);
    entries.values().stream()
        .filter(e -> e.kind() == Kind.SPECIAL && e.opens() == null)
        .forEach(e ->
            warnings.add(
                e.day()
                    + " ("
                    + e.name()
                    + ") has no hours. Add them when the exchange publishes them."));

    Optional<Version> current = latest(d.year());
    String content = sha256(content(d.year(), entries).getBytes(StandardCharsets.UTF_8));
    String document = d.document() == null ? null : sha256(d.document());
    int before = covered ? tradingDays(calendar, d.year()) : 0;
    int after = errors.isEmpty() ? tradingDays(with(d.year(), entries), d.year()) : before;
    return new Preview(
        d.year(),
        current.map(v -> v.version() + 1).orElse(1),
        current.map(v -> v.contentSha256().equals(content)).orElse(false),
        document,
        before,
        after,
        changes,
        List.copyOf(errors),
        List.copyOf(warnings),
        sha256(
            String.join(
                    "|",
                    content,
                    String.valueOf(document),
                    String.valueOf(d.sourceUrl()),
                    String.valueOf(d.circularId()),
                    String.valueOf(d.circularDate()),
                    current.map(v -> v.id() + "").orElse("none"),
                    changes.toString())
                .getBytes(StandardCharsets.UTF_8)));
  }

  private static void source(Draft d, LocalDate today, List<String> errors) {
    if (!"CM".equals(d.segment())) {
      errors.add("Only the cash equity segment (CM) is used here.");
    }
    if (!"Asia/Kolkata".equals(d.timezone())) {
      errors.add("Session times must be in Asia/Kolkata.");
    }
    if (!official(d.sourceUrl())) {
      errors.add("The source must be an https address on nseindia.com.");
    }
    if (d.circularId() == null || !CIRCULAR.matcher(d.circularId()).matches()) {
      errors.add("Give the circular number as printed, for example NSE/CMTR/12345.");
    }
    if (d.circularDate() == null
        || d.circularDate().isAfter(today)
        || d.circularDate().getYear() < d.year() - 1) {
      errors.add("The circular date must be from " + (d.year() - 1) + " on and not in the future.");
    }
    if (d.document() == null
        || d.document().length < 5
        || !new String(d.document(), 0, 5, StandardCharsets.US_ASCII).equals("%PDF-")) {
      errors.add("Attach the circular's PDF.");
    } else if (d.document().length > MAX_DOCUMENT) {
      errors.add("The PDF is larger than 5 MB.");
    }
    if (d.documentName() == null || d.documentName().isBlank() || d.documentName().length() > 200) {
      errors.add("The PDF needs a file name.");
    }
    if (d.note() == null || d.note().isBlank() || d.note().length() > 500) {
      errors.add("Say in a note why this is imported (1 to 500 characters).");
    }
  }

  static boolean official(String url) {
    try {
      URI u = URI.create(url == null ? "" : url.strip());
      String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
      return "https".equals(u.getScheme())
          && u.getUserInfo() == null
          && u.getPort() == -1
          && (host.equals("nseindia.com") || host.endsWith(".nseindia.com"));
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  private static Map<LocalDate, Entry> entries(
      Draft d, List<String> errors, List<String> warnings) {
    Map<LocalDate, Entry> out = new TreeMap<>();
    Set<LocalDate> seen = new HashSet<>();
    for (Entry e : d.entries()) {
      if (e.day() == null
          || e.kind() == null
          || e.name() == null
          || e.name().isBlank()
          || e.name().length() > 200) {
        errors.add("Every row needs a date, a kind and a name of at most 200 characters.");
        continue;
      }
      if (e.day().getYear() != d.year()) {
        errors.add(e.day() + " is not in " + d.year() + ".");
        continue;
      }
      if (!seen.add(e.day())) {
        errors.add(e.day() + " is listed twice.");
        continue;
      }
      if ((e.opens() == null) != (e.closes() == null)
          || e.opens() != null && !e.opens().isBefore(e.closes())) {
        errors.add(e.day() + " needs both hours, the opening before the close, or neither.");
      }
      if (e.kind() == Kind.HOLIDAY && e.opens() != null) {
        errors.add(e.day() + " is a holiday, so it has no hours. List a session as SPECIAL.");
      }
      boolean weekend =
          e.day().getDayOfWeek() == DayOfWeek.SATURDAY
              || e.day().getDayOfWeek() == DayOfWeek.SUNDAY;
      if (e.kind() == Kind.HOLIDAY && weekend) {
        warnings.add(
            e.day() + " (" + e.name() + ") is a weekend, closed anyway; it is not stored.");
        continue;
      }
      out.put(e.day(), new Entry(e.day(), e.kind(), e.name().strip(), e.opens(), e.closes()));
    }
    return out;
  }

  /** Fixed-date holidays of every covered year so far, from the calendar's own data. */
  private void recurring(int year, Map<LocalDate, Entry> entries, List<String> warnings) {
    List<Integer> years = calendar.coveredYears().stream().filter(y -> y < year).toList();
    if (years.size() < 3) {
      return;
    }
    for (var h : calendar.holidaysIn(years.getLast())) {
      LocalDate same = h.date().withYear(year);
      boolean always =
          years.stream()
              .map(y -> h.date().withYear(y))
              .allMatch(x ->
                  x.getDayOfWeek() == DayOfWeek.SATURDAY
                      || x.getDayOfWeek() == DayOfWeek.SUNDAY
                      || !calendar.isTradingDay(x));
      boolean weekday =
          same.getDayOfWeek() != DayOfWeek.SATURDAY && same.getDayOfWeek() != DayOfWeek.SUNDAY;
      if (always && weekday && !entries.containsKey(same)) {
        warnings.add(
            same
                + " is not listed, but that date was closed in every earlier year ("
                + h.name()
                + "). Check the circular.");
      }
    }
  }

  private List<Change> changes(int year, boolean covered, Map<LocalDate, Entry> next) {
    Map<LocalDate, String> before = new TreeMap<>();
    if (covered) {
      calendar.holidaysIn(year).forEach(h -> before.put(h.date(), "HOLIDAY " + h.name()));
      calendar
          .specialSessionsIn(year)
          .forEach(s ->
              before.put(
                  s.date(),
                  "SPECIAL "
                      + s.name()
                      + calendar.specialHours(s.date()).map(h -> " " + h).orElse("")));
    }
    Map<LocalDate, String> after = new TreeMap<>();
    next.values()
        .forEach(e ->
            after.put(
                e.day(),
                e.kind()
                    + " "
                    + e.name()
                    + (e.opens() == null ? "" : " " + e.opens() + "-" + e.closes())));
    List<Change> out = new ArrayList<>();
    Set<LocalDate> days = new java.util.TreeSet<>(before.keySet());
    days.addAll(after.keySet());
    for (LocalDate day : days) {
      String b = before.get(day);
      String a = after.get(day);
      if (b == null) {
        out.add(new Change(day, "ADDED", null, a));
      } else if (a == null) {
        out.add(new Change(day, "REMOVED", b, null));
      } else if (!a.equals(b)) {
        out.add(new Change(day, "CHANGED", b, a));
      }
    }
    return out;
  }

  // ---------------------------------------------------------------- import

  /**
   * Stores the version and applies it. Repeating an import that is already current changes nothing.
   *
   * @param attested the owner confirms that the rows were checked against the document
   */
  public Version importVersion(Draft d, String digest, boolean attested, String by) {
    if (!attested) {
      throw new IllegalArgumentException(
          "Confirm that you checked every row against the official circular.");
    }
    Version v =
        tx.execute(s -> {
          jdbc.sql("select 1 from pg_advisory_xact_lock(hashtext('auratrade-exchange-calendar'))")
              .query(Integer.class)
              .single();
          Preview p = preview(d);
          if (!p.errors().isEmpty()) {
            throw new IllegalArgumentException(String.join(" ", p.errors()));
          }
          if (p.unchanged()) {
            return latest(d.year()).orElseThrow();
          }
          if (!p.digest().equals(digest)) {
            throw new IllegalStateException(
                "The calendar or the entries changed after this preview. Preview again.");
          }
          return insert(d, p, by);
        });
    apply(v.year(), v.entries());
    return v;
  }

  private Version insert(Draft d, Preview p, String by) {
    Map<LocalDate, Entry> entries = entries(d, new ArrayList<>(), new ArrayList<>());
    long id =
        jdbc.sql(
                """
                insert into exchange_calendar_version (exchange, segment, timezone, year, version,
                    content_sha256, source_url, circular_id, circular_date, document_name,
                    document_sha256, document, note, imported_by, imported_at)
                values ('NSE', :segment, :zone, :year, :version, :content, :url, :circular, :date,
                    :name, :sha, :document, :note, :by, :at)
                returning id
                """)
            .param("segment", d.segment())
            .param("zone", d.timezone())
            .param("year", d.year())
            .param("version", p.nextVersion())
            .param("content", sha256(content(d.year(), entries).getBytes(StandardCharsets.UTF_8)))
            .param("url", d.sourceUrl().strip())
            .param("circular", d.circularId())
            .param("date", d.circularDate())
            .param("name", d.documentName().strip())
            .param("sha", p.documentSha256())
            .param("document", d.document())
            .param("note", d.note().strip())
            .param("by", by)
            .param("at", Timestamp.from(clock.instant()))
            .query(Long.class)
            .single();
    for (Entry e : entries.values()) {
      jdbc.sql(
              """
              insert into exchange_calendar_day (version_id, day, kind, name, opens_at, closes_at)
              values (:v, :day, :kind, :name, :opens, :closes)
              """)
          .param("v", id)
          .param("day", e.day())
          .param("kind", e.kind().name())
          .param("name", e.name())
          .param("opens", e.opens(), java.sql.Types.TIME)
          .param("closes", e.closes(), java.sql.Types.TIME)
          .update();
    }
    audit.record(
        by,
        "CALENDAR_IMPORTED",
        "EXCHANGE_CALENDAR",
        id,
        null,
        AuditLog.details(
            "year", d.year(),
            "version", p.nextVersion(),
            "circular", d.circularId(),
            "documentSha256", p.documentSha256(),
            "changes", p.changes().size()));
    return latest(d.year()).orElseThrow();
  }

  /** Applies every stored year to the running calendar; called once at startup. */
  void load() {
    jdbc.sql("select distinct year from exchange_calendar_version order by year")
        .query(Integer.class)
        .list()
        .forEach(year -> apply(year, latest(year).orElseThrow().entries()));
  }

  private void apply(int year, List<Entry> entries) {
    Map<LocalDate, Entry> map = new TreeMap<>();
    entries.forEach(e -> map.put(e.day(), e));
    calendar.become(with(year, map));
  }

  /** The current calendar with one year replaced. */
  private TradingCalendar with(int year, Map<LocalDate, Entry> entries) {
    Map<LocalDate, String> names = new HashMap<>();
    Set<LocalDate> holidays = new HashSet<>();
    Map<LocalDate, SessionHours> hours = new HashMap<>();
    for (Entry e : entries.values()) {
      names.put(e.day(), e.name());
      if (e.kind() == Kind.HOLIDAY) {
        holidays.add(e.day());
      } else {
        hours.put(e.day(), e.opens() == null ? null : new SessionHours(e.opens(), e.closes()));
      }
    }
    return calendar.withYear(year, holidays, hours, names);
  }

  private static int tradingDays(TradingCalendar c, int year) {
    return c.tradingDaysBetween(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31)).size();
  }

  // ---------------------------------------------------------------- reads

  public List<Version> versions() {
    return read("order by year desc, version desc");
  }

  private Optional<Version> latest(int year) {
    return read("where year = " + year + " order by version desc limit 1").stream().findFirst();
  }

  private List<Version> read(String where) {
    return jdbc.sql(
            "select id, year, version, circular_id, circular_date, source_url, document_name,"
                + " document_sha256, content_sha256, note, imported_by, imported_at"
                + " from exchange_calendar_version "
                + where)
        .query((rs, n) ->
            new Version(
                rs.getLong(1),
                rs.getInt(2),
                rs.getInt(3),
                rs.getString(4),
                rs.getObject(5, LocalDate.class),
                rs.getString(6),
                rs.getString(7),
                rs.getString(8),
                rs.getString(9),
                rs.getString(10),
                rs.getString(11),
                rs.getTimestamp(12).toInstant(),
                days(rs.getLong(1))))
        .list();
  }

  private List<Entry> days(long version) {
    return jdbc.sql(
            "select day, kind, name, opens_at, closes_at from exchange_calendar_day"
                + " where version_id = :v order by day")
        .param("v", version)
        .query((rs, n) ->
            new Entry(
                rs.getObject(1, LocalDate.class),
                Kind.valueOf(rs.getString(2)),
                rs.getString(3),
                rs.getObject(4, LocalTime.class),
                rs.getObject(5, LocalTime.class)))
        .list();
  }

  private static String content(int year, Map<LocalDate, Entry> entries) {
    StringBuilder b = new StringBuilder("NSE|CM|Asia/Kolkata|" + year);
    entries.values().forEach(e -> b.append('\n').append(e));
    return b.toString();
  }

  private static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
