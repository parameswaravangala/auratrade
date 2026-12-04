# Research pre-registration: Regime-Gated Pullback Reclaim (RGPR) v1

- Status: **Draft research proposal — not approved, not implemented, not a live trading strategy.**
- Amendments: [amendment 1](2026-12-04-regime-gated-pullback-reclaim-amendment-1.md) (definitions and validation protocol).
- Proposed strategy ID: `regime-gated-pullback-reclaim`
- Proposed version: `1.0.0`
- Date: 2026-12-04
- Universe intent: long-only NSE cash equities; NIFTY 500 is the intended operating universe.
- Holding intent: 3–15 trading sessions.
- Research objective: test whether a selective pullback-continuation entry can produce a materially higher win rate without sacrificing positive net expectancy.
- The 90% win-rate request is an aspiration, **not** a pass criterion or a promised result.

## 1. Why this hypothesis

Existing AuraTrade research does not support simply increasing the Radar score or using a conventional breakout:

1. The discovery-tag study found pullback-continuation was the only tag to beat the all-eligible control on every reported measure, but its 20-session median excess was only +0.10%, gross of costs. It did not test a 3–15 session executable strategy.
2. Momentum-breakout v1 failed its out-of-sample gate: 31.3% win rate, negative expectancy, profit factor 0.86 and -31.3% drawdown.
3. Relative-strength v1/v2 showed that short holding periods and tight stops repeatedly cut off winners. The v2 result was rejected; its 30% out-of-sample win rate relied on a small set of long-held winners.
4. The next-day top-gainer research found that daily OHLCV features mostly predict movement/volatility, not direction. High-volatility names were also more likely to be top losers.
5. The NSE momentum research reviewed externally supports regime conditioning as a candidate risk filter, but does not establish a 90% win rate.

The hypothesis is therefore **buy a controlled pullback in an established, relatively strong uptrend after price confirms demand has returned**, and avoid taking those trades when the broad market regime is hostile.

## 2. Intended use and non-goals

- Long-only delivery / cash-equity swing trading.
- Signal evaluated after the completed daily close; entry no earlier than the next session.
- Intended holding period: 3–15 sessions.
- No intraday scalping, leverage, F&O, short selling or overnight prediction of the next day's top gainers.
- No fundamental, institutional-flow, news or sector factor is assumed available until a point-in-time data source is integrated and verified.
- No LLM-generated discretionary overrides. The initial strategy must be deterministic and auditable.

## 3. Universe and data rules

### Intended live universe
- NIFTY 500 constituents, EQ series only.
- Exclude stale, suspended, insufficient-history, corporate-action-uncertain and illiquid instruments using the existing AuraTrade screener guards.
- Retain the existing minimum average 20-session traded value guard of INR 1 crore for the first comparable run. Test a higher liquidity floor only as a separately preregistered robustness check.
- Never use today's NIFTY 500 constituents as the historical universe for a claimed survivorship-free backtest.

### Historical research constraint
The repository records that historical point-in-time NIFTY 500 membership and delisted shares are not available in the current free data set. Therefore:
- Use the repository's historically available eligible EQ universe for exploratory backtests, explicitly labelled survivorship-biased.
- Do not label that result a NIFTY 500 historical result.
- Run NIFTY 500 as a genuine prospective paper universe from the date constituent membership is captured each session.
- Require adjusted prices and corporate-action review consistent with ADR 0068. Dividend treatment must be disclosed.

### Required features
All features must be calculated using data available at the signal close only:
- OHLCV, EMA20/50/200, ATR(14), RSI(14), 5/20-session returns.
- 20-session average traded value and relative volume.
- 20-session high/low and 5-session swing low.
- NIFTY 50 close, EMA50, SMA200 and 20-session realized volatility.
- No future constituent membership, revised data, future corporate actions or next-session values may enter the signal.

## 4. Regime gate

