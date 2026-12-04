package com.auratrade.backtest;

import static org.assertj.core.api.Assertions.assertThat;

import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.selection.Selection;
import com.auratrade.strategy.Strategy;
import com.auratrade.strategy.StrategyContext;
import com.auratrade.strategy.StrategyEvaluation;
import com.auratrade.strategy.StrategyEvaluator;
import com.auratrade.strategy.StrategyVersion;
import com.auratrade.strategy.builtin.High52wMomentum;
import com.auratrade.strategy.builtin.MomentumBreakout;
import com.auratrade.strategy.builtin.Pullback20Ema;
import com.auratrade.strategy.builtin.RelativeStrength;
import com.auratrade.strategy.builtin.RelativeStrengthV2;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Golden regression evidence for the five built-in strategies (ADR 0086, Issue #157, slice 1).
 *
 * <p>Runs a fixed, made-up universe through the pure paths the application uses and compares a
 * diagnostic text record, line by line, with {@code src/test/resources/golden/strategy-golden.txt}:
 *
 * <ol>
 *   <li>every strategy's evaluation on sampled sessions, through {@link StrategyEvaluator}: status,
 *       score, the required conditions that blocked it, every condition with its id, whether it is
 *       required, outcome, measured value, threshold and description, the trade plan and the
 *       explanation;
 *   <li>the selection ranking through {@link Selection#rank}, with no strategy approved (the real
 *       configuration today) and with all approved (to exercise ordering and the shortlist);
 *   <li>the gate path for every grid setting: signals ({@link StrategyReplay}, the gate's top-15
 *       per session), the portfolio simulation ({@link PlanPortfolioSimulator}, the gate's
 *       portfolio and costs) and the gate report ({@link GateEvaluator}), or why it has none.
 * </ol>
 *
 * <p>This is CI regression evidence on synthetic data. It is not proof of parity on real market
 * data. Two simplifications against {@link GateRunService#run}: the screener's share guards are not
 * applied (they need the database), and sessions are the synthetic weekdays, not the NSE calendar.
 *
 * <p>Evaluations, rankings, simulation outcomes and gate reports are recorded in full. Signals and
 * trades are recorded as a SHA-256 per grid setting plus the first {@value #SAMPLE} lines of the
 * default setting, to keep the file small; rerun with {@code -Dgolden.update=true} to see the
 * difference in detail.
 *
 * <p>To regenerate after an intended behaviour change, run with {@code -Dgolden.update=true} and
 * review the diff in the pull request.
 */
class StrategyGoldenTest {

  static final Path GOLDEN = Path.of("src/test/resources/golden/strategy-golden.txt");
  static final String BEGIN = "=====GOLDEN-BEGIN=====";
  static final String END = "=====GOLDEN-END=====";

  private static final LocalDate START = LocalDate.of(2019, 1, 1);
  private static final int SESSIONS = 700;
  private static final int SHARES = 24;
  private static final long SEED = 20261205L;

  /** Full lines kept for the default setting's first signals and trades; the rest are hashed. */
  private static final int SAMPLE = 5;

  private static final List<Strategy> STRATEGIES =
      List.of(
          new MomentumBreakout(),
          new Pullback20Ema(),
          new RelativeStrength(),
          new High52wMomentum(),
          new RelativeStrengthV2());

  @Test
  void builtInStrategiesProduceTheRecordedOutputs() throws IOException {
    List<String> actual = record();
    if (Boolean.getBoolean("golden.update")) {
      Files.createDirectories(GOLDEN.getParent());
      Files.write(GOLDEN, actual, StandardCharsets.UTF_8);
    }
    if (!Files.exists(GOLDEN)) {
      // First run on unchanged code where the build cannot write back (CI): print the record
      // between markers so it can be committed as the golden file, then fail.
      System.out.println(BEGIN);
      actual.forEach(System.out::println);
      System.out.println(END);
    }
    assertThat(Files.exists(GOLDEN))
        .as("golden file missing; generate it with -Dgolden.update=true on unchanged code")
        .isTrue();
    List<String> expected = Files.readAllLines(GOLDEN, StandardCharsets.UTF_8);
    for (int i = 0; i < Math.min(expected.size(), actual.size()); i++) {
      assertThat(actual.get(i)).as("golden line " + (i + 1)).isEqualTo(expected.get(i));
    }
    assertThat(actual).as("golden line count").hasSameSizeAs(expected);
  }

  /** The diagnostic record, one fact per line. */
  static List<String> record() {
    List<LocalDate> dates = weekdays(START, SESSIONS);
    Series bench = benchmark(dates);
    List<Series> universe = universe(dates);
    List<String> out = new ArrayList<>();
    out.add(
        "# Golden record: "
            + SHARES
            + " synthetic shares, "
            + SESSIONS
            + " sessions, seed "
            + SEED);

    // 1. Evaluations on sampled sessions.
    List<LocalDate> sampled = new ArrayList<>();
    for (int i = SESSIONS - 1; i >= SESSIONS - 200; i -= 40) {
      sampled.add(dates.get(i));
    }
    Map<LocalDate, List<Selection.ShareEvaluations>> bySession = new LinkedHashMap<>();
    for (LocalDate asOf : sampled) {
      List<Selection.ShareEvaluations> shares = new ArrayList<>();
      for (Series share : universe) {
        Series window = upTo(share, asOf);
        Optional<Series> b = Optional.of(upTo(bench, asOf));
        List<StrategyEvaluation> evaluations = new ArrayList<>();
        for (Strategy s : STRATEGIES) {
          StrategyVersion v = StrategyVersion.defaults(s, s.version());
          StrategyEvaluation e =
              StrategyEvaluator.evaluate(s, v, window, new StrategyContext(asOf, b));
          evaluations.add(e);
          out.add(evalLine(e));
        }
        shares.add(
            new Selection.ShareEvaluations(
                share.instrumentId(), share.symbol(), share.name(), evaluations));
      }
      bySession.put(asOf, shares);
    }

    // 2. Selection ranking.
    Set<String> all = STRATEGIES.stream().map(Strategy::id).collect(Collectors.toSet());
    for (var entry : bySession.entrySet()) {
      out.add(
          "selection none-approved "
              + entry.getKey()
              + " "
              + describe(
                  Selection.rank(entry.getValue(), Selection.MAX_SHORTLIST, Map.of(), Set.of())));
      out.add(
          "selection all-approved "
              + entry.getKey()
              + " "
              + describe(Selection.rank(entry.getValue(), Selection.MAX_SHORTLIST, Map.of(), all)));
    }

    // 3. The gate path, per strategy and grid setting.
    Map<LocalDate, Integer> benchIndex = StrategyReplay.indexOf(bench);
    Set<LocalDate> dateSet = new HashSet<>(dates);
    Map<Long, List<com.auratrade.strategy.PlanExecutor.Bar>> bars = new HashMap<>();
    universe.forEach(s -> bars.put(s.instrumentId(), GateRunService.bars(s)));
    var portfolio = GateRunService.portfolio();
    var settings =
        new PlanPortfolioSimulator.Settings(
            portfolio.capital(),
            portfolio.maxPositions(),
            portfolio.riskPerTrade(),
            portfolio.maxPosition(),
            portfolio.slippageBps(),
            CostModel.zerodhaDelivery());
    LocalDate oosStart = dates.get(SESSIONS / 2);
    for (Strategy strategy : STRATEGIES) {
      List<GateGrids.Setting> grid = GateGrids.forStrategy(strategy.id());
      List<GateGrids.SignalKey> keys = grid.stream().map(GateGrids::signalKey).distinct().toList();
      List<StrategyVersion> versions = new ArrayList<>();
      for (GateGrids.SignalKey key : keys) {
        Map<String, BigDecimal> values = new TreeMap<>();
        key.params().forEach((name, text) -> values.put(name, new BigDecimal(text)));
        versions.add(StrategyVersion.of(strategy, strategy.version(), values));
      }
      List<List<PlanPortfolioSimulator.Signal>> perKey = new ArrayList<>();
      versions.forEach(v -> perKey.add(new ArrayList<>()));
      for (Series share : universe) {
        List<List<PlanPortfolioSimulator.Signal>> found =
            StrategyReplay.signalsForAll(
                share, bench, benchIndex, versions, strategy, dateSet, (w, d, n) -> null);
        for (int k = 0; k < keys.size(); k++) {
          perKey.get(k).addAll(found.get(k));
        }
      }
      List<GateEvaluator.SettingResult> results = new ArrayList<>();
      for (GateGrids.Setting setting : grid) {
        int k = keys.indexOf(GateGrids.signalKey(setting));
        List<PlanPortfolioSimulator.Signal> signals =
            GateRunService.keepTop(perKey.get(k)).values().stream()
                .flatMap(List::stream)
                .map(s -> withHold(s, setting.maxHold()))
                .sorted(java.util.Comparator.comparing(PlanPortfolioSimulator.Signal::date))
                .toList();
        out.add("gate signals " + strategy.id() + " " + setting.id() + " count=" + signals.size());
        boolean isDefault = setting.id().equals(GateGrids.defaultSettingId(strategy.id()));
        List<String> signalLines = new ArrayList<>();
        for (PlanPortfolioSimulator.Signal s : signals) {
          signalLines.add(signalLine(setting.id(), s));
        }
        out.add("gate signals-sha256 " + setting.id() + " " + sha256(signalLines));
        if (isDefault) {
          out.addAll(signalLines.subList(0, Math.min(SAMPLE, signalLines.size())));
        }
        PlanPortfolioSimulator.Outcome outcome =
            PlanPortfolioSimulator.run(dates, bars, signals, settings);
        out.add(
            "gate outcome "
                + setting.id()
                + " trades="
                + outcome.trades().size()
                + " rejected="
                + outcome.rejected()
                + " openAtEnd="
                + outcome.openAtEnd()
                + " finalEquity="
                + outcome.finalEquity()
                + " costs="
                + outcome.totalCosts());
        List<String> tradeLines = new ArrayList<>();
        outcome.trades().forEach(t -> tradeLines.add("gate trade " + setting.id() + " " + t));
        out.add("gate trades-sha256 " + setting.id() + " " + sha256(tradeLines));
        if (isDefault) {
          out.addAll(tradeLines.subList(0, Math.min(SAMPLE, tradeLines.size())));
        }
        results.add(
            new GateEvaluator.SettingResult(setting.id(), outcome.trades(), outcome.days()));
      }
      var input =
          new GateEvaluator.Input(
              strategy.id() + "@" + strategy.version(),
              oosStart,
              dates.get(dates.size() - 1),
              portfolio.capital(),
              results,
              GateGrids.defaultSettingId(strategy.id()),
              GateRunService.niftyCagr(bench, oosStart));
      try {
        out.add("gate report " + GateEvaluator.evaluate(input));
      } catch (IllegalArgumentException e) {
        out.add("gate report none: " + e.getMessage());
      }
    }
    return out;
  }

  /** The ranking without repeating every evaluation (those are recorded above). */
  static String describe(Selection.Result r) {
    return "evaluated="
        + r.evaluated()
        + " passing="
        + r.passing()
        + " skipped="
        + r.skipped()
        + " shortlist="
        + candidates(r.shortlist())
        + " almost="
        + candidates(r.almostQualified());
  }

  private static String candidates(List<Selection.Candidate> list) {
    return list.stream().map(StrategyGoldenTest::candidate).toList().toString();
  }

  private static String candidate(Selection.Candidate c) {
    return c.symbol() + ":" + c.bestScore() + ":" + c.combinedScore() + ":" + c.passedStrategies();
  }

  /**
   * One evaluation: status, score, the required-condition blockers, then every condition in full
   * (id, required, outcome, measured value, threshold, description), the plan and the explanation.
   * Fields are separated by {@code |} so free text cannot be confused with structure.
   */
  static String evalLine(StrategyEvaluation e) {
    StringBuilder b = new StringBuilder("eval ");
    b.append(e.strategyRef()).append(' ').append(e.symbol()).append(' ').append(e.asOf());
    b.append(' ').append(e.status()).append(" score=").append(e.score());
    b.append(" blockers=").append(e.blockers().stream().map(c -> c.id()).toList());
    b.append(" conds=[");
    for (int i = 0; i < e.conditions().size(); i++) {
      var c = e.conditions().get(i);
      if (i > 0) {
        b.append(", ");
      }
      b.append(c.id()).append("{required=").append(c.required());
      b.append("|outcome=").append(c.outcome());
      b.append("|value=").append(c.value().map(BigDecimal::toPlainString).orElse("-"));
      b.append("|threshold=").append(c.threshold());
      b.append("|description=").append(c.description()).append('}');
    }
    b.append("] plan=").append(e.plan().map(Object::toString).orElse("-"));
    b.append(" why=").append(e.explanation());
    return b.toString();
  }

  static String signalLine(String settingId, PlanPortfolioSimulator.Signal s) {
    return "gate signal "
        + settingId
        + " "
        + s.date()
        + " "
        + s.symbol()
        + " score="
        + s.score()
        + " plan="
        + s.plan();
  }

  static String sha256(List<String> lines) {
    try {
      var md = java.security.MessageDigest.getInstance("SHA-256");
      for (String l : lines) {
        md.update(l.getBytes(StandardCharsets.UTF_8));
        md.update((byte) '\n');
      }
      return java.util.HexFormat.of().formatHex(md.digest());
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static PlanPortfolioSimulator.Signal withHold(PlanPortfolioSimulator.Signal s, int hold) {
    return new PlanPortfolioSimulator.Signal(
        s.date(),
        s.instrumentId(),
        s.symbol(),
        StrategyReplay.withMaxHold(s.plan(), hold),
        s.score(),
        s.features());
  }

  static List<LocalDate> weekdays(LocalDate from, int n) {
    List<LocalDate> out = new ArrayList<>();
    LocalDate d = from;
    while (out.size() < n) {
      if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) {
        out.add(d);
      }
      d = d.plusDays(1);
    }
    return out;
  }

  /** A gently rising index with mild noise, so relative strength has something to beat. */
  static Series benchmark(List<LocalDate> dates) {
    Random r = new Random(SEED);
    List<Candle> candles = new ArrayList<>();
    double close = 10_000;
    for (LocalDate d : dates) {
      double open = close * (1 + (r.nextDouble() - 0.5) * 0.004);
      close = open * (1.0004 + (r.nextDouble() - 0.5) * 0.012);
      candles.add(bar(d, open, close, r, 1));
    }
    return new Series(1L, "NIFTY", "Nifty 50 (synthetic)", candles);
  }

  /**
   * Shares with different drifts and volatility, occasional volume spikes and pullbacks, so every
   * strategy sees passing, failing and partial setups.
   */
  static List<Series> universe(List<LocalDate> dates) {
    List<Series> out = new ArrayList<>();
    for (int s = 0; s < SHARES; s++) {
      Random r = new Random(SEED + 31L * (s + 1));
      double drift = -0.0006 + 0.0002 * s; // -0.06% to +0.40% a session
      double vol = 0.010 + 0.002 * (s % 5);
      List<Candle> candles = new ArrayList<>();
      double close = 100 + 20 * s;
      for (int i = 0; i < dates.size(); i++) {
        double cycle = Math.sin(i / (8.0 + s % 7)) * 0.004; // pullbacks and recoveries
        double open = close * (1 + (r.nextDouble() - 0.5) * 0.006);
        close = open * (1 + drift + cycle + (r.nextDouble() - 0.5) * 2 * vol);
        long volume = 200_000L + r.nextInt(300_000);
        if (r.nextDouble() < 0.06) {
          volume *= 3; // spike
        }
        candles.add(bar(dates.get(i), open, close, r, volume));
      }
      out.add(new Series(100L + s, String.format("SYN%02d", s), "Synthetic " + s, candles));
    }
    return out;
  }

  private static Candle bar(LocalDate d, double open, double close, Random r, long volume) {
    double high = Math.max(open, close) * (1 + r.nextDouble() * 0.008);
    double low = Math.min(open, close) * (1 - r.nextDouble() * 0.008);
    return Candle.daily(d, price(open), price(high), price(low), price(close), volume);
  }

  private static BigDecimal price(double v) {
    return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP);
  }

  static Series upTo(Series s, LocalDate asOf) {
    List<Candle> c = s.candles().stream().filter(x -> !x.tradingDate().isAfter(asOf)).toList();
    return new Series(s.instrumentId(), s.symbol(), s.name(), c);
  }
}
