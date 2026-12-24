package com.auratrade.intelligence;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.jobs.JobRunRepository;
import com.auratrade.platform.jobs.JobRunner;
import com.auratrade.platform.time.MarketZones;
import com.auratrade.strategy.Cadence;
import com.auratrade.strategy.ConditionResult;
import com.auratrade.strategy.DataRequirement;
import com.auratrade.strategy.EvaluationStatus;
import com.auratrade.strategy.Outcome;
import com.auratrade.strategy.Parameters;
import com.auratrade.strategy.RegimePolicy;
import com.auratrade.strategy.Strategy;
import com.auratrade.strategy.StrategyContext;
import com.auratrade.strategy.StrategyDescriptor;
import com.auratrade.strategy.StrategyEvaluation;
import com.auratrade.strategy.StrategyEvaluator;
import com.auratrade.strategy.StrategyRegistry;
import com.auratrade.strategy.StrategyVersion;
import com.auratrade.strategy.Timeframe;
import com.auratrade.strategy.TradePlan;
import com.auratrade.strategy.UniverseScope;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Runs registered EOD strategies atomically per strategy and stores every frozen-universe outcome.
 */
public final class StrategyRunService {

  private static final Logger log = LoggerFactory.getLogger(StrategyRunService.class);
  private static final BigDecimal COVERAGE_THRESHOLD = new BigDecimal("90.00");

  /** Coverage is judged over the shares listed on NSE long enough for the check (ADR 0093). */
  private static final String COVERAGE_RULE = "LISTED_LONG_ENOUGH_V1";

