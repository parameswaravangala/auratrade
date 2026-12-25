package com.auratrade.operations;

import com.auratrade.marketdata.CalendarCoverage;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.marketdata.UpstoxMarketDataFeedClient;
import com.auratrade.news.FeedMonitoring;
import com.auratrade.operations.OperationsOverview.Alert;
import com.auratrade.operations.OperationsOverview.Check;
import com.auratrade.operations.OperationsOverview.Level;
import com.auratrade.operations.OperationsOverview.Service;
import com.auratrade.regime.RegimeSnapshotService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Gathers the Operations Center's inputs (ADR 0082): the jobs dashboard, today's runs, a few
 * service probes and the sampled resources, then lets {@link OperationsCalculator} build the read
 * model. Read-only: nothing here starts, stops or changes anything.
 */
public class OperationsService {

  static final int RUNS_TODAY = 500;
  static final Duration OLLAMA_TIMEOUT = Duration.ofMillis(800);
  static final Duration OLLAMA_CACHE = Duration.ofSeconds(30);
  static final Duration COVERAGE_CACHE = Duration.ofHours(1);

  private final JobsDashboardService jobs;
  private final JobsDashboardRepository repository;
  private final JdbcClient jdbc;
  private final TradingCalendar calendar;
  private final RegimeSnapshotService regimes;
  private final UpstoxMarketDataFeedClient liveFeed;
  private final ResourceSampler sampler;
  private final String ollamaUrl;
  private final Clock clock;
  private final String backfillJob;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(OLLAMA_TIMEOUT).build();

  private Service ollamaCached;
  private Instant ollamaAt;
  private HistoricalCoverage coverage;

  OperationsService(
      JobsDashboardService jobs,
      JobsDashboardRepository repository,
      JdbcClient jdbc,
      TradingCalendar calendar,
      RegimeSnapshotService regimes,
      UpstoxMarketDataFeedClient liveFeed,
      ResourceSampler sampler,
      String ollamaUrl,
      Clock clock,
      String backfillJob) {
    this.jobs = jobs;
    this.repository = repository;
    this.jdbc = jdbc;
    this.calendar = calendar;
    this.regimes = regimes;
    this.liveFeed = liveFeed;
    this.sampler = sampler;
    this.ollamaUrl = ollamaUrl;
    this.clock = clock;
    this.backfillJob = backfillJob;
  }

  public OperationsOverview overview() {
    Instant now = clock.instant();
    JobsDashboard dashboard = jobs.dashboard();
    Instant midnight =
        now.atZone(JobsDashboardService.IST)
            .toLocalDate()
            .atStartOfDay(JobsDashboardService.IST)
            .toInstant();
    CalendarCoverage coverage = CalendarCoverage.of(calendar, now);

    List<Service> services = new ArrayList<>();
    List<Check> checks = new ArrayList<>();
    Service db = database();
    services.add(db);
    checks.add(new Check("Database", db.level(), db.state()));
    String regimeWarning = regimes.readinessWarning();
    checks.add(
        regimeWarning == null
            ? new Check("Regime snapshots", Level.OK, "latest completed EOD session is evaluated")
            : new Check("Regime snapshots", Level.WARN, regimeWarning));
    services.add(scheduler(dashboard));
    services.add(liveFeed());
    Service llm = ollama(now);
    services.add(llm);
    checks.add(
        new Check(
            "Local LLM (Ollama)",
            llm.level() == Level.FAIL ? Level.WARN : llm.level(),
            llm.state()));
    services.add(calendarService(coverage));
    services.add(backfillQueue(dashboard));
    List<Alert> sources = sourceAlerts();
    checks.add(
        sources.isEmpty()
            ? new Check("News and data sources", Level.OK, "no source that is on is failing")
            : new Check("News and data sources", Level.WARN, sources.size() + " not answering"));

    return OperationsCalculator.build(
        new OperationsCalculator.Inputs(
            now,
            JobsDashboardService.IST,
            dashboard,
            repository.runsSince(midnight, RUNS_TODAY),
            services,
            checks,
            sampler.resources(),
            calendarWarning(coverage),
            backfillJob,
            sources));
  }

