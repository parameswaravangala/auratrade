package com.auratrade.backtest;

import com.auratrade.backtest.GateGrids.Setting;
import com.auratrade.backtest.GateGrids.SignalKey;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.jobs.ExecutionJobService;
import com.auratrade.screener.ScreenerService;
import com.auratrade.strategy.PlanExecutor.Bar;
import com.auratrade.strategy.Strategy;
import com.auratrade.strategy.StrategyRegistry;
import com.auratrade.strategy.StrategyVersion;
import com.auratrade.strategy.TradePlan;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Runs a strategy's gate (plan slice P2, ADR 0045): replays every grid setting over the history,
 * simulates each on the portfolio with costs, and evaluates the six pass rules with {@link
 * GateEvaluator}. Read-only: nothing is stored. The result is computed on each call.
 *
 * <p>Portfolio settings are the spec defaults for every setting (INR 10 lakh, 5 positions, 0.75%
 * risk, 20% maximum position, 5 bps slippage, Zerodha delivery costs), so the drawdown check is on
 * the spec-default setting by construction.
 */
@Service
public class GateRunService {

  private static final Logger log = LoggerFactory.getLogger(GateRunService.class);

  static final BigDecimal CAPITAL = new BigDecimal("1000000");
  static final int MAX_POSITIONS = 5;
  static final BigDecimal RISK_PER_TRADE = new BigDecimal("0.0075");
  static final BigDecimal MAX_POSITION = new BigDecimal("0.20");
  static final int SLIPPAGE_BPS = 5;

  /** Signals kept per session, as in the portfolio simulation (3 x positions). */
  static final int KEEP_PER_DAY = 3 * MAX_POSITIONS;

  static final int HISTORY = 5000;
  static final LocalDate DEFAULT_OOS_START = LocalDate.of(2023, 1, 1);

  /** Caveats printed with every gate report, as the portfolio simulation prints its own. */
  static final List<String> CAVEATS =
      List.of(
          "Survivorship bias: only today's listed shares; delisted shares are missing, which flatters"
              + " results.",
          "Prices are adjusted only for splits and bonuses confirmed by ADR 0068 (re-synced from the"
              + " provider or detected); other gaps over 40% are screened out, not corrected.",
          "Costs are Zerodha's published delivery charges read 2026-11-26; slippage is an assumption.",
          "Signals are daily; the trade plan is executed on daily bars, so intraday order is unknown and"
              + " a bar touching both stop and target counts as the stop.",
          "Only the top "
              + KEEP_PER_DAY
              + " signals per session are kept, as in the portfolio simulation.");

  public record Request(String strategyId, LocalDate from, LocalDate oosStart, LocalDate to) {
    public Request {
      if (from == null || oosStart == null || to == null) {
        throw new IllegalArgumentException("from, oosStart and to are required");
      }
      if (!from.isBefore(oosStart) || !oosStart.isBefore(to)) {
        throw new IllegalArgumentException("need from < oosStart < to");
      }
    }
  }

  public record Run(
      String strategyRef,
      LocalDate from,
      LocalDate oosStart,
      LocalDate to,
      String source,
      String benchmark,
      int settings,
      int candidateShares,
      long seconds,
      GateEvaluator.Report report,
      StrategyFailureAnalyzer.Report diagnostics,
      List<String> caveats) {}

  private final CandleSeriesReader reader;
  private final MarketDataProvider provider;
  private final ScreenerService screener;
  private final TradingCalendar calendar;
  private final StrategyRegistry registry;

  public GateRunService(
      CandleSeriesReader reader,
      MarketDataProvider provider,
      ScreenerService screener,
      TradingCalendar calendar,
      StrategyRegistry registry) {
    this.reader = reader;
    this.provider = provider;
    this.screener = screener;
    this.calendar = calendar;
    this.registry = registry;
  }

  public Run run(Request r) {
    return run(r, null);
  }

