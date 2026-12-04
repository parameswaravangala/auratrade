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
import com.auratrade.strategy.TradePlan.TrailingRule;
import com.auratrade.strategy.UniverseScope;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Relative strength v2 (pre-registration {@code
 * docs/research/2026-12-03-relative-strength-v2-preregistration.md}). Selection and entry are v1's
 * ({@link RelativeStrength}, ADR 0046), run unchanged; only the exits differ, so a different gate
 * result can be attributed to them:
 *
 * <ul>
 *   <li>initial stop at the trigger less {@code stopAtrMultiple} x ATR(14), fixed on the signal day
 *       and never moved;
 *   <li>no target and no trailing stop;
 *   <li>widest stop 15% of the trigger ({@code maxStopDistance});
 *   <li>holding limit up to 120 sessions.
 * </ul>
 */
public final class RelativeStrengthV2 implements Strategy {

  public static final String ID = "relative-strength-v2";

  static final String STOP_DISTANCE = "stop_distance";

  static final ParameterSchema SCHEMA =
      ParameterSchema.builder()
          .decimal(
              "stopAtrMultiple",
              "Fixed stop: this many ATR(14) below the trigger, set on the signal day",
              "1.5",
              "4",
              "3")
          .decimal("entryBuffer", "Buy-stop trigger above the day's high", "0", "0.01", "0.001")
          .decimal("maxChase", "Highest fill allowed above the trigger", "0", "0.05", "0.02")
          .decimal(
              "maxStopDistance",
              "Widest acceptable stop, as a fraction of the trigger",
              "0.02",
              "0.15",
              "0.15")
          .integer("entryWindow", "Sessions a buy-stop stays valid", 1, 5, 3)
          .integer("maxHold", "Holding limit in sessions", 5, 120, 120)
          .integer("regimeFilter", "Block entries when NIFTY 50 is bearish (1 on, 0 off)", 0, 1, 0)
          .build();

  /** v1 parameters that v2 passes through unchanged: they decide selection and entry. */
  private static final List<String> SHARED = List.of("entryBuffer", "maxChase", "entryWindow");

  private static final int ATR_PERIOD = 14;
  private static final MathContext MC = MathContext.DECIMAL64;

  private final RelativeStrength v1 = new RelativeStrength();

  @Override
  public String id() {
    return ID;
  }

  @Override
  public String version() {
    return "2.0.0";
  }

  @Override
  public String name() {
    return "Relative strength v2";
  }

  @Override
  public String description() {
    return "Relative strength's selection and entry with a fixed stop a multiple of ATR(14) below"
        + " the trigger, no target, no trailing stop and a holding limit of up to 120 sessions.";
  }

  @Override
  public ParameterSchema parameterSchema() {
    return SCHEMA;
  }

  /**
   * Swing, daily, all shares; the regime is applied inside the rules by {@code regimeFilter} (ADR
   * 0048). Holding 60 to 120 sessions. Source: Pre-registration
   * docs/research/2026-12-03-relative-strength-v2-preregistration.md: the tested holding limits are
   * 60 and 120 sessions. The parameter schema allows 5 to 120, but 5 is a technical floor, not the
   * hypothesis. Flagged for the owner in PR: 60 to 120 sessions is closer to the POSITIONAL style
   * than to swing; kept SWING so this version stays runnable and unchanged (it is Rejected, ADR
   * 0086 does not support POSITIONAL yet).
   */
  private static final StrategyDescriptor DESCRIPTOR =
      StrategyDescriptor.swingDaily(
          UniverseScope.ALL_EQ,
          HoldingHorizon.sessions(60, 120),
          new RegimePolicy.Internal("regimeFilter parameter, ADR 0048"));

  @Override
  public StrategyDescriptor descriptor() {
    return DESCRIPTOR;
  }

  @Override
  public Set<DataRequirement> requires() {
    return v1.requires();
  }

  @Override
  public int lookback(Parameters p) {
    return v1.lookback(v1Parameters(p));
  }

  @Override
  public Assessment assess(Series share, StrategyContext context, Parameters p) {
    Assessment base = v1.assess(share, context, v1Parameters(p));
    List<Candle> candles = share.candles();
    BigDecimal trigger =
        candles
            .get(candles.size() - 1)
            .high()
            .multiply(BigDecimal.ONE.add(p.decimal("entryBuffer")), MC);
    Optional<BigDecimal> atr =
        Indicators.atr(
            candles.stream().map(Candle::high).toList(),
            candles.stream().map(Candle::low).toList(),
            candles.stream().map(Candle::close).toList(),
            ATR_PERIOD);
    Optional<BigDecimal> stop =
        atr.map(a -> trigger.subtract(p.decimal("stopAtrMultiple").multiply(a, MC)));
    Optional<BigDecimal> distance = stop.map(s -> trigger.subtract(s).divide(trigger, MC));
    BigDecimal maxStop = p.decimal("maxStopDistance");

    // v1's conditions in v1's order, with its structural stop check replaced by the ATR stop check.
    List<ConditionResult> conditions = new ArrayList<>();
    for (ConditionResult c : base.conditions()) {
      conditions.add(
          c.id().equals(STOP_DISTANCE)
              ? ConditionResult.check(
                  STOP_DISTANCE,
                  "ATR stop below the trigger, within the maximum",
                  distance,
                  v -> v.signum() > 0 && v.compareTo(maxStop) <= 0,
                  "0 < distance <= " + maxStop.toPlainString())
              : c);
    }
    boolean requiredPass =
        conditions.stream()
            .filter(ConditionResult::required)
            .allMatch(c -> c.outcome() == Outcome.PASS);
    Optional<TradePlan> plan =
        requiredPass ? Optional.of(plan(trigger, stop.orElseThrow(), p)) : Optional.empty();
    return new Assessment(conditions, base.quality(), base.explanation(), plan);
  }

  private static TradePlan plan(BigDecimal trigger, BigDecimal stop, Parameters p) {
    BigDecimal maxPrice = trigger.multiply(BigDecimal.ONE.add(p.decimal("maxChase")), MC);
    return new TradePlan(
        new Entry(EntryType.BUY_STOP, trigger, maxPrice, p.integer("entryWindow")),
        stop,
        p.decimal("stopAtrMultiple").toPlainString() + " x ATR(14) below the trigger, fixed",
        List.of(),
        new TrailingRule.None(),
        new Invalidation.None(),
        p.integer("maxHold"));
  }

  /**
   * v1 parameters for the selection: v2's entry values and regime filter, v1's defaults for the
   * rest. v1's stop, target, trail and holding limit do not reach v2's plan.
   */
  static Parameters v1Parameters(Parameters p) {
    Map<String, BigDecimal> values = new TreeMap<>(RelativeStrength.SCHEMA.defaults().asMap());
    for (String name : SHARED) {
      values.put(name, p.decimal(name));
    }
    values.put("regimeFilter", p.decimal("regimeFilter"));
    return RelativeStrength.SCHEMA.validate(values);
  }
}
