package com.auratrade.regime;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.CandleSeriesReader.IndexHistory;
import com.auratrade.marketdata.CandleSeriesReader.RegimeBar;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.audit.AuditLog;
import com.auratrade.platform.jobs.ExecutionJobService;
import com.auratrade.platform.jobs.ExecutionJobService.Reporter;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.JobRunner;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Application service for coherent regime reads, append-only snapshots and preview-bound fills. */
public class RegimeSnapshotService implements AutoCloseable {
  public static final String JOB_NAME = "regime-snapshot";
  public static final String ADJUSTMENT = "ADJUSTED";
  public static final int MAX_FILL_SESSIONS = 2000;
  public static final int MAX_CATCH_UP = 5;
  private static final Logger alerts =
      LoggerFactory.getLogger("com.auratrade.platform.jobs.JobAlerts");
  private static final Duration PREVIEW_TTL = Duration.ofHours(24);

  public record MethodologyView(
      String id,
      String version,
      List<String> states,
      RegimeInputs inputs,
      String candleSource,
      String adjustment) {}

  public record Current(String status, RegimeSnapshotRepository.Snapshot snapshot, String reason) {}

  public record HistoryPage(List<RegimeSnapshotRepository.Snapshot> items, LocalDate nextAfter) {}

  public record FillRequest(UUID previewId, String previewHash, int confirmUnknownSessions) {}

  public record FillStarted(UUID executionId, String status) {}

  public static final class Busy extends RuntimeException {
    public Busy() {
      super("A regime snapshot or fill run already holds the shared lease.");
    }
  }

  public static final class PreviewStale extends RuntimeException {
    public PreviewStale() {
      super("The fill preview is stale; create a new preview before writing.");
    }
  }

  public static final class PreviewDrift extends RuntimeException {
    public PreviewDrift(LocalDate session) {
      super("Input changed after preview for " + session + "; no later sessions were written.");
    }
  }

  private record Calculation(
      RegimeMethodology methodology,
      RegimeData data,
      RegimeReading reading,
      String inputHash,
      java.time.Instant maxIngestedAt) {}

  private record SessionCalculation(LocalDate session, List<Calculation> calculations) {}

  private record StoredSession(List<Calculation> calculations, int inserted, int skipped) {}

  private record RangeCalculation(
      List<LocalDate> sessions,
      List<SessionCalculation> results,
      String previewHash,
      Map<String, Object> methodologyRefs,
      Map<String, Object> counts,
      int unknownCount) {}