  /**
   * Sources that are on, whose last try failed and that brought nothing for two of their intervals:
   * one missed answer is not worth a warning.
   */
  private List<Alert> sourceAlerts() {
    return jdbc.sql(
            """
            select feed_id, last_attempt, last_outcome = 'RATE_LIMITED' as limited
            from intelligence_feed_monitor
            where enabled and last_attempt is not null and last_outcome <> 'OK'
              and not (last_outcome = 'RUNNING' and lease_until > now())
              and (last_success is null
                   or last_success < now() - 2 * make_interval(mins => interval_minutes))
            order by feed_id
            """)
        .query((rs, row) ->
            new Alert(
                Level.WARN,
                FeedMonitoring.title(rs.getString("feed_id")) + " is not answering",
                rs.getBoolean("limited")
                    ? "The site says it gets too many requests. AuraTrade waits and tries again."
                    : "The last try brought no usable answer. AuraTrade tries again by itself.",
                "sources",
                rs.getTimestamp("last_attempt").toInstant()))
        .list();
  }

  public record AnnualCoverage(
      int year,
      Integer expectedSessions,
      int observedSessions,
      int missingSessions,
      int unexpectedDates,
      long candleRows,
      long confirmedRows,
      long instruments,
      String status) {}

  public record HistoricalCoverage(
      Instant generatedAt, String source, String basis, List<AnnualCoverage> years) {}

  /**
   * Development-period observation coverage, not historical security eligibility. Separate from the
   * frequently polled overview so the aggregate is only queried on explicit request.
   */
  /** Old years rarely change and counting them takes seconds, so the answer is kept for an hour. */
  public synchronized HistoricalCoverage historicalCoverage() {
    HistoricalCoverage c = coverage;
    if (c == null || !clock.instant().isBefore(c.generatedAt().plus(COVERAGE_CACHE))) {
      c = countCoverage();
      coverage = c;
    }
    return c;
  }

  HistoricalCoverage countCoverage() {
    var rows = new ArrayList<AnnualCoverage>();
    for (int year = 2014; year <= 2019; year++) {
      var from = java.time.LocalDate.of(year, 1, 1);
      var to = from.plusYears(1);
      var dates =
          jdbc.sql(
                  """
                  select (c.ts at time zone 'Asia/Kolkata')::date as day
                  from candle c join instrument_live i on i.id = c.instrument_id
                  where c.bar_interval = 'DAY' and c.source = 'UPSTOX'
                    and i.exchange = 'NSE' and i.series = 'EQ'
                    and c.ts >= :from and c.ts < :to
                  group by day
                  """)
              .param(
                  "from",
                  java.sql.Timestamp.from(from.atStartOfDay(JobsDashboardService.IST).toInstant()))
              .param(
                  "to",
                  java.sql.Timestamp.from(to.atStartOfDay(JobsDashboardService.IST).toInstant()))
              .query(java.time.LocalDate.class)
              .list();
      var counts =
          jdbc.sql(
                  """
                  select count(*), count(c.history_confirmed_at), count(distinct c.instrument_id)
                  from candle c join instrument_live i on i.id = c.instrument_id
                  where c.bar_interval = 'DAY' and c.source = 'UPSTOX'
                    and i.exchange = 'NSE' and i.series = 'EQ'
                    and c.ts >= :from and c.ts < :to
                  """)
              .param(
                  "from",
                  java.sql.Timestamp.from(from.atStartOfDay(JobsDashboardService.IST).toInstant()))
              .param(
                  "to",
                  java.sql.Timestamp.from(to.atStartOfDay(JobsDashboardService.IST).toInstant()))
              .query((rs, n) -> new long[] {rs.getLong(1), rs.getLong(2), rs.getLong(3)})
              .single();
      if (!calendar.covers(year)) {
        rows.add(
            new AnnualCoverage(
                year,
                null,
                dates.size(),
                0,
                0,
                counts[0],
                counts[1],
                counts[2],
                "CALENDAR_UNVERIFIED"));
        continue;
      }
      var expected = new java.util.HashSet<>(calendar.tradingDaysBetween(from, to.minusDays(1)));
      int observed = (int) dates.stream().filter(expected::contains).count();
      rows.add(
          new AnnualCoverage(
              year,
              expected.size(),
              observed,
              expected.size() - observed,
              dates.size() - observed,
              counts[0],
              counts[1],
              counts[2],
              "HISTORICAL_ELIGIBILITY_UNVERIFIED"));
    }
    return new HistoricalCoverage(
        clock.instant(),
        "UPSTOX",
        "NSE EQ rows mapped by current instrument metadata; observed exchange dates are not per-security completeness or research certification.",
        List.copyOf(rows));
  }

  static String calendarWarning(CalendarCoverage c) {
    if (!c.todayCovered()) {
      return "does not cover " + c.today().getYear() + "; date-based jobs fail closed";
    }
    if (!c.nextYearCovered()) {
      return "does not cover "
          + (c.today().getYear() + 1)
          + " yet; jobs will fail closed from 1 January";
    }
    return null;
  }

