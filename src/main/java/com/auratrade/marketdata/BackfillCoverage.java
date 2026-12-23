package com.auratrade.marketdata;

import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.externalfetch.ExternalFetchGate;
import com.auratrade.platform.time.MarketZones;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * What candle history is stored, what is missing, and an owner-confirmed plan to add only the
 * missing part (ADR 0090). Reads never contact the provider. The plan becomes FILL_MISSING backfill
 * requests, which the {@code backfill} job works through under its normal limits and hours.
 *
 * <p>Expected sessions come from the trading calendar. The instrument master lists today's shares,
 * so sessions before a share's first stored bar are counted apart ({@code leading}): whether it was
 * listed then is not known here. Sessions the provider had no bar for in an earlier fill are
 * reported as {@code unrecovered}, never filled with anything else.
 */
public class BackfillCoverage {

  /** Bars of a regular session at one minute, 09:15 to 15:30. A quiet share has fewer. */
  static final int MINUTES_PER_SESSION = 375;

  static final int MAX_DAY_RANGE_DAYS = 366;
  static final int MAX_MINUTE_RANGE_DAYS = 31;
  static final int MAX_LISTED = 200;

  /**
   * @param symbols only these shares; empty means every active share in {@code series}
   * @param includeLeading also plan sessions before a share's first stored bar
   * @param retryUnrecovered also plan sessions the provider had no bar for before
   * @param includePartial minutes only: also plan sessions with some but fewer than 375 bars
   */
  public record Scope(
      Interval interval,
      LocalDate from,
      LocalDate to,
      List<String> series,
      List<String> symbols,
      boolean includeLeading,
      boolean retryUnrecovered,
      boolean includePartial) {
    public Scope {
      series = series == null || series.isEmpty() ? List.of("EQ") : List.copyOf(series);
      symbols =
          symbols == null
              ? List.of()
              : symbols.stream()
                  .map(s -> s.strip().toUpperCase(Locale.ROOT))
                  .filter(s -> !s.isEmpty())
                  .distinct()
                  .sorted()
                  .toList();
    }
  }

  public record Range(LocalDate from, LocalDate to, int sessions) {}

  public record Totals(
      int instruments,
      int sessions,
      long expected,
      long stored,
      long missing,
      long leading,
      long unrecovered,
      long partial,
      int instrumentsWithGaps) {}

  /** One session over all shares. {@code expected} leaves out shares not yet stored by then. */
  public record Day(
      LocalDate date, boolean special, int expected, int stored, int missing, int unrecovered) {}

  public record Share(
      long instrumentId,
      String symbol,
      int stored,
      int missing,
      int leading,
      int unrecovered,
      int partial,
      LocalDate firstStored,
      List<Range> missingRanges) {}

  /**
   * @param shares those with gaps, most missing first, at most 200
   */
  public record Coverage(
      String provider,
      Scope scope,
      Integer barsPerSession,
      Totals totals,
      List<Day> days,
      List<Share> shares,
      boolean sharesTruncated,
      List<String> notes) {}

  public record PlannedRequest(LocalDate from, LocalDate to, int instruments, int sessions) {}

  public record Limits(
      int callsPerMinute, int callsPer30Minutes, int bulkSharePercent, String hours) {}

  /** A dry run: nothing is created. {@code digest} binds a start to exactly this plan. */
  public record Plan(
      Coverage coverage,
      List<PlannedRequest> requests,
      int providerCalls,
      int estimatedNights,
      Limits limits,
      String digest,
      List<String> blockers,
      List<String> warnings) {}

  /** What became of one fill request, checked against the stored candles now. */
  public record Reconciliation(
      long requestId,
      String mode,
      String status,
      String requestedBy,
      long wanted,
      long nowStored,
      long unrecovered,
      long outstanding,
      List<String> errors) {}

  private final JdbcClient jdbc;
  private final BackfillRepository repository;
  private final BackfillService backfills;
  private final CandleIngestionService ingestion;
  private final TradingCalendar calendar;
  private final ExternalFetchGate gate;
  private final AuditLog audit;
  private final Clock clock;
  private final boolean jobsEnabled;
  private final int bulkPercent;
  private final int itemsPerRun;

