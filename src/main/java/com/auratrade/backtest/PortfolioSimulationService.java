package com.auratrade.backtest;

import com.auratrade.backtest.PortfolioSimulator.Signal;
import com.auratrade.marketdata.CandleSeriesReader;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.marketdata.Interval;
import com.auratrade.marketdata.MarketDataProvider;
import com.auratrade.marketdata.TradingCalendar;
import com.auratrade.platform.jobs.ExecutionJobService;
import com.auratrade.screener.Screen;
import com.auratrade.screener.ScreenerService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Simulates an account trading one screen over stored history (ADR 0022), in two passes so memory
 * stays bounded: (1) replay the screen on every session for every share and keep the best
 * candidates per day; (2) load compact price tables only for shares that ever became a candidate,
 * then run {@link PortfolioSimulator}. Plain Java, no LLM.
 */
public class PortfolioSimulationService {

  private static final Logger log = LoggerFactory.getLogger(PortfolioSimulationService.class);
  private static final int HISTORY = 5000;

  static final List<String> CAVEATS =
      List.of(
          "Survivorship bias: only today's listed shares; delisted shares are missing, which"
              + " flatters results.",
          "Prices are adjusted only for splits and bonuses confirmed by ADR 0068; a held share that"
              + " gaps more than 40% for any other reason is"
              + " closed at the previous close and reported as CORPORATE_ACTION.",
          "Costs are Zerodha's published equity-delivery charges read 2026-11-26 (a broker's"
              + " schedule, not checked against NSE, SEBI or the Stamp Act); slippage is an"
              + " assumption.",
          "No liquidity limits or partial fills; exits and entries on the same open share cash.",
          "Parameters are conventional defaults, not optimised; results on one history are not a"
              + " forecast.");

  public record Request(
      String screen,
      LocalDate from,
      LocalDate to,
      BigDecimal initialCapital,
      int maxPositions,
      BigDecimal riskPerTradePct,
      BigDecimal maxPositionPct,
      BigDecimal atrMultiple,
      int maxHoldSessions,
      int slippageBps,
      boolean costs,
      boolean regimeFilter) {}

  public record Report(
      Request request,
      String source,
      String benchmark,
      int signalDays,
      int candidateShares,
      long seconds,
      PortfolioMetrics.Summary summary,
      List<PortfolioSimulator.Trade> worstTrades,
      List<PortfolioSimulator.Trade> bestTrades,
      List<PortfolioSimulator.Day> equityCurveWeekly,
      List<String> caveats) {}

  private final CandleSeriesReader reader;
  private final MarketDataProvider provider;
  private final ScreenerService screener;
  private final TradingCalendar calendar;
  private final Map<String, java.util.function.Supplier<RankedSource>> ranked;

  PortfolioSimulationService(
      CandleSeriesReader reader,
      MarketDataProvider provider,
      ScreenerService screener,
      TradingCalendar calendar) {
    this(reader, provider, screener, calendar, Map.of());
  }

  /**
   * @param ranked entry sources by name besides the screens, such as the Radar (ADR 0083); a fresh
   *     instance per run
   */
  PortfolioSimulationService(
      CandleSeriesReader reader,
      MarketDataProvider provider,
      ScreenerService screener,
      TradingCalendar calendar,
      Map<String, java.util.function.Supplier<RankedSource>> ranked) {
    this.reader = reader;
    this.provider = provider;
    this.screener = screener;
    this.calendar = calendar;
    this.ranked = Map.copyOf(ranked);
  }

  /** Names a simulation accepts: the screens and the ranked sources. */
  public boolean knows(String name) {
    return ranked.containsKey(name)
        || screener.definitions().stream().anyMatch(s -> s.name().equals(name));
  }

  /**
   * The slow, parameter-independent part of a simulation: signals for every session (best {@code
   * keepPerDay} per day) and compact prices for every share that was ever a candidate. Reused by
   * parameter sweeps, which then only rerun the fast simulator.
   */
  public record Prepared(
      String screen,
      List<LocalDate> sessions,
      Map<Long, PriceTable> prices,
      Map<LocalDate, List<Signal>> signalsByDate,
      PriceTable benchmark,
      int candidateShares) {}

  public Report run(Request r) {
    return run(r, null);
  }

  /** Same portfolio simulation with optional truthful progress reporting for a background job. */
  public Report run(Request r, ExecutionJobService.Reporter progress) {
    if (r.to().isBefore(r.from()) || r.maxPositions() < 1 || r.initialCapital().signum() <= 0) {
      throw new IllegalArgumentException("check from, to, maxPositions and initialCapital");
    }
    long started = System.nanoTime();
    Prepared p = prepare(r.screen(), r.from(), r.to(), r.maxPositions() * 3, progress);
    if (progress != null) {
      progress.stage(
          "portfolio-simulation",
          "Simulate portfolio and calculate metrics",
          4,
          p.sessions().size());
      progress.checkCancelled();
    }
    var settings =
        new PortfolioSimulator.Settings(
            r.initialCapital(),
            r.maxPositions(),
            r.riskPerTradePct().movePointLeft(2),
            r.maxPositionPct().movePointLeft(2),
            14,
            r.atrMultiple(),
            r.maxHoldSessions(),
            r.slippageBps(),
            r.costs() ? CostModel.zerodhaDelivery() : CostModel.free(),
            r.regimeFilter());
    var outcome =
        PortfolioSimulator.run(
            p.sessions(), p.prices(), p.signalsByDate(), p.benchmark(), settings, progress);
    var summary = PortfolioMetrics.of(outcome, r.initialCapital());
    return report(r, p, outcome, summary, started);
  }