  /** Same deterministic gate with optional truthful progress reporting for an execution job. */
  public Run run(Request r, ExecutionJobService.Reporter progress) {
    long started = System.nanoTime();
    String runId = UUID.randomUUID().toString();
    log.atInfo()
        .addKeyValue("event", "strategy_validation.started")
        .addKeyValue("runId", runId)
        .addKeyValue("strategyId", r.strategyId())
        .addKeyValue("from", r.from())
        .addKeyValue("oosStart", r.oosStart())
        .addKeyValue("requestedTo", r.to())
        .log("Strategy validation started");
    if (progress != null) progress.stage("prepare", "Prepare historical data", 1, 1);
    Strategy strategy = registry.get(r.strategyId());
    List<Setting> grid = GateGrids.forStrategy(r.strategyId());
    String defaultId = GateGrids.defaultSettingId(r.strategyId());

    String source = provider.name();
    long prepareStarted = System.nanoTime();
    LocalDate latest =
        reader
            .latestDate(source, Interval.DAY)
            .orElseThrow(() -> new IllegalStateException("no candles from " + source));
    LocalDate to = r.to().isAfter(latest) ? latest : r.to();
    Series bench =
        reader
            .index(source, Interval.DAY, screener.benchmark(), latest, HISTORY)
            .orElseThrow(
                () -> new IllegalStateException("load " + screener.benchmark() + " first"));
    Map<LocalDate, Integer> benchIndex = StrategyReplay.indexOf(bench);
    List<LocalDate> sessions = calendar.tradingDaysBetween(r.from(), to);
    Set<LocalDate> dates = new HashSet<>(sessions);
    long prepareNanos = System.nanoTime() - prepareStarted;
    log.atInfo()
        .addKeyValue("event", "strategy_validation.data_prepared")
        .addKeyValue("runId", runId)
        .addKeyValue("source", source)
        .addKeyValue("latestDataDate", latest)
        .addKeyValue("effectiveTo", to)
        .addKeyValue("benchmark", screener.benchmark())
        .addKeyValue("benchmarkBars", bench.candles().size())
        .addKeyValue("tradingSessions", sessions.size())
        .addKeyValue("elapsedMs", prepareNanos / 1_000_000)
        .log("Validation input data prepared");
    if (progress != null) progress.progress(1, 1, "Loaded benchmark and trading sessions");

    // Pass 1: replay each distinct signal-generating setting once.
    List<SignalKey> signalKeys = grid.stream().map(GateGrids::signalKey).distinct().toList();
    if (progress != null) {
      progress.stage(
          "signal-replay", "Replay signals across the share universe", 2, signalKeys.size());
    }
    // Build each version once, then scan the share universe exactly once. The old loop
    // reopened the same large candle query for every distinct signal configuration.
    Map<SignalKey, StrategyVersion> versions = new LinkedHashMap<>();
    Map<SignalKey, SignalAccumulator> signalsByKey = new LinkedHashMap<>();
    for (SignalKey key : signalKeys) {
      Map<String, BigDecimal> values = new java.util.TreeMap<>();
      key.params().forEach((name, text) -> values.put(name, new BigDecimal(text)));
      versions.put(key, StrategyVersion.of(strategy, strategy.version(), values));
      signalsByKey.put(key, new SignalAccumulator());
    }
    List<StrategyVersion> orderedVersions = signalKeys.stream().map(versions::get).toList();
    long replayStarted = System.nanoTime();
    ReplayStats replayStats =
        parallelOverShares(
            source,
            latest,
            progress,
            share -> {
              // Each share is already in memory; evaluate every declared configuration in one pass
              // before moving to the next share. Each configuration keeps its exact lookback and
              // guard, and gets the same signals as replaying it on its own.
              List<List<PlanPortfolioSimulator.Signal>> perKey =
                  StrategyReplay.signalsForAll(
                      share, bench, benchIndex, orderedVersions, strategy, dates, screener::guard);
              for (int k = 0; k < signalKeys.size(); k++) {
                signalsByKey.get(signalKeys.get(k)).addAll(perKey.get(k));
              }
            });
    long replayNanos = System.nanoTime() - replayStarted;
    Map<SignalKey, Map<LocalDate, List<PlanPortfolioSimulator.Signal>>> byKey =
        new LinkedHashMap<>();
    for (SignalKey key : signalKeys) {
      Map<LocalDate, List<PlanPortfolioSimulator.Signal>> snapshot =
          signalsByKey.get(key).snapshot();
      byKey.put(key, snapshot);
      int signalCount = snapshot.values().stream().mapToInt(List::size).sum();
      log.atInfo()
          .addKeyValue("event", "strategy_validation.signal_configuration_completed")
          .addKeyValue("runId", runId)
          .addKeyValue("signalKey", key.params())
          .addKeyValue("signalDates", snapshot.size())
          .addKeyValue("retainedSignals", signalCount)
          .log("Signal configuration replay completed");
    }
    log.atInfo()
        .addKeyValue("event", "strategy_validation.signal_replay_completed")
        .addKeyValue("runId", runId)
        .addKeyValue("sharesRead", replayStats.sharesRead())
        .addKeyValue("sharesProcessed", replayStats.sharesProcessed())
        .addKeyValue("shareFailures", replayStats.failures())
        .addKeyValue("workerThreads", replayStats.threads())
        .addKeyValue("signalConfigurations", signalKeys.size())
        .addKeyValue("elapsedMs", replayNanos / 1_000_000)
        .log("Signal replay stage completed");
    if (progress != null) {
      progress.progress(
          signalKeys.size(),
          signalKeys.size(),
          "Replayed " + signalKeys.size() + " signal configurations in one universe scan");
    }

    // Pass 2: compact bars for every instrument that was ever a candidate.
    if (progress != null) progress.stage("candidate-bars", "Load candidate price histories", 3, 1);
    long candidateBarsStarted = System.nanoTime();
    Set<Long> candidates = new HashSet<>();
    byKey
        .values()
        .forEach(byDate ->
            byDate.values().forEach(list -> list.forEach(s -> candidates.add(s.instrumentId()))));
    Map<Long, List<Bar>> bars = new HashMap<>();
    reader.forEachInstrument(
        source,
        Interval.DAY,
        latest,
        HISTORY,
        new ArrayList<>(candidates),
        s -> bars.put(s.instrumentId(), bars(s)));
    long candidateBarsNanos = System.nanoTime() - candidateBarsStarted;
    long totalBars = bars.values().stream().mapToLong(List::size).sum();
    log.atInfo()
        .addKeyValue("event", "strategy_validation.candidate_histories_loaded")
        .addKeyValue("runId", runId)
        .addKeyValue("candidateInstruments", candidates.size())
        .addKeyValue("historiesLoaded", bars.size())
        .addKeyValue("dailyBars", totalBars)
        .addKeyValue("elapsedMs", candidateBarsNanos / 1_000_000)
        .log("Candidate price histories loaded");
    if (progress != null) {
      progress.progress(1, 1, "Loaded histories for " + bars.size() + " candidate instruments");
    }

    // Pass 3: each grid setting on the portfolio, then the gate.
    if (progress != null)
      progress.stage(
          "portfolio-simulation", "Simulate every parameter combination", 4, grid.size());
    var settings =
        new PlanPortfolioSimulator.Settings(
            CAPITAL,
            MAX_POSITIONS,
            RISK_PER_TRADE,
            MAX_POSITION,
            SLIPPAGE_BPS,
            CostModel.zerodhaDelivery());
    // Candidate bars are identical for every parameter-grid setting. Build date lookups once.
    long indexStarted = System.nanoTime();
    PlanPortfolioSimulator.MarketDataIndex marketDataIndex = PlanPortfolioSimulator.index(bars);
    long indexNanos = System.nanoTime() - indexStarted;
    log.atInfo()
        .addKeyValue("event", "strategy_validation.market_index_built")
        .addKeyValue("runId", runId)
        .addKeyValue("indexedInstruments", bars.size())
        .addKeyValue("elapsedMs", indexNanos / 1_000_000)
        .log("Reusable market-data index built");
    List<GateEvaluator.SettingResult> results = new ArrayList<>();
    int settingDone = 0;
    for (Setting s : grid) {
      long settingStarted = System.nanoTime();
      List<PlanPortfolioSimulator.Signal> signals =
          byKey.get(GateGrids.signalKey(s)).values().stream()
              .flatMap(List::stream)
              .map(sig -> withHold(sig, s.maxHold()))
              .sorted(Comparator.comparing(PlanPortfolioSimulator.Signal::date))
              .toList();
      PlanPortfolioSimulator.Outcome outcome =
          PlanPortfolioSimulator.run(
              sessions, bars, signals, settings, marketDataIndex, runId, s.id());
      results.add(new GateEvaluator.SettingResult(s.id(), outcome.trades(), outcome.days()));
      long settingNanos = System.nanoTime() - settingStarted;
      log.atInfo()
          .addKeyValue("event", "strategy_validation.portfolio_setting_completed")
          .addKeyValue("runId", runId)
          .addKeyValue("settingId", s.id())
          .addKeyValue("signalCount", signals.size())
          .addKeyValue("tradesClosed", outcome.trades().size())
          .addKeyValue("rejected", outcome.rejected())
          .addKeyValue("openAtEnd", outcome.openAtEnd())
          .addKeyValue("finalEquity", outcome.finalEquity())
          .addKeyValue("totalCosts", outcome.totalCosts())
          .addKeyValue("elapsedMs", settingNanos / 1_000_000)
          .log("Portfolio parameter setting completed");
      settingDone++;
      if (progress != null) {
        progress.progress(
            settingDone,
            grid.size(),
            "Simulated configuration " + settingDone + " of " + grid.size());
      }
    }

    if (progress != null) progress.stage("gate-evaluation", "Evaluate validation checks", 5, 1);
    var input =
        new GateEvaluator.Input(
            strategy.id() + "@" + strategy.version(),
            r.oosStart(),
            to,
            CAPITAL,
            results,
            defaultId,
            niftyCagr(bench, r.oosStart()));
    GateEvaluator.Report report = GateEvaluator.evaluate(input);
    GateEvaluator.SettingResult selected =
        GateEvaluator.select(results, r.oosStart()).orElseThrow();
    List<PlanPortfolioSimulator.Trade> oosTrades =
        selected.trades().stream()
            .filter(t -> !t.entryDate().isBefore(r.oosStart()) && !t.entryDate().isAfter(to))
            .toList();
    Setting selectedSetting =
        grid.stream()
            .filter(setting -> setting.id().equals(selected.id()))
            .findFirst()
            .orElseThrow();
    List<PlanPortfolioSimulator.Signal> selectedSignals =
        byKey.get(GateGrids.signalKey(selectedSetting)).values().stream()
            .flatMap(List::stream)
            .map(signal -> withHold(signal, selectedSetting.maxHold()))
            .sorted(Comparator.comparing(PlanPortfolioSimulator.Signal::date))
            .toList();
    if (progress != null) {
      progress.stage("exit-counterfactuals", "Compare alternative exit policies", 6, 4);
    }
    long counterfactualStarted = System.nanoTime();
    List<ExitPolicyCounterfactualAnalyzer.Result> counterfactuals =
        ExitPolicyCounterfactualAnalyzer.analyze(
            sessions,
            bars,
            selectedSignals,
            settings,
            marketDataIndex,
            r.oosStart(),
            (completed, policy) -> {
              if (progress != null) {
                progress.progress(completed, 4, "Compared exit policy " + policy);
              }
            },
            runId,
            selected.id());
    log.atInfo()
        .addKeyValue("event", "strategy_validation.exit_counterfactuals_completed")
        .addKeyValue("runId", runId)
        .addKeyValue("settingId", selected.id())
        .addKeyValue("policies", counterfactuals.size())
        .addKeyValue("elapsedMs", (System.nanoTime() - counterfactualStarted) / 1_000_000)
        .log("Exit-policy counterfactual replay completed");
    StrategyFailureAnalyzer.Report diagnostics =
        StrategyFailureAnalyzer.analyze(oosTrades, counterfactuals);
    if (progress != null)
      progress.progress(1, 1, "Validation checks and failure diagnostics calculated");
    long totalNanos = System.nanoTime() - started;
    long seconds = totalNanos / 1_000_000_000L;
    log.atInfo()
        .addKeyValue("event", "strategy_validation.completed")
        .addKeyValue("runId", runId)
        .addKeyValue("strategyId", r.strategyId())
        .addKeyValue("settings", grid.size())
        .addKeyValue("candidateShares", candidates.size())
        .addKeyValue("tradingSessions", sessions.size())
        .addKeyValue("closedTrades", oosTrades.size())
        .addKeyValue("durationMs", totalNanos / 1_000_000)
        .addKeyValue("prepareMs", prepareNanos / 1_000_000)
        .addKeyValue("signalReplayMs", replayNanos / 1_000_000)
        .addKeyValue("candidateBarsMs", candidateBarsNanos / 1_000_000)
        .addKeyValue("marketIndexMs", indexNanos / 1_000_000)
        .log("Strategy validation completed");
    return new Run(
        input.strategyRef(),
        r.from(),
        r.oosStart(),
        to,
        source,
        screener.benchmark(),
        grid.size(),
        candidates.size(),
        seconds,
        report,
        diagnostics,
        CAVEATS);
  }