  BackfillCoverage(
      JdbcClient jdbc,
      BackfillRepository repository,
      BackfillService backfills,
      CandleIngestionService ingestion,
      TradingCalendar calendar,
      ExternalFetchGate gate,
      AuditLog audit,
      Clock clock,
      boolean jobsEnabled,
      int bulkPercent,
      int itemsPerRun) {
    this.jdbc = jdbc;
    this.repository = repository;
    this.backfills = backfills;
    this.ingestion = ingestion;
    this.calendar = calendar;
    this.gate = gate;
    this.audit = audit;
    this.clock = clock;
    this.jobsEnabled = jobsEnabled;
    this.bulkPercent = bulkPercent;
    this.itemsPerRun = itemsPerRun;
  }

  private record Scan(Coverage coverage, List<BackfillRepository.Fill> fills) {}

  public Coverage coverage(Scope scope) {
    return scan(scope).coverage();
  }

  private Scan scan(Scope scope) {
    check(scope);
    List<CandleRepository.Target> targets = targets(scope);
    List<LocalDate> sessions = calendar.tradingDaysBetween(scope.from(), scope.to());
    int n = sessions.size();
    Map<LocalDate, Integer> index = new HashMap<>();
    for (int i = 0; i < n; i++) {
      index.put(sessions.get(i), i);
    }
    boolean minutes = scope.interval() != Interval.DAY;
    Map<Long, BitSet> stored = new HashMap<>();
    Map<Long, BitSet> partial = new HashMap<>();
    long[] ids = targets.stream().mapToLong(CandleRepository.Target::instrumentId).toArray();
    String idList = csv(ids);
    if (n > 0 && ids.length > 0) {
      jdbc.sql(
              """
              select instrument_id, (ts at time zone 'Asia/Kolkata')::date as day, count(*)
              from candle
              where bar_interval = :interval and source = :source and ts >= :from and ts < :until
                and instrument_id = any (cast(string_to_array(:ids, ',') as bigint[]))
              group by 1, 2
              """)
          .param("interval", scope.interval().name())
          .param("source", ingestion.providerName())
          .param("from", start(scope.from()))
          .param("until", start(scope.to().plusDays(1)))
          .param("ids", idList)
          .query(rs -> {
            Integer i = index.get(rs.getObject(2, LocalDate.class));
            if (i != null) {
              stored.computeIfAbsent(rs.getLong(1), k -> new BitSet()).set(i);
              if (minutes
                  && rs.getInt(3) < MINUTES_PER_SESSION
                  && !calendar.isSpecialSession(sessions.get(i))) {
                partial.computeIfAbsent(rs.getLong(1), k -> new BitSet()).set(i);
              }
            }
          });
    }
    Map<Long, LocalDate> first = firstStored(scope.interval(), idList);
    Map<Long, BitSet> gone = unrecovered(scope.interval(), index, idList);

    int[] dayExpected = new int[n];
    int[] dayStored = new int[n];
    int[] dayGone = new int[n];
    long expected = 0;
    long have = 0;
    long missing = 0;
    long leading = 0;
    long lost = 0;
    long incomplete = 0;
    List<Share> shares = new ArrayList<>();
    List<BackfillRepository.Fill> fills = new ArrayList<>();
    for (CandleRepository.Target t : targets) {
      BitSet has = stored.getOrDefault(t.instrumentId(), new BitSet());
      BitSet part = partial.getOrDefault(t.instrumentId(), new BitSet());
      BitSet none = gone.getOrDefault(t.instrumentId(), new BitSet());
      LocalDate begins = first.get(t.instrumentId());
      List<LocalDate> wanted = new ArrayList<>();
      List<Range> ranges = new ArrayList<>();
      int shareMissing = 0;
      int shareLeading = 0;
      int shareGone = 0;
      int runStart = -1;
      for (int i = 0; i < n; i++) {
        boolean early = begins == null || sessions.get(i).isBefore(begins);
        boolean isMissing = false;
        if (has.get(i)) {
          dayStored[i]++;
          dayExpected[i]++;
          if (scope.includePartial() && part.get(i)) {
            wanted.add(sessions.get(i));
          }
        } else if (early) {
          shareLeading++;
          if (scope.includeLeading() && (!none.get(i) || scope.retryUnrecovered())) {
            wanted.add(sessions.get(i));
          }
        } else {
          dayExpected[i]++;
          if (none.get(i)) {
            shareGone++;
            dayGone[i]++;
          } else {
            shareMissing++;
            isMissing = true;
          }
          if (!none.get(i) || scope.retryUnrecovered()) {
            wanted.add(sessions.get(i));
          }
        }
        if (isMissing && runStart < 0) {
          runStart = i;
        }
        if (runStart >= 0 && (!isMissing || i == n - 1)) {
          int end = isMissing ? i : i - 1;
          ranges.add(new Range(sessions.get(runStart), sessions.get(end), end - runStart + 1));
          runStart = -1;
        }
      }
      expected += n - shareLeading;
      have += has.cardinality();
      missing += shareMissing;
      leading += shareLeading;
      lost += shareGone;
      incomplete += part.cardinality();
      if (shareMissing + shareLeading + shareGone > 0 || !part.isEmpty()) {
        shares.add(
            new Share(
                t.instrumentId(),
                t.tradingSymbol(),
                has.cardinality(),
                shareMissing,
                shareLeading,
                shareGone,
                part.cardinality(),
                begins,
                List.copyOf(ranges)));
      }
      if (!wanted.isEmpty()) {
        fills.add(new BackfillRepository.Fill(t, wanted));
      }
    }
    List<Day> days = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      days.add(
          new Day(
              sessions.get(i),
              calendar.isSpecialSession(sessions.get(i)),
              dayExpected[i],
              dayStored[i],
              dayExpected[i] - dayStored[i] - dayGone[i],
              dayGone[i]));
    }
    int withGaps = (int) shares.stream().filter(s -> s.missing() > 0).count();
    shares.sort(Comparator.comparingInt(Share::missing).reversed().thenComparing(Share::symbol));
    List<String> notes = new ArrayList<>();
    notes.add(
        "The share list is today's instrument master; whether a share was listed before its first"
            + " stored bar is not known.");
    if (minutes) {
      notes.add(
          "375 one-minute bars is the most a regular session can have. A minute without a trade has"
              + " no bar, so a partial session is not proof of missing data.");
      notes.add("Whether the provider adjusts minute history for splits is not verified.");
    }
    Coverage c =
        new Coverage(
            ingestion.providerName(),
            scope,
            minutes ? MINUTES_PER_SESSION : null,
            new Totals(
                targets.size(), n, expected, have, missing, leading, lost, incomplete, withGaps),
            days,
            List.copyOf(shares.subList(0, Math.min(MAX_LISTED, shares.size()))),
            shares.size() > MAX_LISTED,
            notes);
    return new Scan(c, fills);
  }

  private void check(Scope s) {
    if (s.interval() != Interval.DAY && s.interval() != Interval.MINUTE_1) {
      throw new IllegalArgumentException("Choose DAY or MINUTE_1.");
    }
    if (s.from() == null || s.to() == null || s.to().isBefore(s.from())) {
      throw new IllegalArgumentException("Give a from date that is not after the to date.");
    }
    if (!s.to().isBefore(today())) {
      throw new IllegalArgumentException(
          "The range must end before today; the daily job loads today's session.");
    }
    int max = s.interval() == Interval.DAY ? MAX_DAY_RANGE_DAYS : MAX_MINUTE_RANGE_DAYS;
    if (s.from().plusDays(max).isBefore(s.to())) {
      throw new IllegalArgumentException(
          "Look at most " + max + " days at a time for " + s.interval() + ".");
    }
    for (int y = s.from().getYear(); y <= s.to().getYear(); y++) {
      if (!calendar.covers(y)) {
        throw new CalendarNotCoveredException(y);
      }
    }
  }

  private List<CandleRepository.Target> targets(Scope s) {
    List<CandleRepository.Target> all = ingestion.universe(s.series(), 0);
    if (s.symbols().isEmpty()) {
      return all;
    }
    List<CandleRepository.Target> chosen =
        all.stream().filter(t -> s.symbols().contains(t.tradingSymbol())).toList();
    if (chosen.size() < s.symbols().size()) {
      var found = chosen.stream().map(CandleRepository.Target::tradingSymbol).toList();
      throw new IllegalArgumentException(
          "Not an active share in "
              + s.series()
              + ": "
              + s.symbols().stream().filter(x -> !found.contains(x)).toList());
    }
    return chosen;
  }

  private Map<Long, LocalDate> firstStored(Interval interval, String ids) {
    Map<Long, LocalDate> out = new HashMap<>();
    jdbc.sql(
            """
            select i.id, (select (c.ts at time zone 'Asia/Kolkata')::date from candle c
                          where c.instrument_id = i.id and c.bar_interval = :interval
                            and c.source = :source order by c.ts limit 1)
            from unnest(cast(string_to_array(:ids, ',') as bigint[])) as i(id)
            """)
        .param("interval", interval.name())
        .param("source", ingestion.providerName())
        .param("ids", ids)
        .query(rs -> {
          LocalDate d = rs.getObject(2, LocalDate.class);
          if (d != null) {
            out.put(rs.getLong(1), d);
          }
        });
    return out;
  }

  private Map<Long, BitSet> unrecovered(
      Interval interval, Map<LocalDate, Integer> index, String ids) {
    Map<Long, BitSet> out = new HashMap<>();
    jdbc.sql(
            """
            select distinct i.instrument_id, d.day from backfill_item i
            join backfill_request r on r.id = i.request_id
            cross join lateral unnest(i.unrecovered) as d(day)
            where i.unrecovered is not null and r.source = :source and r.bar_interval = :interval
              and i.instrument_id = any (cast(string_to_array(:ids, ',') as bigint[]))
            """)
        .param("source", ingestion.providerName())
        .param("interval", interval.name())
        .param("ids", ids)
        .query(rs -> {
          Integer i = index.get(rs.getObject(2, LocalDate.class));
          if (i != null) {
            out.computeIfAbsent(rs.getLong(1), k -> new BitSet()).set(i);
          }
        });
    return out;
  }

  // ---------------------------------------------------------------- plan and start

  public Plan plan(Scope scope) {
    return planned(scope).plan();
  }

  private record Planned(Plan plan, List<List<BackfillRepository.Fill>> parts) {}

  private Planned planned(Scope scope) {
    Scan scan = scan(scope);
    List<List<BackfillRepository.Fill>> parts = parts(scope.interval(), scan.fills());
    int calls = parts.stream().mapToInt(List::size).sum();
    List<PlannedRequest> requests =
        parts.stream()
            .map(p -> {
              var days = p.stream().flatMap(f -> f.wanted().stream()).sorted().toList();
              return new PlannedRequest(days.getFirst(), days.getLast(), p.size(), days.size());
            })
            .toList();
    List<String> blockers = new ArrayList<>();
    if (calls == 0) {
      long earlier = scan.coverage().totals().leading();
      blockers.add(
          earlier > 0 && !scope.includeLeading()
              ? "Nothing is missing after each share's first stored candle, but "
                  + earlier
                  + " earlier days have none. Include the days before the first candle to fill them."
              : "Nothing is missing in this scope.");
    }
    repository
        .openRequest(ingestion.providerName(), scope.interval())
        .ifPresent(r ->
            blockers.add("Backfill " + r.id() + " is still open for " + scope.interval() + "."));
    if (!ingestion.providerConfigured()) {
      blockers.add(
          "The server has no " + ingestion.providerName() + " token, so it cannot fetch history.");
    }
    if (!gate.enabled()) {
      blockers.add("External fetching is turned off on this server (restricted mode).");
    }
    if (!jobsEnabled) {
      blockers.add("Scheduled jobs are off on this server, so nothing would run the backfill.");
    }
    List<String> warnings = new ArrayList<>();
    Totals t = scan.coverage().totals();
    if (t.leading() > 0 && !scope.includeLeading()) {
      warnings.add(t.leading() + " sessions before a share's first stored bar are left out.");
    }
    if (t.unrecovered() > 0 && !scope.retryUnrecovered()) {
      warnings.add(
          t.unrecovered() + " sessions are left out: the provider had no bar for them before.");
    }
    // The job runs every 15 minutes in the six hours after midnight.
    int nights = (int) Math.ceil(calls / (24.0 * itemsPerRun));
    return new Planned(
        new Plan(
            scan.coverage(),
            requests,
            calls,
            nights,
            new Limits(
                60, 1600, bulkPercent, "00:00 to 06:00 IST, plus after 16:00 for the last session"),
            digest(scope, parts),
            blockers,
            warnings),
        parts);
  }

  /** Days: one request. Minutes: one per calendar month, newest first, one call per share each. */
  private static List<List<BackfillRepository.Fill>> parts(
      Interval interval, List<BackfillRepository.Fill> fills) {
    if (fills.isEmpty()) {
      return List.of();
    }
    if (interval == Interval.DAY) {
      return List.of(fills);
    }
    TreeMap<YearMonth, List<BackfillRepository.Fill>> months =
        new TreeMap<>(Comparator.reverseOrder());
    for (BackfillRepository.Fill f : fills) {
      f.wanted().stream()
          .collect(java.util.stream.Collectors.groupingBy(YearMonth::from))
          .forEach((m, days) ->
              months
                  .computeIfAbsent(m, k -> new ArrayList<>())
                  .add(new BackfillRepository.Fill(f.target(), days)));
    }
    return List.copyOf(months.values());
  }

  /**
   * Creates the requests of a plan the owner has seen.
   *
   * @throws IllegalStateException when the plan has blockers or stored data changed since
   */
  public List<BackfillService.Status> start(Scope scope, String digest, String by) {
    Planned p = planned(scope);
    if (!p.plan().digest().equals(digest)) {
      throw new IllegalStateException(
          "Stored data changed after this preview. Check a new preview and confirm again.");
    }
    if (!p.plan().blockers().isEmpty()) {
      throw new IllegalStateException(String.join(" ", p.plan().blockers()));
    }
    List<Long> ids =
        repository.createFills(
            ingestion.providerName(),
            scope.interval(),
            String.join(",", scope.series()),
            p.parts(),
            digest,
            by,
            clock.instant());
    for (long id : ids) {
      audit.record(
          by,
          "BACKFILL_STARTED",
          "BACKFILL",
          id,
          null,
          AuditLog.details("interval", scope.interval().name(), "digest", digest));
    }
    return ids.stream().map(id -> backfills.status(id).orElseThrow()).toList();
  }

  public void cancel(long id, String by) {
    backfills.cancel(id);
    audit.record(by, "BACKFILL_CANCELLED", "BACKFILL", id, null, Map.of());
  }

  /** Tries the failed or cancelled part of a request again. */
  public BackfillService.Status retry(long id, String by) {
    BackfillRepository.Request r = request(id);
    repository.reopen(r, clock.instant());
    audit.record(by, "BACKFILL_RETRIED", "BACKFILL", id, null, Map.of());
    return backfills.status(id).orElseThrow();
  }

  public Reconciliation reconcile(long id) {
    BackfillRepository.Request r = request(id);
    long[] n =
        jdbc.sql(
                """
                with wanted as (
                  select i.instrument_id, d.day, d.day = any (coalesce(i.unrecovered, '{}')) as gone
                  from backfill_item i cross join lateral unnest(i.wanted) as d(day)
                  where i.request_id = :id)
                select count(*), count(*) filter (where s.has), count(*) filter (where gone and not s.has)
                from wanted w cross join lateral (
                  select exists (select 1 from candle c
                    where c.instrument_id = w.instrument_id and c.bar_interval = :interval
                      and c.source = :source
                      and c.ts >= (w.day::timestamp at time zone 'Asia/Kolkata')
                      and c.ts < ((w.day + 1)::timestamp at time zone 'Asia/Kolkata')) as has) s
                """)
            .param("id", id)
            .param("interval", r.interval().name())
            .param("source", r.source())
            .query((rs, i) -> new long[] {rs.getLong(1), rs.getLong(2), rs.getLong(3)})
            .single();
    return new Reconciliation(
        id,
        r.mode(),
        r.status(),
        r.requestedBy(),
        n[0],
        n[1],
        n[2],
        n[0] - n[1] - n[2],
        repository.failedSymbols(id, 50));
  }

  private BackfillRepository.Request request(long id) {
    return repository.recentRequests(1000).stream()
        .filter(r -> r.id() == id)
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException("no backfill " + id));
  }

  private LocalDate today() {
    return LocalDate.ofInstant(clock.instant(), MarketZones.IST);
  }

  private static Timestamp start(LocalDate d) {
    return Timestamp.from(d.atStartOfDay(MarketZones.IST).toInstant());
  }

  private static String csv(long[] ids) {
    StringBuilder b = new StringBuilder();
    for (long id : ids) {
      b.append(b.isEmpty() ? "" : ",").append(id);
    }
    return b.toString();
  }

  private static String digest(Scope scope, List<List<BackfillRepository.Fill>> parts) {
    try {
      MessageDigest sha = MessageDigest.getInstance("SHA-256");
      sha.update(scope.toString().getBytes(StandardCharsets.UTF_8));
      for (var part : parts) {
        for (var f : part) {
          sha.update(
              ("|" + f.target().instrumentId() + f.wanted()).getBytes(StandardCharsets.UTF_8));
        }
      }
      return HexFormat.of().formatHex(sha.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
