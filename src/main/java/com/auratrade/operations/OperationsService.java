package com.auratrade.operations;

import com.auratrade.marketdata.CalendarCoverage;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.marketdata.UpstoxMarketDataFeedClient;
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
            backfillJob));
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
          "Job scheduler", Level.OFF, "schedules off in this process", "Run now still works.");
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