  /**
   * One frozen setting replayed forward from {@code from} (ADR 0074, shadow paper accounts).
   *
   * @param params strategy parameter values, validated against the strategy's schema
   * @param maxHold holding limit applied to every plan, as a gate setting applies it
   */
  public record ForwardRequest(
      String strategyId,
      Map<String, BigDecimal> params,
      int maxHold,
      LocalDate from,
      LocalDate to) {
    public ForwardRequest {
      if (strategyId == null || params == null || from == null || to == null) {
        throw new IllegalArgumentException("strategyId, params, from and to are required");
      }
      if (maxHold < 1) {
        throw new IllegalArgumentException("maxHold must be at least 1");
      }
      params = Map.copyOf(params);
    }
  }

  /** A position closed during a forward run, net of costs. */
  public record ForwardTrade(
      String symbol,
      LocalDate signalDate,
      LocalDate entryDate,
      BigDecimal entryPrice,
      long quantity,
      LocalDate exitDate,
      String exitReason,
      int sessionsHeld,
      BigDecimal netPnl) {}

  /** Portfolio equity at one session's close. */
  public record ForwardDay(LocalDate date, BigDecimal equity, int positions) {}

  /**
   * @param to last session simulated: the request's end or the latest stored session, if earlier
   */
  public record ForwardRun(
      String strategyRef,
      LocalDate from,
      LocalDate to,
      int shareFailures,
      List<ForwardTrade> trades,
      List<ForwardDay> days,
      int openAtEnd,
      BigDecimal finalEquity) {}