  private Service database() {
    long start = System.nanoTime();
    try {
      jdbc.sql("select 1").query(Integer.class).single();
      long ms = Duration.ofNanos(System.nanoTime() - start).toMillis();
      return new Service("PostgreSQL", Level.OK, "reachable · " + ms + " ms", null);
    } catch (RuntimeException e) {
      return new Service("PostgreSQL", Level.FAIL, "not reachable", e.getClass().getSimpleName());
    }
  }

  private static Service scheduler(JobsDashboard d) {
    if (!d.schedulesEnabled()) {
      return new Service(
          "Job scheduler", Level.OFF, "schedules off in this process", "Run now is refused.");
    }
    long held = d.jobs().stream().filter(j -> j.lock() != null && j.lock().held()).count();
    return new Service(
        "Job scheduler",
        Level.OK,
        "schedules on",
        held == 0 ? "no lock held" : held + " job lock" + (held == 1 ? "" : "s") + " held");
  }

  private Service liveFeed() {
    try {
      var s = liveFeed.status();
      if (!s.enabled()) {
        return new Service("Upstox live feed", Level.OFF, "off in this process", null);
      }
      if ("SWITCHED_OFF".equals(s.state())) {
        return new Service(
            "Upstox live feed", Level.OFF, "turned off by the owner", "Turn it on under Data.");
      }
      if (s.connected()) {
        return new Service(
            "Upstox live feed",
            Level.OK,
            "connected · " + s.activeSubscriptions() + " subscriptions",
            s.ticksLastMinute() + " ticks in the last minute");
      }
      boolean marketHours = isMarketHours();
      return new Service(
          "Upstox live feed",
          marketHours ? Level.WARN : Level.INFO,
          s.connecting() ? "connecting" : "not connected",
          marketHours ? "market is open" : "outside market hours");
    } catch (RuntimeException e) {
      return new Service("Upstox live feed", Level.WARN, "status unavailable", null);
    }
  }

  private boolean isMarketHours() {
    var ist = clock.instant().atZone(JobsDashboardService.IST);
    try {
      return calendar.isTradingDay(ist.toLocalDate())
          && !ist.toLocalTime().isBefore(TradingCalendar.SESSION_OPEN)
          && ist.toLocalTime().isBefore(TradingCalendar.SESSION_CLOSE.plusMinutes(1));
    } catch (RuntimeException e) {
      return false;
    }
  }

  /** Ollama answers GET /api/version; cached briefly so the page's polling stays cheap. */
  synchronized Service ollama(Instant now) {
    if (ollamaCached != null && ollamaAt.plus(OLLAMA_CACHE).isAfter(now)) {
      return ollamaCached;
    }
    Service s;
    try {
      HttpResponse<String> r =
          http.send(
              HttpRequest.newBuilder(URI.create(ollamaUrl.replaceAll("/+$", "") + "/api/version"))
                  .timeout(OLLAMA_TIMEOUT)
                  .GET()
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      s =
          r.statusCode() == 200
              ? new Service("Ollama (local LLM)", Level.OK, "reachable", trimVersion(r.body()))
              : new Service(
                  "Ollama (local LLM)", Level.WARN, "answered HTTP " + r.statusCode(), null);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      s = new Service("Ollama (local LLM)", Level.WARN, "not reachable", null);
    } catch (Exception e) {
      s =
          new Service(
              "Ollama (local LLM)",
              Level.WARN,
              "not reachable",
              "copilot answers are unavailable until it runs");
    }
    ollamaCached = s;
    ollamaAt = now;
    return s;
  }

  private static String trimVersion(String body) {
    var m = java.util.regex.Pattern.compile("\"version\"\\s*:\\s*\"([^\"]{1,40})\"").matcher(body);
    return m.find() ? "version " + m.group(1) : null;
  }

  private static Service calendarService(CalendarCoverage c) {
    String last = c.lastDate() == null ? "nothing" : "through " + c.lastDate();
    String warning = calendarWarning(c);
    return new Service("Trading calendar", warning == null ? Level.OK : Level.WARN, last, warning);
  }

  private static Service backfillQueue(JobsDashboard d) {
    int open = d.backfills().open().size();
    if (open == 0) {
      return new Service("History backfill", Level.OK, "nothing open", null);
    }
    var o = d.backfills().overall();
    String pct = o.percent() == null ? "" : String.format(" · %.1f%%", o.percent());
    return new Service(
        "History backfill",
        Level.INFO,
        open + " open" + pct,
        Math.round(d.backfills().itemsPerHour()) + " items in the last hour");
  }
}