  public Prepared prepare(
      String screenName, LocalDate from, LocalDate requestedTo, int keepPerDay) {
    return prepare(screenName, from, requestedTo, keepPerDay, null);
  }

  /** One kept replay of a ranked source; see {@link #prepare}. */
  private record Kept(String screen, LocalDate from, LocalDate to, int keep, Prepared prepared) {}

  private final java.util.concurrent.atomic.AtomicReference<Kept> keptRanked =
      new java.util.concurrent.atomic.AtomicReference<>();

  public Prepared prepare(
      String screenName,
      LocalDate from,
      LocalDate requestedTo,
      int keepPerDay,
      ExecutionJobService.Reporter progress) {
    if (!ranked.containsKey(screenName)) {
      return prepareFresh(screenName, from, requestedTo, keepPerDay, progress);
    }
    // A ranked source scores every share on every date, which is slow (about an hour for the
    // Radar). A session's signals depend only on history up to that session, so the last replay is
    // kept and a later run over a sub-period starting later reuses it.
    Kept k = keptRanked.get();
    if (k != null
        && k.screen().equals(screenName)
        && k.keep() == keepPerDay
        && k.to().equals(requestedTo)
        && !from.isBefore(k.from())) {
      if (progress != null) {
        progress.stage("prepare", "Reuse the replay of " + k.from() + " to " + k.to(), 1, 1);
        progress.progress(1, 1, "Reused the kept replay");
      }
      Prepared p = k.prepared();
      Map<LocalDate, List<Signal>> signals = new TreeMap<>();
      p.signalsByDate()
          .forEach((d, list) -> {
            if (!d.isBefore(from)) signals.put(d, list);
          });
      return new Prepared(
          p.screen(),
          p.sessions().stream().filter(d -> !d.isBefore(from)).toList(),
          p.prices(),
          signals,
          p.benchmark(),
          p.candidateShares());
    }
    Prepared p = prepareFresh(screenName, from, requestedTo, keepPerDay, progress);
    keptRanked.set(new Kept(screenName, from, requestedTo, keepPerDay, p));
    return p;
  }

  private Prepared prepareFresh(
      String screenName,
      LocalDate from,
      LocalDate requestedTo,
      int keepPerDay,
      ExecutionJobService.Reporter progress) {
    if (progress != null) progress.stage("prepare", "Prepare historical data", 1, 1);
    RankedSource source0 = ranked.containsKey(screenName) ? ranked.get(screenName).get() : null;
    Screen screen =
        source0 != null
            ? source0.screen()
            : screener.definitions().stream()
                .filter(s -> s.name().equals(screenName))
                .findFirst()
                .orElseThrow(
                    () -> new IllegalArgumentException("unknown screen '" + screenName + "'"));
    String source = provider.name();
    LocalDate latest =
        reader
            .latestDate(source, Interval.DAY)
            .orElseThrow(() -> new IllegalStateException("no candles from " + source));
    LocalDate to = requestedTo.isAfter(latest) ? latest : requestedTo;
    Series bench =
        reader
            .index(source, Interval.DAY, screener.benchmark(), latest, HISTORY)
            .orElseThrow(
                () -> new IllegalStateException("load " + screener.benchmark() + " first"));
    List<LocalDate> sessions = calendar.tradingDaysBetween(from, to);
    Set<LocalDate> dates = new HashSet<>(sessions);
    if (progress != null) {
      progress.progress(1, 1, "Loaded benchmark and " + sessions.size() + " trading sessions");
      int totalShares = reader.countShares(screener.series());
      progress.stage("signal-replay", "Replay signals across the share universe", 2, totalShares);
    }

    // Pass 1: signals, keeping the best few per day.
    int keep = keepPerDay;
    Map<LocalDate, List<Signal>> byDate = new TreeMap<>();
    if (source0 == null) {
      List<Signal> all = Collections.synchronizedList(new ArrayList<>());
      parallelOverShares(
          source,
          latest,
          share -> all.addAll(ScreenReplay.signals(share, bench, screen, dates, screener::guard)),
          progress);
      if (progress != null) progress.checkCancelled();
      all.stream()
          .collect(Collectors.groupingBy(Signal::date))
          .forEach((d, list) ->
              byDate.put(
                  d,
                  list.stream()
                      .sorted(
                          Comparator.comparing(Signal::score)
                              .reversed()
                              .thenComparing(Signal::symbol))
                      .limit(keep)
                      .toList()));
    } else {
      // A ranked source sees every share's hit first; the day's list is decided afterwards.
      List<ScreenReplay.Ranked> all = Collections.synchronizedList(new ArrayList<>());
      parallelOverShares(
          source,
          latest,
          share ->
              all.addAll(
                  ScreenReplay.ranked(
                      share,
                      bench,
                      screen,
                      dates,
                      screener::guard,
                      source0::observe,
                      source0::candidate)),
          progress);
      if (progress != null) progress.checkCancelled();
      all.stream()
          .collect(Collectors.groupingBy(r -> r.signal().date()))
          .forEach((d, list) -> {
            Map<Screen.Hit, Signal> signalOf = new java.util.IdentityHashMap<>();
            list.forEach(r -> signalOf.put(r.hit(), r.signal()));
            byDate.put(
                d,
                source0
                    .select(d, list.stream().map(ScreenReplay.Ranked::hit).toList(), keep)
                    .stream()
                    .map(signalOf::get)
                    .toList());
          });
    }
    Set<Long> candidates =
        byDate.values().stream()
            .flatMap(List::stream)
            .map(Signal::instrumentId)
            .collect(Collectors.toSet());

    // Pass 2: compact prices for candidates only.
    if (progress != null) {
      progress.stage("candidate-bars", "Load candidate price histories", 3, candidates.size());
    }
    Map<Long, PriceTable> prices = new HashMap<>();
    AtomicInteger loaded = new AtomicInteger();
    reader.forEachInstrument(
        source,
        Interval.DAY,
        latest,
        HISTORY,
        new ArrayList<>(candidates),
        s -> {
          if (progress != null) progress.checkCancelled();
          prices.put(s.instrumentId(), new PriceTable(s.symbol(), s.candles()));
          if (progress != null) {
            int done = loaded.incrementAndGet();
            progress.progress(
                done,
                candidates.size(),
                "Loaded candidate history " + done + " of " + candidates.size());
          }
        });
    if (progress != null && candidates.isEmpty()) {
      progress.progress(1, 1, "No candidate price histories were required");
    }
    PriceTable benchTable = new PriceTable(bench.symbol(), bench.candles());
    return new Prepared(screenName, sessions, prices, byDate, benchTable, candidates.size());
  }