  /**
   * The gate's own pipeline (signal replay, top signals per session, {@link PlanPortfolioSimulator}
   * with the gate's portfolio) for one setting over {@code from} to {@code to}. Being the same code
   * as the gate, a forward run cannot drift from it. Deterministic for the same stored data.
   *
   * @throws IllegalArgumentException for an unknown strategy or parameters outside its schema
   */
  public ForwardRun forward(ForwardRequest r) {
    Strategy strategy = registry.get(r.strategyId());
    StrategyVersion version = StrategyVersion.of(strategy, strategy.version(), r.params());
    String ref = strategy.id() + "@" + strategy.version();
    String source = provider.name();
    LocalDate latest =
        reader
            .latestDate(source, Interval.DAY)
            .orElseThrow(() -> new IllegalStateException("no candles from " + source));
    LocalDate to = r.to().isAfter(latest) ? latest : r.to();
    if (to.isBefore(r.from())) {
      return new ForwardRun(ref, r.from(), to, 0, List.of(), List.of(), 0, CAPITAL);
    }
    Series bench =
        reader
            .index(source, Interval.DAY, screener.benchmark(), latest, HISTORY)
            .orElseThrow(
                () -> new IllegalStateException("load " + screener.benchmark() + " first"));
    Map<LocalDate, Integer> benchIndex = StrategyReplay.indexOf(bench);
    List<LocalDate> sessions = calendar.tradingDaysBetween(r.from(), to);
    Set<LocalDate> dates = new HashSet<>(sessions);

    SignalAccumulator accumulator = new SignalAccumulator();
    ReplayStats stats =
        parallelOverShares(
            source,
            latest,
            null,
            share ->
                accumulator.addAll(
                    StrategyReplay.signalsForAll(
                            share,
                            bench,
                            benchIndex,
                            List.of(version),
                            strategy,
                            dates,
                            screener::guard)
                        .get(0)));
    List<PlanPortfolioSimulator.Signal> signals =
        accumulator.snapshot().values().stream()
            .flatMap(List::stream)
            .map(sig -> withHold(sig, r.maxHold()))
            .sorted(Comparator.comparing(PlanPortfolioSimulator.Signal::date))
            .toList();

    Set<Long> candidates = new HashSet<>();
    signals.forEach(s -> candidates.add(s.instrumentId()));
    Map<Long, List<Bar>> bars = new HashMap<>();
    reader.forEachInstrument(
        source,
        Interval.DAY,
        latest,
        HISTORY,
        new ArrayList<>(candidates),
        s -> bars.put(s.instrumentId(), bars(s)));
    PlanPortfolioSimulator.Outcome outcome =
        PlanPortfolioSimulator.run(
            sessions,
            bars,
            signals,
            new PlanPortfolioSimulator.Settings(
                CAPITAL,
                MAX_POSITIONS,
                RISK_PER_TRADE,
                MAX_POSITION,
                SLIPPAGE_BPS,
                CostModel.zerodhaDelivery()),
            PlanPortfolioSimulator.index(bars),
            "forward-" + UUID.randomUUID(),
            ref);
    return new ForwardRun(
        ref,
        r.from(),
        to,
        stats.failures(),
        outcome.trades().stream()
            .map(t ->
                new ForwardTrade(
                    t.symbol(),
                    t.signalDate(),
                    t.entryDate(),
                    t.entryPrice(),
                    t.quantity(),
                    t.exitDate(),
                    t.finalExitReason(),
                    t.sessionsHeld(),
                    t.netPnl()))
            .toList(),
        outcome.days().stream()
            .map(d -> new ForwardDay(d.date(), d.equity(), d.positions()))
            .toList(),
        outcome.openAtEnd(),
        outcome.finalEquity());
  }

