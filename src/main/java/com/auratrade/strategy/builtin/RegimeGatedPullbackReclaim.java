package com.auratrade.strategy.builtin;

import com.auratrade.indicators.Indicators;
import com.auratrade.marketdata.Candle;
import com.auratrade.marketdata.CandleSeriesReader.Series;
import com.auratrade.strategy.ConditionResult;
import com.auratrade.strategy.DataRequirement;
import com.auratrade.strategy.HoldingHorizon;
import com.auratrade.strategy.Outcome;
import com.auratrade.strategy.ParameterSchema;
import com.auratrade.strategy.Parameters;
import com.auratrade.strategy.RegimePolicy;
import com.auratrade.strategy.Strategy;
import com.auratrade.strategy.StrategyContext;
import com.auratrade.strategy.StrategyDescriptor;
import com.auratrade.strategy.TradePlan;
import com.auratrade.strategy.TradePlan.Entry;
import com.auratrade.strategy.TradePlan.EntryType;
import com.auratrade.strategy.TradePlan.Invalidation;
import com.auratrade.strategy.TradePlan.Target;
import com.auratrade.strategy.TradePlan.TrailingRule;
import com.auratrade.strategy.UniverseScope;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Regime-Gated Pullback Reclaim v1 (pre-registration {@code
 * docs/research/2026-12-04-regime-gated-pullback-reclaim-preregistration.md}, definitions in
 * amendment 1). Buys a controlled pullback in an established, relatively strong uptrend once the
 * signal session shows demand returning, and only while the NIFTY 50 regime is benign.
 *
 * <p>Notation follows amendment 1: {@code t} is the signal session (the last candle), {@code t-k}
 * the candle {@code k} sessions before it. Every evaluation sees exactly {@value #LOOKBACK} candles
 * (amendment 1 section 2.1), so EMA values do not depend on how much history a caller had.
 *
 * <p>Research only. It is not in the selection registry, so it does not reach the scanner, the
 * stock page, strategy health or paper trading until the owner approves it.
 *
 * <p>Not decided here, by design: the screener guards (stale, history, liquidity, 40% move),
 * unresolved corporate actions (amendment 1 section 2.5.6, needs the adjustment table), and the
 * execution details that differ from {@code PlanExecutor} today (stop and target anchored to the
 * actual fill; exit after two closes below EMA20). The plan returned here carries the stop and
 * target at the trigger; the execution slice anchors them to the fill.
 */
public final class RegimeGatedPullbackReclaim implements Strategy {

  public static final String ID = "regime-gated-pullback-reclaim";

  /** Candles per evaluation, for the share and for NIFTY 50 (amendment 1 section 2.1). */
  public static final int LOOKBACK = 550;

  // Pre-registered thresholds. Fixed for v1: changing one is a new version.
  static final int ATR_PERIOD = 14;
  static final int RSI_PERIOD = 14;
  static final int RETURN_SESSIONS = 20;
  static final int HIGH_WINDOW = 20;
  static final int MIN_PULLBACK = 3;
  static final int MAX_PULLBACK = 7;
  static final int SWING_SESSIONS = 5;
  static final int EMA_SLOPE_SESSIONS = 3;
  static final int VOLUME_SESSIONS = 20;
  static final BigDecimal MIN_DEPTH_ATR = new BigDecimal("0.5");
  static final BigDecimal MAX_DEPTH_ATR = new BigDecimal("1.5");
  static final BigDecimal SWING_TOLERANCE_ATR = new BigDecimal("0.25");
  static final BigDecimal MIN_CLOSE_LOCATION = new BigDecimal("0.70");
  static final BigDecimal MIN_VOLUME_RATIO = new BigDecimal("1.1");
  static final BigDecimal MIN_RSI = new BigDecimal("40");
  static final BigDecimal MAX_RSI = new BigDecimal("60");
  static final BigDecimal MAX_MOVE_ATR = new BigDecimal("3");
  static final BigDecimal ENTRY_BUFFER = new BigDecimal("0.001");
  static final BigDecimal MAX_CHASE = new BigDecimal("0.0075");

  static final ParameterSchema SCHEMA =
      ParameterSchema.builder()
          .decimal("targetR", "Profit target in R (exit grid 0.50, 0.75, 1.00)", "0.5", "1", "0.75")
          .decimal(
              "stopAtrMultiple",
              "Initial stop: this many ATR(14) below entry (exit grid 1.00, 1.25)",
              "1",
              "1.25",
              "1")
          .integer("maxHold", "Time exit at the close of this session after entry", 10, 15, 15)
          .integer(
              "regimeGate",
              "NIFTY 50 market gate (1 on; 0 only for the regime diagnostic)",
              0,
              1,
              1)
          .integer("useRelativeStrength", "Relative return layer (0 only for ablation A1)", 0, 1, 1)
          .integer("usePullback", "Pullback layer (0 only for ablations A1, A2)", 0, 1, 1)
          .integer("useDemand", "Demand layer (0 only for ablations A1 to A3)", 0, 1, 1)
          .build();

  private static final MathContext MC = Indicators.MC;
  private static final BigDecimal HALF = new BigDecimal("50");

  @Override
  public String id() {
    return ID;
  }

  @Override
  public String version() {
    return "1.0.0";
  }

  @Override
  public String name() {
    return "Regime-gated pullback reclaim";
  }

  @Override
  public String description() {
    return "Buys a 0.5 to 1.5 ATR pullback in an uptrend that leads NIFTY 50, the day demand"
        + " returns (up close near the high on rising volume), only while NIFTY 50 is above its"
        + " 200-day average and not in its most volatile decile. Buy-stop above the signal high"
        + " for one session; fixed ATR stop, 0.75 R target, 15-session time exit.";
  }

  @Override
  public ParameterSchema parameterSchema() {
    return SCHEMA;
  }

  /** Required Slice 1 metadata; this research-only strategy keeps its regime gate internal. */
  @Override
  public StrategyDescriptor descriptor() {
    return StrategyDescriptor.swingDaily(
        UniverseScope.ALL_EQ,
        HoldingHorizon.sessions(1, 15),
        new RegimePolicy.Internal("regimeGate parameter in the research-only rules"));
  }

  @Override
  public Set<DataRequirement> requires() {
    return Set.of(DataRequirement.DAILY_CANDLES, DataRequirement.BENCHMARK);
  }

  @Override
  public int lookback(Parameters parameters) {
    return LOOKBACK;
  }

  @Override
  public Assessment assess(Series share, StrategyContext context, Parameters p) {
    List<Candle> all = share.candles();
    List<Candle> c = all.subList(Math.max(0, all.size() - LOOKBACK), all.size());
    List<BigDecimal> closes = c.stream().map(Candle::close).toList();
    List<BigDecimal> highs = c.stream().map(Candle::high).toList();
    List<BigDecimal> lows = c.stream().map(Candle::low).toList();
    int t = c.size() - 1;
    Candle signal = c.get(t);

    Optional<BigDecimal> atr = Indicators.atr(highs, lows, closes, ATR_PERIOD);
    Optional<BigDecimal> ema20 = Indicators.ema(closes, 20);
    Optional<BigDecimal> ema50 = Indicators.ema(closes, 50);
    Optional<BigDecimal> ema200 = Indicators.ema(closes, 200);
    Optional<Series> bench = benchmarkWindow(context);

    List<ConditionResult> conditions = new ArrayList<>();
    if (p.integer("regimeGate") == 1) {
      conditions.addAll(regimeConditions(bench));
    }

    // Trend (amendment 1 section 2.2).
    conditions.add(
        ConditionResult.check(
            "close_above_ema200",
            "Close above the 200-day EMA",
            ratioMinusOne(signal.close(), ema200),
            v -> v.signum() > 0,
            "close / EMA200 - 1 > 0"));
    conditions.add(
        ConditionResult.check(
            "ema50_above_ema200",
            "50-day EMA above the 200-day EMA",
            ema50.flatMap(e -> ratioMinusOne(e, ema200)),
            v -> v.signum() > 0,
            "EMA50 / EMA200 - 1 > 0"));
    Optional<BigDecimal> ema20Before =
        Indicators.ema(closes.subList(0, closes.size() - EMA_SLOPE_SESSIONS), 20);
    conditions.add(
        ConditionResult.check(
            "ema20_not_falling",
            "20-day EMA not lower than 3 sessions ago",
            ema20.flatMap(e -> ratioMinusOne(e, ema20Before)),
            v -> v.signum() >= 0,
            "EMA20(t) / EMA20(t-3) - 1 >= 0"));
    Optional<BigDecimal> relative = relativeReturn(c, bench);
    if (p.integer("useRelativeStrength") == 1) {
      conditions.add(
          ConditionResult.check(
              "relative_return_20",
              "20-session return ahead of NIFTY 50",
              relative,
              v -> v.signum() > 0,
              "share 20-session return - NIFTY 50's > 0"));
    }

    if (p.integer("usePullback") == 1) {
      conditions.addAll(pullbackConditions(closes, lows, signal, atr, ema50));
    }
    if (p.integer("useDemand") == 1) {
      conditions.addAll(demandConditions(c, closes, highs, lows, atr));
    }

    boolean pass =
        conditions.stream()
            .filter(ConditionResult::required)
            .allMatch(r -> r.outcome() == Outcome.PASS);
    Optional<TradePlan> plan = pass ? atr.map(a -> plan(signal, a, p)) : Optional.empty();
    if (pass && plan.isEmpty()) {
      pass = false;
    }
    return new Assessment(conditions, quality(relative), explain(conditions, pass), plan);
  }

  /** The NIFTY 50 market gate (amendment 1 section 2.4); UNKNOWN without a current benchmark. */
  static List<ConditionResult> regimeConditions(Optional<Series> bench) {
    Optional<RgprMarketGate.Reading> reading =
        bench.map(b -> RgprMarketGate.read(b.candles().stream().map(Candle::close).toList()));
    List<ConditionResult> out = new ArrayList<>();
    out.add(
        ConditionResult.check(
            "regime_nifty_above_sma200",
            "NIFTY 50 close above its 200-day SMA",
            reading.flatMap(RgprMarketGate.Reading::aboveSma200),
            v -> v.signum() > 0,
            "close / SMA200 - 1 > 0"));
    out.add(
        ConditionResult.check(
            "regime_nifty_ema50_above_sma200",
            "NIFTY 50 50-day EMA above its 200-day SMA",
            reading.flatMap(RgprMarketGate.Reading::ema50AboveSma200),
            v -> v.signum() > 0,
            "EMA50 / SMA200 - 1 > 0"));
    Optional<Boolean> topDecile = reading.flatMap(RgprMarketGate.Reading::volatilityTopDecile);
    out.add(
        ConditionResult.check(
            "regime_volatility_not_top_decile",
            "NIFTY 50 20-session volatility not in the top decile of the last 504 sessions",
            reading.flatMap(RgprMarketGate.Reading::volatilityRank),
            v -> !topDecile.orElseThrow(),
            "share of 504 observations below today's < 0.90"));
    return out;
  }

  /** Pullback (amendment 1 section 2.3). */
  static List<ConditionResult> pullbackConditions(
      List<BigDecimal> closes,
      List<BigDecimal> lows,
      Candle signal,
      Optional<BigDecimal> atr,
      Optional<BigDecimal> ema50) {
    int t = closes.size() - 1;
    // The latest highest close over t-20 .. t-1.
    int h = -1;
    BigDecimal high = null;
    for (int i = t - HIGH_WINDOW; i <= t - 1; i++) {
      if (i < 0) {
        continue;
      }
      if (high == null || closes.get(i).compareTo(high) >= 0) {
        high = closes.get(i);
        h = i;
      }
    }
    Optional<BigDecimal> length =
        h < 0 ? Optional.empty() : Optional.of(BigDecimal.valueOf((long) (t - 1) - h));
    Optional<BigDecimal> depth = Optional.empty();
    Optional<BigDecimal> swing = Optional.empty();
    Optional<BigDecimal> positiveAtr = atr.filter(a -> a.signum() > 0);
    if (h >= 0 && h <= t - 2 && positiveAtr.isPresent()) {
      BigDecimal a = positiveAtr.get();
      BigDecimal lowestClose = min(closes, h + 1, t - 1);
      depth = Optional.of(high.subtract(lowestClose).divide(a, MC));
      if (h - SWING_SESSIONS >= 0) {
        BigDecimal priorSwingLow = min(lows, h - SWING_SESSIONS, h - 1);
        BigDecimal pullbackLow = min(lows, h + 1, t);
        swing = Optional.of(pullbackLow.subtract(priorSwingLow).divide(a, MC));
      }
    }
    List<ConditionResult> out = new ArrayList<>();
    out.add(
        ConditionResult.check(
            "pullback_length",
            "Highest close of the last 20 sessions set 3 to 7 sessions before the signal session",
            length,
            v ->
                v.compareTo(BigDecimal.valueOf(MIN_PULLBACK)) >= 0
                    && v.compareTo(BigDecimal.valueOf(MAX_PULLBACK)) <= 0,
            "3 to 7 completed sessions after the high"));
    out.add(
        ConditionResult.check(
            "pullback_depth_atr",
            "Pullback depth from that high, in ATR(14)",
            depth,
            v -> v.compareTo(MIN_DEPTH_ATR) >= 0 && v.compareTo(MAX_DEPTH_ATR) <= 0,
            "0.5 to 1.5 ATR"));
    out.add(
        ConditionResult.check(
            "close_not_below_ema50",
            "Signal close not below the 50-day EMA",
            ratioMinusOne(signal.close(), ema50),
            v -> v.signum() >= 0,
            "close / EMA50 - 1 >= 0"));
    out.add(
        ConditionResult.check(
            "swing_low_held",
            "Pullback low not more than 0.25 ATR below the 5-session low before the high",
            swing,
            v -> v.compareTo(SWING_TOLERANCE_ATR.negate()) >= 0,
            "(pullback low - prior swing low) / ATR >= -0.25"));
    return out;
  }

  /** Demand confirmation and the abnormal-move exclusion (amendment 1 section 2.5). */
  static List<ConditionResult> demandConditions(
      List<Candle> c,
      List<BigDecimal> closes,
      List<BigDecimal> highs,
      List<BigDecimal> lows,
      Optional<BigDecimal> atr) {
    int t = c.size() - 1;
    Candle signal = c.get(t);
    BigDecimal prevClose = closes.get(t - 1);
    List<ConditionResult> out = new ArrayList<>();
    out.add(
        ConditionResult.check(
            "close_up",
            "Signal close above the previous close",
            ratioMinusOne(signal.close(), Optional.of(prevClose)),
            v -> v.signum() > 0,
            "close / previous close - 1 > 0"));

    BigDecimal range = signal.high().subtract(signal.low());
    String locationThreshold = ">= 0.70 of the day's range (a zero-range day fails)";
    if (range.signum() <= 0) {
      out.add(
          new ConditionResult(
              "close_location",
              "Close in the upper 30% of the day's range",
              true,
              Outcome.FAIL,
              Optional.empty(),
              locationThreshold));
    } else {
      out.add(
          ConditionResult.check(
              "close_location",
              "Close in the upper 30% of the day's range",
              Optional.of(signal.close().subtract(signal.low()).divide(range, MC)),
              v -> v.compareTo(MIN_CLOSE_LOCATION) >= 0,
              locationThreshold));
    }

    out.add(
        ConditionResult.check(
            "volume_ratio",
            "Volume at least 1.1 x its prior 20-session average",
            volumeRatio(c),
            v -> v.compareTo(MIN_VOLUME_RATIO) >= 0,
            ">= 1.1"));
    out.add(
        ConditionResult.check(
            "rsi14",
            "RSI(14) between 40 and 60",
            Indicators.rsi(closes, RSI_PERIOD),
            v -> v.compareTo(MIN_RSI) >= 0 && v.compareTo(MAX_RSI) <= 0,
            "40 to 60"));

    // |C_t / C_{t-1} - 1| against 3 x ATR14_{t-1} / C_{t-1}, as a multiple of that ATR.
    Optional<BigDecimal> atrBefore =
        Indicators.atr(highs.subList(0, t), lows.subList(0, t), closes.subList(0, t), ATR_PERIOD)
            .filter(a -> a.signum() > 0);
    Optional<BigDecimal> moveInAtr =
        prevClose.signum() <= 0
            ? Optional.empty()
            : atrBefore.map(a -> signal.close().subtract(prevClose).abs().divide(a, MC));
    out.add(
        ConditionResult.check(
            "move_not_abnormal",
            "Signal-session move not above 3 x the previous session's ATR(14)",
            moveInAtr,
            v -> v.compareTo(MAX_MOVE_ATR) <= 0,
            "|close - previous close| / ATR(t-1) <= 3"));
    return out;
  }

  /**
   * V_t / mean(V_{t-20} .. V_{t-1}). Empty with fewer than 21 candles or a zero average (amendment
   * 1 section 2.5.3).
   */
  static Optional<BigDecimal> volumeRatio(List<Candle> c) {
    int t = c.size() - 1;
    if (t < VOLUME_SESSIONS) {
      return Optional.empty();
    }
    long sum = 0;
    for (int i = t - VOLUME_SESSIONS; i <= t - 1; i++) {
      sum += c.get(i).volume();
    }
    if (sum <= 0) {
      return Optional.empty();
    }
    BigDecimal avg = BigDecimal.valueOf(sum).divide(BigDecimal.valueOf(VOLUME_SESSIONS), MC);
    return Optional.of(BigDecimal.valueOf(c.get(t).volume()).divide(avg, MC));
  }

  /**
   * Share's 20-session return minus NIFTY 50's over the same two dates (the share's candle at
   * {@code t} and {@code t-20}). Empty when the benchmark lacks either date.
   */
  static Optional<BigDecimal> relativeReturn(List<Candle> c, Optional<Series> bench) {
    int t = c.size() - 1;
    if (t < RETURN_SESSIONS || bench.isEmpty()) {
      return Optional.empty();
    }
    Map<LocalDate, BigDecimal> index = new HashMap<>();
    for (Candle b : bench.get().candles()) {
      index.put(b.tradingDate(), b.close());
    }
    BigDecimal nNow = index.get(c.get(t).tradingDate());
    BigDecimal nThen = index.get(c.get(t - RETURN_SESSIONS).tradingDate());
    BigDecimal sThen = c.get(t - RETURN_SESSIONS).close();
    if (nNow == null || nThen == null || nThen.signum() <= 0 || sThen.signum() <= 0) {
      return Optional.empty();
    }
    BigDecimal share = c.get(t).close().divide(sThen, MC).subtract(BigDecimal.ONE);
    BigDecimal nifty = nNow.divide(nThen, MC).subtract(BigDecimal.ONE);
    return Optional.of(share.subtract(nifty));
  }

  /**
   * The plan for the next session (amendment 1 sections 2.6, 2.7): buy-stop 0.1% above the signal
   * high, valid one session, no fill above 0.75% over the signal high. Stop and target are set here
   * from the trigger; the execution slice moves them to the actual fill.
   */
  static TradePlan plan(Candle signal, BigDecimal atr, Parameters p) {
    BigDecimal trigger = signal.high().multiply(BigDecimal.ONE.add(ENTRY_BUFFER), MC);
    BigDecimal maxPrice = signal.high().multiply(BigDecimal.ONE.add(MAX_CHASE), MC);
    BigDecimal multiple = p.decimal("stopAtrMultiple");
    BigDecimal stop = trigger.subtract(multiple.multiply(atr, MC));
    return new TradePlan(
        new Entry(EntryType.BUY_STOP, trigger, maxPrice, 1),
        stop,
        multiple.toPlainString() + " x ATR(14) below entry, fixed",
        List.of(new Target(p.decimal("targetR"), BigDecimal.ONE)),
        new TrailingRule.None(),
        new Invalidation.None(),
        p.integer("maxHold"));
  }

  /**
   * 0 to 100, strictly increasing in the relative return, so ranking by score is ranking by
   * relative return (amendment 1 section 2.8): 50 + 50 x r / (1 + |r|). 50 without a value.
   */
  static BigDecimal quality(Optional<BigDecimal> relative) {
    return relative
        .map(r -> HALF.add(HALF.multiply(r, MC).divide(BigDecimal.ONE.add(r.abs()), MC), MC))
        .orElse(HALF);
  }

  /** The benchmark window, only when it ends on the decision session. */
  private static Optional<Series> benchmarkWindow(StrategyContext context) {
    return context
        .benchmark()
        .filter(b -> !b.candles().isEmpty() && context.asOf().equals(b.lastDate()))
        .map(b -> {
          List<Candle> bc = b.candles();
          return new Series(
              b.instrumentId(),
              b.symbol(),
              b.name(),
              bc.subList(Math.max(0, bc.size() - LOOKBACK), bc.size()));
        });
  }

  private static Optional<BigDecimal> ratioMinusOne(BigDecimal a, Optional<BigDecimal> b) {
    return b.filter(v -> v.signum() > 0).map(v -> a.divide(v, MC).subtract(BigDecimal.ONE));
  }

  private static BigDecimal min(List<BigDecimal> values, int from, int to) {
    BigDecimal m = values.get(from);
    for (int i = from + 1; i <= to; i++) {
      m = m.min(values.get(i));
    }
    return m;
  }

  private static String explain(List<ConditionResult> conditions, boolean pass) {
    if (pass) {
      return "All " + conditions.size() + " conditions pass.";
    }
    String failed =
        conditions.stream()
            .filter(r -> r.required() && r.outcome() != Outcome.PASS)
            .map(r -> r.id() + " " + r.outcome().name().toLowerCase(java.util.Locale.ROOT))
            .collect(Collectors.joining(", "));
    return "Not a setup: " + failed + ".";
  }
}