  private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2);

  public record Summary(int completed, int partial, int failedClosed, int failures, String detail) {
    public boolean hasCommittedRuns() {
      return completed + partial + failedClosed > 0;
    }
  }

  private record PinnedSnapshot(
      Long id,
      Long readSeq,
      String state,
      boolean complete,
      LocalDate session,
      String unknownReason) {}

  private final StrategyRegistry registry;
  private final CandleSeriesReader candles;
  private final MarketDataProvider provider;
  private final StrategyUniverseRepository universes;
  private final StrategyRunRepository runs;
  private final JdbcClient jdbc;
  private final TradingCalendar calendar;
  private final JobRunRepository jobRuns;
  private final JobRunner jobRunner;
  private final TransactionTemplate snapshotTransaction;
  private final ObjectMapper json;
  private final Clock clock;
  private final List<String> series;
  private final String benchmarkSymbol;
  private final String appVersion;

  public StrategyRunService(
      StrategyRegistry registry,
      CandleSeriesReader candles,
      MarketDataProvider provider,
      StrategyUniverseRepository universes,
      StrategyRunRepository runs,
      JdbcClient jdbc,
      TradingCalendar calendar,
      JobRunRepository jobRuns,
      JobRunner jobRunner,
      TransactionTemplate snapshotTransaction,
      ObjectMapper json,
      Clock clock,
      List<String> series,
      String benchmarkSymbol,
      String appVersion) {
    this.registry = registry;
    this.candles = candles;
    this.provider = provider;
    this.universes = universes;
    this.runs = runs;
    this.jdbc = jdbc;
    this.calendar = calendar;
    this.jobRuns = jobRuns;
    this.jobRunner = jobRunner;
    this.snapshotTransaction = snapshotTransaction;
    this.json = json;
    this.clock = clock;
    this.series = List.copyOf(series);
    this.benchmarkSymbol = benchmarkSymbol;
    this.appVersion = appVersion;
  }

  /** Persists each EOD strategy in its own repeatable-read transaction. */
  public Summary run(LocalDate session) {
    int completed = 0, partial = 0, failedClosed = 0, failures = 0;
    List<String> details = new ArrayList<>();
    List<Strategy> strategies = eodStrategies();
    if (strategies.isEmpty()) {
      throw new IllegalStateException("no daily EOD strategy is registered");
    }
    for (Strategy strategy : strategies) {
      StrategyVersion version = StrategyVersion.defaults(strategy, strategy.version());
      try {
        StrategyRunRepository.RunRow run =
            snapshotTransaction.execute(tx -> runOne(strategy, version, session));
        if (run == null) throw new IllegalStateException("strategy transaction returned no run");
        switch (run.status()) {
          case "COMPLETED" -> completed++;
          case "PARTIAL" -> partial++;
          case "FAILED_CLOSED" -> failedClosed++;
          default ->
              throw new IllegalStateException(
                  "unknown terminal strategy run status " + run.status());
        }
        details.add(
            strategy.id()
                + "="
                + run.status()
                + " ("
                + run.coveredCount()
                + "/"
                + run.evaluationCount()
                + ", "
                + run.coveragePct()
                + "%"
                + (run.tooNewCount() == 0 ? "" : "; " + run.tooNewCount() + " too new to NSE")
                + ")");
      } catch (RuntimeException failure) {
        // Infrastructure failures roll back only this strategy's transaction; preserve peer runs
        // and report the failure through the enclosing JobRunner outcome.
        log.error(
            "Stored strategy run failed for {}@{} on {}",
            strategy.id(),
            strategy.version(),
            session,
            failure);
        failures++;
        details.add(
            strategy.id() + "=" + failure.getClass().getSimpleName() + ": " + concise(failure));
      }
    }
    return new Summary(completed, partial, failedClosed, failures, String.join("; ", details));
  }

  /**
   * True when at least one currently registered daily strategy has no completed run for the session
   * and could still get one. Once a newer list of shares has replaced the session's own (the
   * morning refresh), another run can only fail closed, and it would hide the stored result.
   */
  public boolean hasMissingStrategyRuns(LocalDate session) {
    return eodStrategies().stream()
        .filter(s -> !universes.replacedAfter(s.descriptor().defaultUniverse(), session))
        .anyMatch(strategy -> !runs.latestRunCompleted(strategy.id(), strategy.version(), session));
  }

  private List<Strategy> eodStrategies() {
    return registry.all().stream()
        .filter(s -> s.descriptor().cadence() == Cadence.EOD)
        .filter(s -> s.descriptor().timeframe() == Timeframe.DAY)
        .sorted(Comparator.comparing(Strategy::id).thenComparing(Strategy::version))
        .toList();
  }

  private StrategyRunRepository.RunRow runOne(
      Strategy strategy, StrategyVersion version, LocalDate session) {
    Instant startedAt = clock.instant();
    Map<String, Object> canonicalDescriptor = canonicalDescriptor(strategy.descriptor());
    String descriptorJson = writeJson(canonicalDescriptor);
    String parametersJson = writeJson(stringParameters(version.parameters()));
    runs.ensureVersion(
        strategy.id(),
        strategy.version(),
        strategy.name(),
        strategy.description(),
        descriptorJson,
        parametersJson,
        startedAt);

    StrategyDescriptor descriptor = strategy.descriptor();
    StrategyUniverseRepository.Snapshot universe =
        universes.load(descriptor.defaultUniverse(), series, session);
    long readSeq =
        jdbc.sql("select coalesce(max(read_seq), 0) from regime_snapshot")
            .query(Long.class)
            .single();
    List<Long> regimeIds = new ArrayList<>();
    String globalFailureCode = null;
    String globalFailureDetail = null;
    if (!universe.available()) {
      boolean afterSession =
          universe.snapshotDate() != null && universe.snapshotDate().isAfter(session);
      boolean staleSnapshot =
          descriptor.defaultUniverse() == UniverseScope.NIFTY500
              && universe.snapshotDate() != null
              && universe.snapshotDate().isBefore(session);
      globalFailureCode =
          afterSession
              ? "UNIVERSE_SNAPSHOT_AFTER_SESSION"
              : staleSnapshot ? "UNIVERSE_SNAPSHOT_STALE" : "UNIVERSE_UNAVAILABLE";
      globalFailureDetail =
          afterSession
              ? "The "
                  + descriptor.defaultUniverse()
                  + " membership snapshot is dated "
                  + universe.snapshotDate()
                  + ", after EOD session "
                  + session
                  + "; future membership is not used."
              : staleSnapshot
                  ? "The NIFTY500 membership snapshot is dated "
                      + universe.snapshotDate()
                      + ", before EOD session "
                      + session
                      + "; stale membership is not used."
                  : "The " + descriptor.defaultUniverse() + " membership snapshot is unavailable.";
    } else if (descriptor.defaultUniverse() == UniverseScope.NIFTY500
        && universe.members().isEmpty()) {
      globalFailureCode = "UNIVERSE_UNMAPPED";
      globalFailureDetail = "The NIFTY500 snapshot exists but has no active instrument mappings.";
    }

    try {
      if (!calendar.isTradingDay(session)) {
        globalFailureCode = "NON_TRADING_SESSION";
        globalFailureDetail = session + " is not an NSE trading session.";
      }
    } catch (com.auratrade.marketdata.CalendarNotCoveredException e) {
      globalFailureCode = "CALENDAR_UNCOVERED";
      globalFailureDetail =
          "NSE calendar does not cover " + session.getYear() + "; evaluation is blocked.";
    }

    Map<String, PinnedSnapshot> pinnedSnapshots = new TreeMap<>();
    if (descriptor.regimePolicy() instanceof RegimePolicy.Pinned pinned) {
      PinnedSnapshot snapshot = findPinnedSnapshot(pinned, session, readSeq);
      if (snapshot != null && snapshot.id() != null) regimeIds.add(snapshot.id());
      pinnedSnapshots.put(pinned.methodologyId() + "@" + pinned.methodologyVersion(), snapshot);
      RegimePolicy.Action action = action(pinned, snapshot, session);
      if (action == RegimePolicy.Action.BLOCK) {
        globalFailureCode =
            snapshot == null || snapshot.id() == null
                ? "REGIME_SNAPSHOT_UNAVAILABLE"
                : "REGIME_POLICY_BLOCK";
        globalFailureDetail = regimeDetail(pinned, snapshot, session);
      }
    }

    int lookback = strategy.lookback(version.parameters());
    List<LocalDate> expectedDates;
    try {
      expectedDates = DailyInputWindow.expectedSessions(calendar, session, lookback);
    } catch (com.auratrade.marketdata.CalendarNotCoveredException e) {
      globalFailureCode = "CALENDAR_UNCOVERED";
      globalFailureDetail =
          "NSE calendar does not cover the required methodology window; evaluation is blocked.";
      expectedDates = List.of();
    }
    final List<LocalDate> methodologyDates = expectedDates;
    Optional<Series> benchmark =
        candles.index(provider.name(), Interval.DAY, benchmarkSymbol, session, lookback);
    boolean benchmarkRequired = strategy.requires().contains(DataRequirement.BENCHMARK);
    if (globalFailureCode == null
        && benchmarkRequired
        && (benchmark.isEmpty() || !session.equals(benchmark.get().lastDate()))) {
      globalFailureCode = "BENCHMARK_UNAVAILABLE";
      globalFailureDetail = benchmarkSymbol + " has no daily candle for " + session + ".";
    }
    if (globalFailureCode == null && benchmarkRequired && benchmark.isPresent()) {
      List<LocalDate> missingBenchmarkDates =
          DailyInputWindow.missing(expectedDates, benchmark.get().candles());
      if (!missingBenchmarkDates.isEmpty()) {
        globalFailureCode = "BENCHMARK_WINDOW_INCOMPLETE";
        globalFailureDetail =
            benchmarkSymbol + " is missing expected daily sessions: " + missingBenchmarkDates;
      }
    }
    final String gateDetail = globalFailureDetail;
    Map<Long, LocalDate> listedOn = universes.listedOn();
    StrategyContext context = new StrategyContext(session, benchmark);

    var digest = sha256();
    var evaluationRows = new ArrayList<EvaluationOutcomeRow>(universe.members().size());
    var seen = new java.util.HashSet<Long>();
    var perInstrumentCandleHashes = new java.util.HashMap<Long, String>();
    Map<Long, StrategyUniverseRepository.Member> members = new java.util.HashMap<>();
    universe.members().forEach(m -> members.put(m.instrumentId(), m));

    if (!universe.members().isEmpty()) {
      candles.forEachInstrument(
          provider.name(),
          Interval.DAY,
          session,
          lookback,
          universe.members().stream().map(StrategyUniverseRepository.Member::instrumentId).toList(),
          share -> {
            StrategyUniverseRepository.Member member = members.get(share.instrumentId());
            if (member == null)
              throw new IllegalStateException(
                  "candle reader returned an instrument outside the frozen universe");
            seen.add(share.instrumentId());
            perInstrumentCandleHashes.put(share.instrumentId(), candleHash(share.candles()));
            evaluationRows.add(
                evaluateOne(
                    strategy,
                    version,
                    descriptor,
                    pinnedSnapshots,
                    member,
                    share,
                    context,
                    session,
                    gateDetail,
                    methodologyDates,
                    listedOn.get(member.instrumentId())));
          });
    }

    // The reader omits instruments with no stored bars. Preserve their membership and an explicit
    // NOT_EVALUATED result instead of silently shrinking the frozen universe.
    for (StrategyUniverseRepository.Member member : universe.members()) {
      if (!seen.contains(member.instrumentId())) {
        perInstrumentCandleHashes.put(member.instrumentId(), candleHash(List.of()));
        Series empty = new Series(member.instrumentId(), member.symbol(), member.name(), List.of());
        evaluationRows.add(
            evaluateOne(
                strategy,
                version,
                descriptor,
                pinnedSnapshots,
                member,
                empty,
                context,
                session,
                gateDetail,
                methodologyDates,
                listedOn.get(member.instrumentId())));
      }
    }
    evaluationRows.sort(Comparator.comparingLong(o -> o.row().instrumentId()));
    if (evaluationRows.size() != universe.members().size()) {
      throw new IllegalStateException("strategy outcome count does not match the frozen universe");
    }

    update(digest, "schema", "strategy-run-input-v2");
    update(digest, "coverageRule", COVERAGE_RULE);
    update(digest, "strategy", strategy.id() + "@" + strategy.version());
    update(digest, "descriptor", descriptorJson);
    update(digest, "parameters", parametersJson);
    update(digest, "session", session.toString());
    update(digest, "provider", provider.name());
    update(digest, "universe", descriptor.defaultUniverse().name());
    update(digest, "universeDate", String.valueOf(universe.snapshotDate()));
    update(digest, "adjustment", candles.adjusted() ? "ACTIVE_SPLIT_BONUS_AS_OF_SESSION" : "RAW");
    update(digest, "benchmark", benchmarkSymbol);
    update(
        digest, "benchmarkCandles", benchmark.map(s -> candleHash(s.candles())).orElse("missing"));
    update(digest, "regimeReadSeq", Long.toString(readSeq));
    update(
        digest,
        "regimeSnapshotIds",
        regimeIds.stream().sorted().map(String::valueOf).toList().toString());
    update(digest, "globalFailure", String.valueOf(globalFailureCode));
    for (StrategyUniverseRepository.Member member : universe.members()) {
      update(digest, "instrument", member.instrumentId() + "|" + member.symbol());
      update(digest, "instrumentCandles", perInstrumentCandleHashes.get(member.instrumentId()));
    }
    for (EvaluationOutcomeRow outcome : evaluationRows) {
      if (outcome.tooNew()) {
        update(digest, "tooNew", Long.toString(outcome.row().instrumentId()));
      }
    }
    String universeHash = hashUniverse(universe.members());
    String inputHash = finish(digest);
    String idempotencyKey =
        sha256(
            "strategy-run-key-v1|"
                + strategy.id()
                + "@"
                + strategy.version()
                + "|"
                + session
                + "|"
                + inputHash);

    Optional<StrategyRunRepository.RunRow> existing = runs.findByIdempotencyKey(idempotencyKey);
    if (existing.isPresent()) return existing.get();

    var counts = countOutcomes(evaluationRows);
    int universeCount = universe.members().size();
    int tooNew = (int) evaluationRows.stream().filter(EvaluationOutcomeRow::tooNew).count();
    int oldEnough = universeCount - tooNew;
    BigDecimal coverage =
        oldEnough == 0
            ? ZERO
            : BigDecimal.valueOf(counts.covered() * 100L)
                .divide(BigDecimal.valueOf(oldEnough), 2, java.math.RoundingMode.HALF_UP);
    String status;
    String failureCode = globalFailureCode;
    String failureDetail = globalFailureDetail;
    if (globalFailureCode != null) status = "FAILED_CLOSED";
    else if (counts.error() > 0 || coverage.compareTo(COVERAGE_THRESHOLD) < 0) status = "PARTIAL";
    else status = "COMPLETED";
    if (status.equals("PARTIAL")
        && failureCode == null
        && coverage.compareTo(COVERAGE_THRESHOLD) < 0) {
      failureDetail =
          "Coverage "
              + coverage
              + "% is below the configured "
              + COVERAGE_THRESHOLD
              + "% threshold.";
    }
    if (status.equals("PARTIAL") && failureDetail == null && counts.error() > 0) {
      failureDetail =
          counts.error() + " instrument evaluation(s) failed; see ERROR outcomes for details.";
    }

    Map<String, Object> canonicalInputs = new TreeMap<>();
    canonicalInputs.put("schema", "strategy-run-input-v2");
    canonicalInputs.put("coverageRule", COVERAGE_RULE);
    canonicalInputs.put("tooNewCount", tooNew);
    canonicalInputs.put("strategyRef", strategy.id() + "@" + strategy.version());
    canonicalInputs.put("descriptor", canonicalDescriptor);
    canonicalInputs.put("parameters", stringParameters(version.parameters()));
    canonicalInputs.put("session", session);
    canonicalInputs.put("provider", provider.name());
    canonicalInputs.put("universeScope", descriptor.defaultUniverse());
    canonicalInputs.put("universeSnapshotDate", universe.snapshotDate());
    canonicalInputs.put("universeCount", universeCount);
    canonicalInputs.put("universeHash", universeHash);
    canonicalInputs.put("dataAsOf", session);
    canonicalInputs.put("candleInterval", "DAY");
    canonicalInputs.put(
        "priceAdjustment", candles.adjusted() ? "ACTIVE_SPLIT_BONUS_AS_OF_SESSION" : "RAW");
    canonicalInputs.put("benchmarkSymbol", benchmarkSymbol);
    canonicalInputs.put("regimeReadSeq", readSeq);
    canonicalInputs.put("regimeSnapshotIds", regimeIds.stream().sorted().toList());
    canonicalInputs.put("marketInputDigest", inputHash);
    canonicalInputs.put("failureCode", failureCode);
    canonicalInputs.put("failureDetail", failureDetail);
    String canonicalJson = writeJson(canonicalInputs);
    Long supersedes = runs.latestRunId(strategy.id(), strategy.version(), session).orElse(null);
    Instant completedAt = clock.instant();
    StrategyRunRepository.RunInsert insert =
        new StrategyRunRepository.RunInsert(
            strategy.id(),
            strategy.version(),
            session,
            status,
            provider.name(),
            descriptor.defaultUniverse().name(),
            universeCount,
            universeHash,
            universe.available() ? session : null,
            readSeq,
            writeJson(regimeIds.stream().sorted().toList()),
            canonicalJson,
            inputHash,
            idempotencyKey,
            evaluationRows.size(),
            counts.covered(),
            counts.passed(),
            counts.partial(),
            counts.failed(),
            counts.notEvaluated(),
            counts.skipped(),
            counts.error(),
            coverage,
            failureCode,
            failureDetail,
            supersedes,
            appVersion,
            startedAt,
            completedAt);
    // Fence only the atomic persistence phase. Keeping the row lock out of market-data reads and
    // signal calculation lets the lease heartbeat continue while preventing a stale owner from
    // committing after a replacement has acquired the job.
    jobRuns.fence(StoredStrategyRunJob.NAME, jobRunner.owner(), clock.instant());
    Optional<Long> inserted = runs.insertRun(insert);
    if (inserted.isEmpty()) return runs.findByIdempotencyKey(idempotencyKey).orElseThrow();
    long runId = inserted.get();
    Instant sessionEnd = session.plusDays(1).atStartOfDay(MarketZones.IST).toInstant();
    Instant eventCutoff = startedAt.isBefore(sessionEnd) ? startedAt : sessionEnd.minusNanos(1_000);
    runs.insertEvaluations(
        runId, evaluationRows.stream().map(EvaluationOutcomeRow::row).toList(), eventCutoff);
    return new StrategyRunRepository.RunRow(
        runId, status, evaluationRows.size(), counts.covered(), coverage, tooNew);
  }

  private EvaluationOutcomeRow evaluateOne(
      Strategy strategy,
      StrategyVersion version,
      StrategyDescriptor descriptor,
      Map<String, PinnedSnapshot> pinnedSnapshots,
      StrategyUniverseRepository.Member member,
      Series share,
      StrategyContext context,
      LocalDate session,
      String globalFailureDetail,
      List<LocalDate> expectedDates,
      LocalDate listedOn) {
    if (globalFailureDetail != null) {
      return row(
          member,
          "NOT_EVALUATED",
          ZERO,
          globalFailureDetail,
          List.of(
              ConditionResult.unavailable(
                  "global_prerequisite", "Global strategy input", true, globalFailureDetail)),
          null,
          null);
    }
    List<LocalDate> missing = DailyInputWindow.missing(expectedDates, share.candles());
    if (!missing.isEmpty()) {
      boolean tooNew = DailyInputWindow.listedTooLate(listedOn, missing, share.candles());
      String detail =
          tooNew
              ? "Too new to NSE: listed on "
                  + listedOn
                  + ", but this check needs daily prices from "
                  + expectedDates.getFirst()
                  + "."
              : "Missing expected daily sessions: " + missing;
      ConditionResult condition =
          ConditionResult.unavailable(
              "complete_session_window", "Complete daily methodology input window", true, detail);
      StrategyEvaluation unknown =
          new StrategyEvaluation(
              strategy.id() + "@" + strategy.version(),
              member.instrumentId(),
              member.symbol(),
              session,
              EvaluationStatus.NOT_EVALUATED,
              List.of(condition),
              ZERO,
              detail,
              Optional.empty());
      EvaluationOutcomeRow outcome = fromEvaluation(member, unknown);
      return new EvaluationOutcomeRow(outcome.row(), outcome.status(), tooNew);
    }
    if (descriptor.regimePolicy() instanceof RegimePolicy.Pinned pinned) {
      PinnedSnapshot snapshot =
          pinnedSnapshots.get(pinned.methodologyId() + "@" + pinned.methodologyVersion());
      RegimePolicy.Action action = action(pinned, snapshot, session);
      String explanation = regimeDetail(pinned, snapshot, session);
      if (action == RegimePolicy.Action.BLOCK) {
        return row(
            member,
            "NOT_EVALUATED",
            ZERO,
            explanation,
            List.of(
                ConditionResult.unavailable(
                    "regime_policy", "Pinned market regime", true, explanation)),
            null,
            null);
      }
      try {
        StrategyEvaluation base = StrategyEvaluator.evaluate(strategy, version, share, context);
        var conditions = new ArrayList<>(base.conditions());
        if (action == RegimePolicy.Action.WARN) {
          conditions.add(
              ConditionResult.unavailable(
                  "regime_policy", "Pinned market regime caution", false, explanation));
        } else {
          conditions.add(
              new ConditionResult(
                  "regime_policy",
                  "Pinned market regime",
                  false,
                  Outcome.PASS,
                  Optional.empty(),
                  explanation));
        }
        base =
            new StrategyEvaluation(
                base.strategyRef(),
                base.instrumentId(),
                base.symbol(),
                base.asOf(),
                base.status(),
                conditions,
                base.score(),
                base.explanation(),
                base.plan());
        return fromEvaluation(member, base);
      } catch (RuntimeException e) {
        return row(
            member, "ERROR", ZERO, "Evaluation failed: " + concise(e), List.of(), null, concise(e));
      }
    }
    try {
      return fromEvaluation(member, StrategyEvaluator.evaluate(strategy, version, share, context));
    } catch (RuntimeException e) {
      return row(
          member, "ERROR", ZERO, "Evaluation failed: " + concise(e), List.of(), null, concise(e));
    }
  }

  // Wrapper to keep evaluation result and row together while the outer method builds outcome
  // counts.
  private record EvaluationOutcomeRow(
      StrategyRunRepository.EvaluationInsert row, String status, boolean tooNew) {}

  private EvaluationOutcomeRow fromEvaluation(
      StrategyUniverseRepository.Member member, StrategyEvaluation evaluation) {
    String status = evaluation.status().name();
    return row(
        member,
        status,
        evaluation.score(),
        evaluation.explanation(),
        evaluation.conditions(),
        evaluation.plan().orElse(null),
        null);
  }

  private EvaluationOutcomeRow row(
      StrategyUniverseRepository.Member member,
      String status,
      BigDecimal score,
      String explanation,
      List<ConditionResult> conditions,
      TradePlan plan,
      String error) {
    return new EvaluationOutcomeRow(
        new StrategyRunRepository.EvaluationInsert(
            member.instrumentId(),
            member.symbol(),
            status,
            score,
            explanation,
            writeJson(conditions),
            plan == null ? null : writeJson(plan),
            error),
        status,
        false);
  }

  private PinnedSnapshot findPinnedSnapshot(
      RegimePolicy.Pinned policy, LocalDate session, long readSeq) {
    Long niftyId =
        jdbc.sql(
                """
                select id from instrument_live where exchange='NSE' and segment='INDEX' and trading_symbol=:symbol
                """)
            .param("symbol", benchmarkSymbol)
            .query(Long.class)
            .optional()
            .orElse(null);
    if (niftyId == null) return null;
    return jdbc.sql(
            """
            select id, read_seq, state, complete, session_date, unknown_reason
            from regime_snapshot
            where methodology_id=:method and methodology_version=:version
              and index_instrument_id=:instrument and candle_source=:source and adjustment='ADJUSTED'
              and session_date <= :session and read_seq <= :readSeq
            order by session_date desc, read_seq desc limit 1
            """)
        .param("method", policy.methodologyId())
        .param("version", policy.methodologyVersion())
        .param("instrument", niftyId)
        .param("source", provider.name())
        .param("session", session)
        .param("readSeq", readSeq)
        .query((rs, n) ->
            new PinnedSnapshot(
                rs.getLong(1),
                rs.getLong(2),
                rs.getString(3),
                rs.getBoolean(4),
                rs.getObject(5, LocalDate.class),
                rs.getString(6)))
        .optional()
        .orElse(null);
  }

  private static RegimePolicy.Action action(
      RegimePolicy.Pinned policy, PinnedSnapshot snapshot, LocalDate session) {
    if (snapshot == null) return policy.onUnknown();
    if (!snapshot.session().equals(session)) return policy.onStale();
    if (!snapshot.complete() || "UNKNOWN".equals(snapshot.state())) return policy.onUnknown();
    return policy.stateActions().getOrDefault(snapshot.state(), policy.onUnknown());
  }

  private static String regimeDetail(
      RegimePolicy.Pinned policy, PinnedSnapshot snapshot, LocalDate session) {
    if (snapshot == null)
      return "Required regime "
          + policy.methodologyId()
          + "@"
          + policy.methodologyVersion()
          + " is unavailable for "
          + session
          + ".";
    if (!snapshot.session().equals(session))
      return "Required regime snapshot is stale: " + snapshot.session() + " for " + session + ".";
    if (!snapshot.complete() || "UNKNOWN".equals(snapshot.state()))
      return "Required regime is UNKNOWN: " + String.valueOf(snapshot.unknownReason());
    return "Regime "
        + snapshot.state()
        + " under "
        + policy.methodologyId()
        + "@"
        + policy.methodologyVersion();
  }

  private record Counts(
      int covered, int passed, int partial, int failed, int notEvaluated, int skipped, int error) {}

  private static Counts countOutcomes(List<EvaluationOutcomeRow> rows) {
    int covered = 0, passed = 0, partial = 0, failed = 0, notEvaluated = 0, skipped = 0, error = 0;
    for (EvaluationOutcomeRow outcome : rows) {
      switch (outcome.status()) {
        case "PASSED" -> {
          covered++;
          passed++;
        }
        case "PARTIAL" -> {
          covered++;
          partial++;
        }
        case "FAILED" -> {
          covered++;
          failed++;
        }
        case "NOT_EVALUATED" -> notEvaluated++;
        case "SKIPPED" -> skipped++;
        case "ERROR" -> error++;
        default -> throw new IllegalStateException("unknown evaluation status " + outcome.status());
      }
    }
    return new Counts(covered, passed, partial, failed, notEvaluated, skipped, error);
  }

  private static Map<String, String> stringParameters(Parameters parameters) {
    Map<String, String> out = new TreeMap<>();
    parameters
        .asMap()
        .forEach((key, value) -> out.put(key, value.stripTrailingZeros().toPlainString()));
    return out;
  }

  private static Map<String, Object> canonicalDescriptor(StrategyDescriptor descriptor) {
    Map<String, Object> result = new TreeMap<>();
    result.put("style", descriptor.style().name());
    result.put("timeframe", descriptor.timeframe().name());
    result.put("cadence", descriptor.cadence().name());
    result.put("defaultUniverse", descriptor.defaultUniverse().name());
    result.put("direction", descriptor.direction().name());
    Map<String, Object> horizon = new TreeMap<>();
    horizon.put("unit", descriptor.horizon().unit().name());
    horizon.put("min", descriptor.horizon().min());
    horizon.put("max", descriptor.horizon().max());
    result.put("horizon", horizon);
    Map<String, Object> regime = new TreeMap<>();
    if (descriptor.regimePolicy() instanceof RegimePolicy.Internal internal) {
      regime.put("type", "INTERNAL");
      regime.put("reason", internal.reason());
    } else if (descriptor.regimePolicy() instanceof RegimePolicy.Pinned pinned) {
      regime.put("type", "PINNED");
      regime.put("methodologyId", pinned.methodologyId());
      regime.put("methodologyVersion", pinned.methodologyVersion());
      Map<String, String> actions = new TreeMap<>();
      pinned.stateActions().forEach((state, action) -> actions.put(state, action.name()));
      regime.put("stateActions", actions);
      regime.put("onUnknown", pinned.onUnknown().name());
      regime.put("onStale", pinned.onStale().name());
    } else {
      throw new IllegalStateException(
          "unsupported regime policy: " + descriptor.regimePolicy().getClass());
    }
    result.put("regimePolicy", regime);
    return result;
  }

  private String writeJson(Object value) {
    try {
      return json.writeValueAsString(value);
    } catch (JacksonException e) {
      throw new IllegalStateException("could not serialize strategy run inputs", e);
    }
  }

  private static String concise(RuntimeException e) {
    String message = e.getMessage();
    String value =
        e.getClass().getSimpleName() + (message == null || message.isBlank() ? "" : ": " + message);
    return value.length() <= 1000 ? value : value.substring(0, 1000);
  }

  private static String hashUniverse(List<StrategyUniverseRepository.Member> members) {
    MessageDigest digest = sha256();
    for (StrategyUniverseRepository.Member member : members) {
      update(digest, "id", Long.toString(member.instrumentId()));
      update(digest, "symbol", member.symbol());
    }
    return finish(digest);
  }

  private static String candleHash(List<Candle> bars) {
    MessageDigest digest = sha256();
    for (Candle c : bars) {
      update(digest, "date", c.tradingDate().toString());
      update(digest, "open", c.open().stripTrailingZeros().toPlainString());
      update(digest, "high", c.high().stripTrailingZeros().toPlainString());
      update(digest, "low", c.low().stripTrailingZeros().toPlainString());
      update(digest, "close", c.close().stripTrailingZeros().toPlainString());
      update(digest, "volume", Long.toString(c.volume()));
    }
    return finish(digest);
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String sha256(String value) {
    MessageDigest digest = sha256();
    update(digest, "key", value);
    return finish(digest);
  }

  private static void update(MessageDigest digest, String key, String value) {
    byte[] k = key.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    byte[] v = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    updateLength(digest, k.length);
    digest.update(k);
    updateLength(digest, v.length);
    digest.update(v);
  }

  private static void updateLength(MessageDigest digest, int length) {
    digest.update((byte) (length >>> 24));
    digest.update((byte) (length >>> 16));
    digest.update((byte) (length >>> 8));
    digest.update((byte) length);
  }

  private static String finish(MessageDigest digest) {
    return HexFormat.of().formatHex(digest.digest());
  }
}