  /** The gate's portfolio, which every forward run uses so results compare with the gate. */
  public record Portfolio(
      BigDecimal capital,
      int maxPositions,
      BigDecimal riskPerTrade,
      BigDecimal maxPosition,
      int slippageBps) {}

  public static Portfolio portfolio() {
    return new Portfolio(CAPITAL, MAX_POSITIONS, RISK_PER_TRADE, MAX_POSITION, SLIPPAGE_BPS);
  }

  private static PlanPortfolioSimulator.Signal withHold(PlanPortfolioSimulator.Signal s, int hold) {
    TradePlan plan = StrategyReplay.withMaxHold(s.plan(), hold);
    return new PlanPortfolioSimulator.Signal(
        s.date(), s.instrumentId(), s.symbol(), plan, s.score(), s.features());
  }

  /**
   * Retains only the portfolio's top signals per day while the universe is replayed. Keeping every
   * match for every parameter set in memory would trade database savings for unbounded signal
   * retention.
   */
  private static final class SignalAccumulator {
    private static final Comparator<PlanPortfolioSimulator.Signal> WORST_FIRST =
        Comparator.comparing(PlanPortfolioSimulator.Signal::score)
            .thenComparing(PlanPortfolioSimulator.Signal::symbol, Comparator.reverseOrder());
    private static final Comparator<PlanPortfolioSimulator.Signal> BEST_FIRST =
        Comparator.comparing(PlanPortfolioSimulator.Signal::score)
            .reversed()
            .thenComparing(PlanPortfolioSimulator.Signal::symbol);
    private final Map<LocalDate, java.util.PriorityQueue<PlanPortfolioSimulator.Signal>> byDate =
        new ConcurrentHashMap<>();