A new long entry is allowed only when all are true at signal close:
1. NIFTY 50 close is above its 200-session SMA.
2. NIFTY 50 50-session EMA is above its 200-session SMA.
3. NIFTY 50 20-session realized volatility is not in the top decile of its trailing 2-year observations.

If any condition fails, the strategy holds cash and generates no new entries. Existing positions continue to follow their own stop/exit rules; the regime gate must not silently erase risk controls.

This is a hypothesis to test, not a claim that these thresholds are optimal.

## 5. Stock setup: trend + pullback + demand confirmation

A share is eligible only when all mandatory conditions are met:

### A. Established trend
- Close > EMA200.
- EMA50 > EMA200.
- EMA20 is not falling over the latest 3 completed sessions.
- 20-session return relative to NIFTY 50 is positive.

### B. Controlled pullback
- During the prior 3–7 sessions, price has retraced from a recent 20-session closing high.
- Pullback depth is between 0.5 and 1.5 ATR(14) from that high.
- The signal close is not below EMA50.
- The pullback has not breached the prior 5-session swing low by more than 0.25 ATR.

### C. Demand-return confirmation
On the signal session:
- Close > previous close.
- Close is in the upper 30% of the day's high-low range.
- Volume is at least 1.1x its prior 20-session average.
- RSI(14) is between 40 and 60.
- Exclude abnormal one-session moves and unresolved corporate-action dates.

The pullback-volume contraction idea may be recorded as an explanatory feature, but is not mandatory in v1 until its data definition and incremental value are tested.

## 6. Entry and execution

- Signal is formed after the daily close.
- Place a simulated buy-stop at 0.1% above the signal day's high for the next session only.
- Cancel if not triggered that session.
- Do not chase: reject an entry if the opening/trigger price is more than 0.75% above the signal high.
- Entry fill must include configurable slippage and actual delivery costs.
- If a daily bar touches both stop and target and intraday ordering is unknown, count the stop first.
- No same-session signal-close fill.

## 7. Initial exit hypothesis

The first test uses one fixed, fully specified exit model:
- Initial stop: 1.0 ATR(14) below the actual entry price, fixed at entry.
- Profit target: +0.75R, where R is the initial entry-to-stop risk.
- Time exit: close at the end of session 15 if neither stop nor target has executed.
- Early invalidation: exit at the next available open after two consecutive closes below EMA20.
- Gap through stop: fill at the next available open, with slippage; never assume a fill at the stop price when the market opens through it.
- No trailing stop, scale-out, breakeven stop or discretionary override in v1.

The 0.75R target is deliberately a high-hit-rate hypothesis. It can create an attractive win percentage while remaining fragile to gap losses and costs; it must pass net expectancy and tail-loss checks. The target/stop ratio is not evidence of a 90% win rate.

## 8. Portfolio risk controls

Initial paper configuration:
- Capital reference: INR 10 lakh.
- Risk per trade: 0.25% of current equity.
- Maximum simultaneous positions: 5.
- Maximum aggregate open risk: 1.25% of equity.
- Maximum gross deployed capital: 50% of equity.
- One open position per instrument; no duplicate re-entry while a position is open.
- Maximum two positions per sector only after reliable point-in-time sector mapping is available; until then report sector concentration and do not fabricate classifications.
- No leverage or F&O.
- Halt new entries after a 1.5% daily equity loss or 3% weekly equity loss; resume only under a documented reset rule.
- Size by the smaller of risk-based quantity and capital-cap quantity; round down to whole shares.

## 9. Controlled experiment plan

Do not brute-force every indicator permutation and then publish the best result. Use a small, preregistered grid to reduce data snooping.

### Stage 1 — Entry ablations
Compare, one at a time:
1. Trend gate only.
2. Trend + relative strength.
3. Trend + pullback.
4. Trend + pullback + demand confirmation (full hypothesis).

This identifies whether each layer adds incremental information.

### Stage 2 — Small exit sensitivity grid
After the entry definition is frozen, test:
- Target: 0.50R, 0.75R, 1.00R.
- Stop: 1.00 ATR or 1.25 ATR.
- Time exit: 10 or 15 sessions.