  private final JdbcClient jdbc;
  private final CandleSeriesReader candles;
  private final MarketDataProvider provider;
  private final TradingCalendar calendar;
  private final RegimeMethodologies methodologies;
  private final RegimeSnapshotRepository repository;
  private final JobRunRepository runs;
  private final JobRunner runner;
  private final ExecutionJobService executions;
  private final AuditLog audit;
  private final Clock clock;
  private final Duration lease;
  private final TransactionTemplate repeatableRead;
  private final TransactionTemplate write;
  private final ScheduledExecutorService heartbeats =
      Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "regime-lease-heartbeat");
        t.setDaemon(true);
        return t;
      });
  private final Map<String, LeaseHeartbeat> activeHeartbeats = new ConcurrentHashMap<>();

  private final class LeaseHeartbeat {
    private boolean closed;
    private ScheduledFuture<?> future;

    synchronized void start(String owner) {
      long period = Math.max(1000, lease.toMillis() / 3);
      future =
          heartbeats.scheduleAtFixedRate(() -> beat(owner), period, period, TimeUnit.MILLISECONDS);
    }

    synchronized void beat(String owner) {
      if (closed) return;
      try {
        if (!runs.renew(JOB_NAME, owner, clock.instant(), lease))
          alerts.warn("{}: lease lost while a preview or fill was running", JOB_NAME);
      } catch (RuntimeException e) {
        alerts.warn("{}: lease heartbeat failed: {}", JOB_NAME, e.getMessage());
      }
    }

    synchronized void close() {
      closed = true;
      if (future != null) future.cancel(false);
    }
  }

  public RegimeSnapshotService(
      JdbcClient jdbc,
      CandleSeriesReader candles,
      MarketDataProvider provider,
      TradingCalendar calendar,
      RegimeMethodologies methodologies,
      RegimeSnapshotRepository repository,
      JobRunRepository runs,
      JobRunner runner,
      ExecutionJobService executions,
      AuditLog audit,
      Clock clock,
      PlatformTransactionManager transactions,
      Duration lease) {
    this.jdbc = jdbc;
    this.candles = candles;
    this.provider = provider;
    this.calendar = calendar;
    this.methodologies = methodologies;
    this.repository = repository;
    this.runs = runs;
    this.runner = runner;
    this.executions = executions;
    this.audit = audit;
    this.clock = clock;
    this.lease = lease;
    repeatableRead = new TransactionTemplate(transactions);
    repeatableRead.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    repeatableRead.setReadOnly(true);
    write = new TransactionTemplate(transactions);
  }

  public String canonicalSource() {
    return provider.name();
  }

  public List<MethodologyView> listMethodologies() {
    return methodologies.all().stream()
        .sorted(Comparator.comparing(RegimeMethodology::id))
        .map(m ->
            new MethodologyView(
                m.id(),
                m.version(),
                m.states().stream().sorted().toList(),
                m.inputs(),
                provider.name(),
                ADJUSTMENT))
        .toList();
  }

  public Current current(String id, String version, LocalDate session, String source) {
    requireCanonicalSource(source);
    RegimeMethodology method = methodologies.get(id, version);
    if (!calendar.covers(session.getYear())) {
      return new Current("NOT_COMPUTED", null, "calendar does not cover " + session.getYear());
    }
    if (!calendar.isTradingDay(session)) {
      throw new IllegalArgumentException("session is not an expected trading day: " + session);
    }
    Optional<RegimeSnapshotRepository.Snapshot> snapshot =
        repository.current(method.id(), method.version(), session, provider.name());
    if (snapshot.isEmpty())
      return new Current("NOT_COMPUTED", null, "no snapshot exists for " + session);
    return new Current(
        "UNKNOWN".equals(snapshot.get().state()) ? "UNKNOWN" : "EVALUATED", snapshot.get(), null);
  }

  /**
   * Operations Center signal: null only when both methodologies evaluated the latest EOD session.
   */
  public String readinessWarning() {
    Optional<LocalDate> latest = runs.lastCompletedWindowEnd("eod-candles");
    if (latest.isEmpty()) return "no completed EOD candle session is available";
    for (RegimeMethodology method : methodologies.all()) {
      Current current = current(method.id(), method.version(), latest.get(), provider.name());
      if (!"EVALUATED".equals(current.status())) {
        String reason =
            current.reason() != null
                ? current.reason()
                : current.snapshot() == null ? "no snapshot" : current.snapshot().unknownReason();
        String missing =
            current.snapshot() == null || current.snapshot().missingSessions().isEmpty()
                ? ""
                : "; missing sessions " + current.snapshot().missingSessions();
        return method.id()
            + "@"
            + method.version()
            + " is "
            + current.status()
            + ": "
            + reason
            + missing;
      }
    }
    return null;
  }

  public HistoryPage history(
      String id,
      String version,
      LocalDate from,
      LocalDate to,
      String source,
      int limit,
      LocalDate after) {
    requireCanonicalSource(source);
    RegimeMethodology method = methodologies.get(id, version);
    validateRange(from, to, 2000);
    if (limit < 1 || limit > 250)
      throw new IllegalArgumentException("limit must be between 1 and 250");
    List<RegimeSnapshotRepository.Snapshot> items =
        repository.history(
            method.id(), method.version(), from, to, provider.name(), after, limit + 1);
    boolean more = items.size() > limit;
    if (more) items = items.subList(0, limit);
    return new HistoryPage(items, more && !items.isEmpty() ? items.getLast().session() : null);
  }

  public List<RegimeSnapshotRepository.Snapshot> revisions(long id) {
    List<RegimeSnapshotRepository.Snapshot> items = repository.revisions(id);
    if (items.isEmpty()) throw new IllegalArgumentException("unknown regime snapshot " + id);
    return items;
  }

  private RangeCalculation previewData(LocalDate from, LocalDate to) {
    validateRange(from, to, MAX_FILL_SESSIONS);
    List<LocalDate> sessions = calendar.tradingDaysBetween(from, to);
    if (sessions.size() > MAX_FILL_SESSIONS)
      throw new IllegalArgumentException("fill preview exceeds 2,000 sessions");
    if (sessions.isEmpty())
      throw new IllegalArgumentException("fill range has no expected trading sessions");
    LocalDate eod =
        runs.lastCompletedWindowEnd("eod-candles")
            .orElseThrow(() -> new IllegalStateException("no completed eod-candles window exists"));
    if (to.isAfter(eod))
      throw new IllegalArgumentException(
          "fill range must end on or before EOD-completed session " + eod);
    return repeatableRead.execute(status -> calculateRange(sessions));
  }

  public RegimeSnapshotRepository.Preview createPreview(
      LocalDate from, LocalDate to, String actor) {
    String owner = "regime-preview-" + UUID.randomUUID();
    acquire(owner);
    try {
      RangeCalculation result = previewData(from, to);
      var p =
          new RegimeSnapshotRepository.Preview(
              UUID.randomUUID(),
              from,
              to,
              result.methodologyRefs(),
              result.counts(),
              result.previewHash(),
              actor,
              clock.instant(),
              clock.instant().plus(PREVIEW_TTL));
      write.executeWithoutResult(status -> {
        requireLease(owner);
        repository.insertPreview(p);
        audit.record(
            actor,
            "REGIME_FILL_PREVIEWED",
            "REGIME_FILL_PREVIEW",
            p.id(),
            null,
            AuditLog.details(
                "from",
                from,
                "to",
                to,
                "previewHash",
                p.previewHash(),
                "unknownReadings",
                result.unknownCount()));
      });
      return p;
    } finally {
      release(owner);
    }
  }

  /**
   * Reserves the shared lease before returning, so a concurrent fill gets an immediate conflict.
   */
  public FillStarted startFill(FillRequest request, String actor) {
    RegimeSnapshotRepository.Preview preview = repository.preview(request.previewId());
    if (preview == null || preview.expiresAt().isBefore(clock.instant()))
      throw new IllegalArgumentException("preview is missing or expired");
    if (!preview.createdBy().equals(actor))
      throw new IllegalArgumentException("preview belongs to another owner");
    if (!preview.previewHash().equals(request.previewHash()))
      throw new IllegalArgumentException("preview hash does not match");
    int expectedUnknown = ((Number) preview.counts().get("unknownReadings")).intValue();
    if (expectedUnknown != request.confirmUnknownSessions())
      throw new IllegalArgumentException("confirmUnknownSessions must equal " + expectedUnknown);
    String owner = "regime-fill-" + UUID.randomUUID();
    acquire(owner);
    try {
      RangeCalculation current = previewData(preview.from(), preview.to());
      if (!current.previewHash().equals(preview.previewHash())) throw new PreviewStale();
      audit.record(
          actor,
          "REGIME_FILL_STARTED",
          "REGIME_FILL_PREVIEW",
          preview.id(),
          null,
          AuditLog.details(
              "previewHash", preview.previewHash(), "from", preview.from(), "to", preview.to()));
      var job =
          executions.submit(
              "REGIME_FILL",
              "Regime snapshot history fill",
              List.of(new ExecutionJobService.StageDefinition("fill", "Store regime snapshots", 1)),
              reporter -> executeFill(preview, owner, actor, reporter));
      return new FillStarted(job.id(), job.status().name());
    } catch (RuntimeException e) {
      release(owner);
      throw e;
    }
  }

  private Map<String, Object> executeFill(
      RegimeSnapshotRepository.Preview preview, String owner, String actor, Reporter reporter) {
    int done = 0, skipped = 0, unknown = 0;
    reporter.stage(
        "fill",
        "Store regime snapshots",
        1,
        (int) preview.from().datesUntil(preview.to().plusDays(1)).count());
    try {
      RangeCalculation checked = previewData(preview.from(), preview.to());
      if (!checked.previewHash().equals(preview.previewHash())) throw new PreviewStale();
      int total = checked.sessions().size();
      for (LocalDate session : checked.sessions()) {
        reporter.checkCancelled();
        StoredSession stored = storeSession(session, owner, preview.id(), checked, true);
        skipped += stored.skipped();
        done += stored.inserted();
        unknown +=
            (int)
                stored.calculations().stream()
                    .filter(c -> "UNKNOWN".equals(c.reading().state()))
                    .count();
        reporter.progress(
            session.equals(checked.sessions().getLast())
                ? total
                : checked.sessions().indexOf(session) + 1,
            total,
            "Stored through " + session + "; UNKNOWN readings " + unknown);
      }
      Map<String, Object> result =
          Map.of(
              "sessions",
              checked.sessions().size(),
              "unknownReadings",
              unknown,
              "skipped",
              skipped,
              "previewId",
              preview.id(),
              "previewHash",
              preview.previewHash());
      audit.record(
          actor,
          "REGIME_FILL_FINISHED",
          "REGIME_FILL_PREVIEW",
          preview.id(),
          null,
          AuditLog.details(
              "previewHash",
              preview.previewHash(),
              "sessions",
              checked.sessions().size(),
              "unknownReadings",
              unknown,
              "skipped",
              skipped));
      return result;
    } catch (PreviewStale e) {
      audit.record(
          actor,
          "REGIME_FILL_STOPPED",
          "REGIME_FILL_PREVIEW",
          preview.id(),
          null,
          AuditLog.details("reason", "REGIME_PREVIEW_STALE", "previewHash", preview.previewHash()));
      throw e;
    } catch (PreviewDrift e) {
      audit.record(
          actor,
          "REGIME_FILL_STOPPED",
          "REGIME_FILL_PREVIEW",
          preview.id(),
          null,
          AuditLog.details(
              "reason",
              "STOPPED_PREVIEW_DRIFT",
              "message",
              e.getMessage(),
              "sessionsWritten",
              done + skipped));
      throw e;
    } catch (RuntimeException e) {
      audit.record(
          actor,
          "REGIME_FILL_STOPPED",
          "REGIME_FILL_PREVIEW",
          preview.id(),
          null,
          AuditLog.details(
              "reason",
              e.getClass().getSimpleName(),
              "message",
              e.getMessage(),
              "sessionsWritten",
              done + skipped));
      throw e;
    } finally {
      release(owner);
    }
  }

  public int executeScheduledSession(LocalDate session) {
    return (int)
        storeSession(session, runner.owner(), null, null, false).calculations().stream()
            .filter(c -> "UNKNOWN".equals(c.reading().state()))
            .count();
  }

  /** The current-session job has its own run cursor, but uses the same fenced writer lease. */
  public int executeCurrentSession(LocalDate session) {
    String owner = "regime-current-" + UUID.randomUUID();
    acquire(owner);
    try {
      return (int)
          storeSession(session, owner, null, null, false).calculations().stream()
              .filter(c -> "UNKNOWN".equals(c.reading().state()))
              .count();
    } finally {
      release(owner);
    }
  }

  private StoredSession storeSession(
      LocalDate session,
      String owner,
      UUID previewId,
      RangeCalculation expected,
      boolean enforcePreview) {
    // PostgreSQL forbids nextval() in a read-only transaction. Allocate the watermark first; the
    // shared lease serializes every regime writer, so values still order the subsequent snapshots.
    long readSeq =
        write.execute(
            status -> jdbc.sql("select nextval('regime_read_seq')").query(Long.class).single());
    SessionCalculation current = repeatableRead.execute(status -> calculateSession(session));
    if (enforcePreview) {
      SessionCalculation planned =
          expected.results().stream()
              .filter(x -> x.session().equals(session))
              .findFirst()
              .orElseThrow();
      if (!sameInputs(planned, current)) throw new PreviewDrift(session);
    }
    return write.execute(status -> {
      requireLease(owner);
      int inserted = 0, skipped = 0;
      for (Calculation c : current.calculations()) {
        var row =
            new RegimeSnapshotRepository.Insert(
                c.methodology().id(),
                c.methodology().version(),
                c.data().instrumentId(),
                c.data().indexSymbol(),
                provider.name(),
                ADJUSTMENT,
                session,
                c.reading(),
                readSeq,
                c.maxIngestedAt(),
                c.inputHash(),
                null,
                previewId,
                clock.instant());
        String oldHash = repository.currentHash(row);
        if (c.inputHash().equals(oldHash)) {
          skipped++;
          continue;
        }
        Long prior = repository.currentId(row);
        row =
            new RegimeSnapshotRepository.Insert(
                row.methodology(),
                row.version(),
                row.instrumentId(),
                row.symbol(),
                row.candleSource(),
                row.adjustment(),
                row.session(),
                row.reading(),
                row.readSeq(),
                row.maxBarIngestedAt(),
                row.inputHash(),
                prior,
                row.fillPreviewId(),
                row.computedAt());
        repository.insert(row);
        inserted++;
      }
      return new StoredSession(current.calculations(), inserted, skipped);
    });
  }

  private boolean sameInputs(SessionCalculation planned, SessionCalculation current) {
    Map<String, Calculation> a =
        planned.calculations().stream()
            .collect(
                Collectors.toMap(
                    c -> RegimeMethodologies.key(c.methodology().id(), c.methodology().version()),
                    c -> c));
    Map<String, Calculation> b =
        current.calculations().stream()
            .collect(
                Collectors.toMap(
                    c -> RegimeMethodologies.key(c.methodology().id(), c.methodology().version()),
                    c -> c));
    return a.keySet().equals(b.keySet())
        && a.entrySet().stream()
            .allMatch(e ->
                e.getValue().inputHash().equals(b.get(e.getKey()).inputHash())
                    && e.getValue().reading().state().equals(b.get(e.getKey()).reading().state())
                    && e.getValue()
                        .reading()
                        .missingSessions()
                        .equals(b.get(e.getKey()).reading().missingSessions()));
  }

  private RangeCalculation calculateRange(List<LocalDate> sessions) {
    List<SessionCalculation> calculated = sessions.stream().map(this::calculateSession).toList();
    int unknown =
        (int)
            calculated.stream()
                .flatMap(x -> x.calculations().stream())
                .filter(x -> "UNKNOWN".equals(x.reading().state()))
                .count();
    Map<String, Object> perMethod = new LinkedHashMap<>();
    for (RegimeMethodology method : methodologies.all()) {
      List<Calculation> items =
          calculated.stream()
              .flatMap(x -> x.calculations().stream())
              .filter(x -> x.methodology().id().equals(method.id()))
              .toList();
      List<LocalDate> missing =
          items.stream()
              .flatMap(x -> x.reading().missingSessions().stream())
              .distinct()
              .sorted()
              .toList();
      long unknownCount = items.stream().filter(x -> "UNKNOWN".equals(x.reading().state())).count();
      perMethod.put(
          RegimeMethodologies.key(method.id(), method.version()),
          Map.of(
              "evaluated",
              items.size() - unknownCount,
              "unknown",
              unknownCount,
              "missingSessions",
              missing));
    }
    StringBuilder canonical =
        new StringBuilder("regime-fill-preview-v1\nfrom=")
            .append(sessions.getFirst())
            .append("\nto=")
            .append(sessions.getLast())
            .append('\n');
    calculated.stream()
        .flatMap(x -> x.calculations().stream())
        .sorted(
            Comparator.comparing((Calculation x) -> x.data().asOf())
                .thenComparing(x -> x.methodology().id())
                .thenComparing(x -> x.methodology().version()))
        .forEach(x ->
            canonical
                .append(x.data().asOf())
                .append('|')
                .append(x.methodology().id())
                .append('@')
                .append(x.methodology().version())
                .append('|')
                .append(x.inputHash())
                .append('|')
                .append(x.reading().state())
                .append('|')
                .append(x.reading().missingSessions())
                .append('\n'));
    String hash = RegimeInputHash.digest(canonical.toString());
    Map<String, Object> refs =
        methodologies.all().stream()
            .collect(
                Collectors.toMap(
                    m -> RegimeMethodologies.key(m.id(), m.version()),
                    m -> Map.of("candleSource", provider.name(), "adjustment", ADJUSTMENT)));
    Map<String, Object> counts =
        Map.of("sessions", sessions.size(), "unknownReadings", unknown, "methodologies", perMethod);
    return new RangeCalculation(sessions, calculated, hash, refs, counts, unknown);
  }

  private SessionCalculation calculateSession(LocalDate session) {
    if (!calendar.isTradingDay(session))
      throw new IllegalArgumentException("not a trading session: " + session);
    int maxBars =
        methodologies.all().stream().mapToInt(m -> m.inputs().maxBars()).max().orElseThrow();
    LocalDate earliest = RegimeLookback.coveredWindow(calendar, session, maxBars).start();
    IndexHistory history =
        candles
            .regimeIndex(provider.name(), "NIFTY", earliest, session)
            .orElseThrow(() -> new IllegalStateException("NSE INDEX NIFTY instrument is missing"));
    List<Calculation> results = new ArrayList<>();
    for (RegimeMethodology method : methodologies.all()) {
      var window = RegimeLookback.coveredWindow(calendar, session, method.inputs().maxBars());
      LocalDate windowStart = window.startFor(history.firstDate());
      Integer missingCalendarYear = window.requiredMissingYear(history.firstDate());
      List<LocalDate> expected = calendar.tradingDaysBetween(windowStart, session);
      List<RegimeBar> bars =
          history.bars().stream()
              .filter(b ->
                  !b.candle().tradingDate().isBefore(windowStart)
                      && !b.candle().tradingDate().isAfter(session))
              .toList();
      Map<LocalDate, RegimeBar> byDate =
          bars.stream()
              .collect(Collectors.toMap(b -> b.candle().tradingDate(), b -> b, (a, b) -> b));
      List<LocalDate> missing = expected.stream().filter(d -> !byDate.containsKey(d)).toList();
      List<Candle> series =
          expected.stream()
              .map(byDate::get)
              .filter(java.util.Objects::nonNull)
              .map(RegimeBar::candle)
              .toList();
      RegimeData data =
          new RegimeData(
              history.instrumentId(),
              history.symbol(),
              provider.name(),
              ADJUSTMENT,
              session,
              expected,
              series,
              missing);
      RegimeReading reading = method.read(data);
      List<RegimeBar> barsUsed =
          bars.stream().filter(b -> expected.contains(b.candle().tradingDate())).toList();
      java.time.Instant maxIngested =
          barsUsed.stream().map(RegimeBar::ingestedAt).max(Comparator.naturalOrder()).orElse(null);
      String hash = RegimeInputHash.calculate(method, data, history.segment(), barsUsed);
      if (missingCalendarYear != null) {
        reading =
            new RegimeReading(
                "UNKNOWN",
                "Trading calendar not covered for " + missingCalendarYear,
                null,
                "UNCALIBRATED",
                reading.barsUsed(),
                reading.dataAsOf(),
                false,
                reading.missingSessions(),
                Map.of(
                    "missingCalendarYear",
                    missingCalendarYear,
                    "expectedSessions",
                    expected.size()));
        // Distinguish calendar-blocked readings from complete shorter windows with identical bars.
        hash = RegimeInputHash.digest(hash + "\nmissing_calendar_year=" + missingCalendarYear);
      }
      results.add(new Calculation(method, data, reading, hash, maxIngested));
    }
    return new SessionCalculation(session, List.copyOf(results));
  }

  private void validateRange(LocalDate from, LocalDate to, int maxSessions) {
    if (from == null || to == null || to.isBefore(from))
      throw new IllegalArgumentException("invalid date range");
    if (from.datesUntil(to.plusDays(1)).count() > 3650)
      throw new IllegalArgumentException("date range is too large");
    List<LocalDate> dates = calendar.tradingDaysBetween(from, to);
    if (dates.size() > maxSessions)
      throw new IllegalArgumentException(
          "date range exceeds " + maxSessions + " expected sessions");
  }

  private void requireCanonicalSource(String source) {
    if (source != null && !source.isBlank() && !provider.name().equalsIgnoreCase(source))
      throw new IllegalArgumentException(
          "candle source must be the configured provider " + provider.name());
  }

  private void acquire(String owner) {
    if (!runs.tryLock(JOB_NAME, owner, clock.instant(), lease)) throw new Busy();
    LeaseHeartbeat heartbeat = new LeaseHeartbeat();
    activeHeartbeats.put(owner, heartbeat);
    heartbeat.start(owner);
  }

  private void requireLease(String owner) {
    if (!runs.renew(JOB_NAME, owner, clock.instant(), lease))
      throw new IllegalStateException("regime snapshot lease lost; write fenced");
  }

  private void release(String owner) {
    LeaseHeartbeat heartbeat = activeHeartbeats.remove(owner);
    if (heartbeat != null) heartbeat.close();
    runs.unlock(JOB_NAME, owner, clock.instant());
  }

  @Override
  public void close() {
    heartbeats.shutdownNow();
  }
}