    void addAll(Collection<PlanPortfolioSimulator.Signal> signals) {
      for (PlanPortfolioSimulator.Signal signal : signals) {
        java.util.PriorityQueue<PlanPortfolioSimulator.Signal> queue =
            byDate.computeIfAbsent(
                signal.date(), ignored -> new java.util.PriorityQueue<>(WORST_FIRST));
        synchronized (queue) {
          if (queue.size() < KEEP_PER_DAY) {
            queue.add(signal);
          } else if (WORST_FIRST.compare(signal, queue.peek()) > 0) {
            queue.poll();
            queue.add(signal);
          }
        }
      }
    }

    Map<LocalDate, List<PlanPortfolioSimulator.Signal>> snapshot() {
      Map<LocalDate, List<PlanPortfolioSimulator.Signal>> result = new java.util.TreeMap<>();
      byDate.forEach((date, queue) -> {
        synchronized (queue) {
          result.put(date, queue.stream().sorted(BEST_FIRST).toList());
        }
      });
      return result;
    }
  }

  /**
   * The best {@link #KEEP_PER_DAY} signals on each session, highest score first, ties by symbol.
   */
  static Map<LocalDate, List<PlanPortfolioSimulator.Signal>> keepTop(
      Collection<PlanPortfolioSimulator.Signal> all) {
    Map<LocalDate, List<PlanPortfolioSimulator.Signal>> byDate = new java.util.TreeMap<>();
    all.stream()
        .collect(Collectors.groupingBy(PlanPortfolioSimulator.Signal::date))
        .forEach((d, list) ->
            byDate.put(
                d,
                list.stream()
                    .sorted(
                        Comparator.comparing(PlanPortfolioSimulator.Signal::score)
                            .reversed()
                            .thenComparing(PlanPortfolioSimulator.Signal::symbol))
                    .limit(KEEP_PER_DAY)
                    .toList()));
    return byDate;
  }