This is a bounded 12-cell grid. Report every cell, including failures. Do not select and report only the best cell.

### Stage 3 — Market regime robustness
Report results separately for:
- Bull / low-volatility.
- Bull / high-volatility.
- Sideways.
- Bear / high-volatility.

Do not infer regime from future returns. Regime labels must use only information available at the time.

### Stage 4 — Execution robustness
Repeat with:
- Zero-cost diagnostic (not a decision metric).
- Actual Zerodha delivery cost model.
- Slippage 5, 10 and 20 bps per side.
- Conservative gap-through-stop handling.
- No fills when price/volume data is stale or incomplete.

## 10. Validation protocol

The 2019–2026 history has already been examined for related strategies. It is **not an untouched validation set** for this new hypothesis.

Use historical results only for debugging and exploratory rejection. Do not claim that a parameter selected on this history is independently validated.

Before any performance claim:
1. Freeze this specification and code hash.
2. Run chronological walk-forward evaluation with all preprocessing fitted only on prior data.
3. Use purged/embargoed splits where overlapping holding periods could leak labels.
4. Record every attempted configuration and failed run.
5. Apply multiple-testing correction / Deflated Sharpe Ratio or an equivalent documented procedure.
6. Preserve a final forward paper period that is not used to tune rules.
7. Compare with cash, NIFTY 50 and the existing relative-strength-leaders screen under identical dates, costs and portfolio constraints.

## 11. Acceptance criteria

The requested 90% win rate is not a pass condition. A 90% historical hit rate can be manufactured by using a tiny target and accepting rare catastrophic losses.

A candidate can be considered for extended paper testing only if all are met on genuinely unseen forward data:
- At least 200 closed trades; if the strategy cannot produce this sample, report insufficient evidence rather than lowering the threshold.
- Net win rate target >= 70%, with confidence interval and sample size reported. 90% remains an aspirational stretch, not a promise.
- Positive net expectancy per trade and positive median net trade.
- Profit factor >= 1.30 after all costs.
- Expectancy remains positive after excluding the five best trades.
- Maximum peak-to-trough equity drawdown <= 10% in the paper portfolio.
- No single stock, sector or market regime accounts for most profits.
- No material divergence between assumed and observed fills.
- No unresolved data-quality or corporate-action issue affecting the sample.

Failure of any criterion means reject or continue research; never loosen a threshold after seeing the result.

## 12. Required report

For every run, publish:
- Trade count, win rate, Wilson 95% confidence interval.
- Average/median winner, average/median loser, payoff ratio and expectancy in R.
- Profit factor, net P&L, CAGR, volatility, Sharpe, Sortino, max drawdown and recovery time.
- MAE/MFE distribution and gap-loss tail.
- Results by year, regime, sector, liquidity decile and holding-period bucket.
- Costs, slippage, turnover, exposure and capital utilization.
- Top-5-winner contribution and results excluding top 5 / top 10 winners.
- Baseline comparisons under identical assumptions.
- Exact data source, as-of timestamp, missing data and caveats.

## 13. Known repository blockers

- ADR 0068 documents missing delisted equities and unresolved corporate-action limitations. These must remain visible in every report.
- The current discovery scorer explicitly marks fundamentals, institutional flows, company/sector news, event reaction and sector-relative strength unavailable.
- Current portfolio simulator uses daily bars and has no partial fills or intraday event ordering. It assumes a bar-level stop model; the new strategy must not overstate execution precision.
- The existing discovery-tag backtest is gross of costs and has overlapping samples; it cannot validate this executable strategy.
- Current historical data cannot honestly reproduce point-in-time NIFTY 500 membership. A prospective NIFTY 500 paper test is required.

## 14. Decision

This document defines a **testable research hypothesis**, not an approved strategy. No production code, paper-account assignment or real-money order path should be enabled until the specification is approved, implementation is reviewed, and the gate/forward-test evidence meets the criteria above.