  private Report report(
      Request r,
      Prepared p,
      PortfolioSimulator.Outcome outcome,
      PortfolioMetrics.Summary summary,
      long started) {
    String source = provider.name();
    LocalDate to = p.sessions().isEmpty() ? r.to() : p.sessions().get(p.sessions().size() - 1);
    List<PortfolioSimulator.Trade> byPnl =
        outcome.trades().stream()
            .sorted(Comparator.comparing(PortfolioSimulator.Trade::netPnl))
            .toList();
    List<PortfolioSimulator.Day> weekly = new ArrayList<>();
    for (int i = 0; i < outcome.days().size(); i += 5) {
      weekly.add(outcome.days().get(i));
    }
    if (!outcome.days().isEmpty()) {
      weekly.add(outcome.days().get(outcome.days().size() - 1));
    }
    long seconds = (System.nanoTime() - started) / 1_000_000_000L;
    log.info(
        "Portfolio simulation {} {} to {}: {} trades, end equity {}, {} s",
        r.screen(),
        r.from(),
        to,
        outcome.trades().size(),
        summary.endEquity(),
        seconds);
    return new Report(
        r,
        source,
        screener.benchmark(),
        p.signalsByDate().size(),
        p.candidateShares(),
        seconds,
        summary,
        byPnl.subList(0, Math.min(5, byPnl.size())),
        byPnl.subList(Math.max(0, byPnl.size() - 5), byPnl.size()).reversed(),
        weekly,
        CAVEATS);
  }

  private void parallelOverShares(
      String source,
      LocalDate latest,
      java.util.function.Consumer<Series> work,
      com.auratrade.platform.jobs.ExecutionJobService.Reporter progress) {
    int threads = Math.max(1, Runtime.getRuntime().availableProcessors());
    Semaphore inFlight = new Semaphore(threads * 2);
    ExecutorService pool = Executors.newFixedThreadPool(threads);
    Map<String, String> errors = new ConcurrentHashMap<>();
    AtomicInteger completed = new AtomicInteger();
    int total = progress == null ? 0 : reader.countShares(screener.series());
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
                if (progress != null) progress.checkCancelled();
                work.accept(share);
              } catch (RuntimeException e) {
                if (progress != null) progress.checkCancelled();
                errors.put(share.symbol(), e.toString());
              } finally {
                try {
                  if (progress != null) {
                    int done = completed.incrementAndGet();
                    progress.progress(done, total, "Processed share " + done + " of " + total);
                  }
                } finally {
                  inFlight.release();
                }
              }
            });
          });
    } finally {
      pool.shutdown();
      try {
        if (!pool.awaitTermination(60, TimeUnit.MINUTES)) {
          throw new IllegalStateException("simulation did not finish within an hour");
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("simulation interrupted", e);
      }
    }
    if (progress != null) progress.checkCancelled();
    if (!errors.isEmpty()) {
      log.warn(
          "Signal replay skipped {} shares, for example {}",
          errors.size(),
          errors.entrySet().iterator().next());
    }
  }
}