  static List<Bar> bars(Series s) {
    List<Bar> out = new ArrayList<>(s.candles().size());
    for (Candle c : s.candles()) {
      out.add(new Bar(c.tradingDate(), c.open(), c.high(), c.low(), c.close()));
    }
    return out;
  }

  /**
   * Nifty's buy-and-hold CAGR from the first bar on or after {@code oosStart} to the last bar, as a
   * fraction (0.09 is 9%). Empty series or a zero-length period give NaN, which the gate treats as
   * not beating Nifty.
   */
  static double niftyCagr(Series bench, LocalDate oosStart) {
    List<Candle> c = bench.candles();
    Optional<Candle> start =
        c.stream().filter(k -> !k.tradingDate().isBefore(oosStart)).findFirst();
    if (start.isEmpty() || c.isEmpty()) {
      return Double.NaN;
    }
    Candle first = start.get();
    Candle last = c.get(c.size() - 1);
    double years = ChronoUnit.DAYS.between(first.tradingDate(), last.tradingDate()) / 365.25;
    if (years <= 0) {
      return Double.NaN;
    }
    return Math.pow(last.close().doubleValue() / first.close().doubleValue(), 1.0 / years) - 1.0;
  }

  private record ReplayStats(int sharesRead, int sharesProcessed, int failures, int threads) {}

  private ReplayStats parallelOverShares(
      String source,
      LocalDate latest,
      ExecutionJobService.Reporter progress,
      java.util.function.Consumer<Series> work) {
    int threads = Math.max(1, Runtime.getRuntime().availableProcessors());
    int totalShares = reader.countShares(screener.series());
    long scanStarted = System.nanoTime();
    log.atInfo()
        .addKeyValue("event", "strategy_validation.share_scan_started")
        .addKeyValue("source", source)
        .addKeyValue("expectedShares", totalShares)
        .addKeyValue("workerThreads", threads)
        .addKeyValue("maxInFlight", threads * 2)
        .addKeyValue("historyLimit", HISTORY)
        .log("Historical share scan started");
    int reportEvery = Math.max(1, totalShares / 20);
    java.util.concurrent.atomic.AtomicInteger completedShares =
        new java.util.concurrent.atomic.AtomicInteger();
    Semaphore inFlight = new Semaphore(threads * 2);
    ExecutorService pool = Executors.newFixedThreadPool(threads);
    Map<String, String> errors = new ConcurrentHashMap<>();
    java.util.concurrent.atomic.AtomicReference<RuntimeException> progressFailure =
        new java.util.concurrent.atomic.AtomicReference<>();
    try {
      reader.forEachShare(
          source,
          Interval.DAY,
          latest,
          HISTORY,
          screener.series(),
          share -> {
            inFlight.acquireUninterruptibly();
            pool.execute(() -> {
              try {
                work.accept(share);
              } catch (RuntimeException e) {
                errors.put(share.symbol(), e.toString());
              } finally {
                try {
                  int completed = completedShares.incrementAndGet();
                  if (progress != null
                      && (completed % reportEvery == 0 || completed == totalShares)) {
                    progress.progress(
                        completed,
                        totalShares,
                        "Processed " + completed + " of " + totalShares + " shares");
                  }
                } catch (RuntimeException e) {
                  progressFailure.compareAndSet(null, e);
                } finally {
                  inFlight.release();
                }
              }
            });
          });
    } finally {
      pool.shutdown();
      try {
        pool.awaitTermination(1, java.util.concurrent.TimeUnit.HOURS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("interrupted while replaying shares", e);
      }
    }
    if (progressFailure.get() != null) {
      // Preserve cancellation semantics and fail fast when the job reporter rejects progress.
      throw progressFailure.get();
    }
    long scanNanos = System.nanoTime() - scanStarted;
    log.atInfo()
        .addKeyValue("event", "strategy_validation.share_scan_completed")
        .addKeyValue("expectedShares", totalShares)
        .addKeyValue("processedShares", completedShares.get())
        .addKeyValue("failedShares", errors.size())
        .addKeyValue("workerThreads", threads)
        .addKeyValue("elapsedMs", scanNanos / 1_000_000)
        .log("Historical share scan completed");
    if (!errors.isEmpty()) {
      log.atError()
          .addKeyValue("event", "strategy_validation.share_scan_failed")
          .addKeyValue("failedShares", errors.size())
          .addKeyValue("firstFailure", errors.entrySet().iterator().next())
          .log("Share replay failed; validation aborted");
      // Fail closed: a dropped share would bias the gate, so the whole run fails.
      throw new IllegalStateException(
          errors.size()
              + " shares failed in the gate replay; first: "
              + errors.entrySet().iterator().next());
    }
    return new ReplayStats(totalShares, completedShares.get(), errors.size(), threads);
  }
}
