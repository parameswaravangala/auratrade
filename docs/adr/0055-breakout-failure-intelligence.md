# ADR 0055: Breakout Failure Intelligence and trade-level evidence

- Status: Accepted
- Date: 2026-12-01
- Scope: strategy validation diagnostics for daily-bar, long-only equity trades

## Context

Strategy-level win rate, expectancy and exit-reason cohorts do not explain why an individual breakout trade succeeded or failed. The earlier Failure Intelligence view exposed only a small best/worst sample and did not provide one inspectable evidence record for every out-of-sample closed trade.

The 52-week-high momentum validation produced 343 out-of-sample trades. We need to inspect every trade without using future information in the original signal assessment or changing the strategy parameters.

## Decision

Extend the existing `StrategyFailureAnalyzer` and `PlanPortfolioSimulator.TradeEvidence`. Do not introduce a second execution engine, alter signal generation, or optimize strategy parameters as part of the diagnostic.

The report exposes `allTrades`, ordered by signal date, symbol and entry date. Each trade record carries:

- Signal and execution identity: symbol, signal date, entry date, actual slippage-adjusted entry price, quantity and exit date.
- Original plan: entry type, trigger, maximum permitted entry price, planned stop, stop reason, planned risk per share and planned reward-to-risk.
- Realized risk: actual entry-to-stop distance in rupees and percent, and net realized R.
- Price path: maximum adverse excursion (MAE) and maximum favourable excursion (MFE), measured from actual entry fill using daily-bar lows/highs through the exit session.
- Exit evidence: final exit reason, invalidation rule/date/level/close, and final exit price.
- Post-exit behaviour: close-to-final-exit-fill returns at +1, +3, +5, +10 and +15 subsequent trading sessions, with missing-bar and insufficient-history statuses.
- Signal-time feature snapshot: version and as-of date, signal score, 20/60-session return, RSI(14), 20-session volume ratio, ATR percentage, distance from 52-week high, price extension versus SMA20/SMA50, NIFTY 20-session return, relative strength versus NIFTY, and NIFTY SMA200 regime.

The backend creates a factual, deterministic assessment from the recorded final exit reason and evidence. It describes stop exits, close-based invalidations, target exits and holding-limit exits. It is not a causal model and does not claim that RSI, volume, market regime or any other single feature caused an outcome.

## Measurement conventions and limitations

1. MAE/MFE are daily-OHLC estimates, not tick-accurate intraday paths. The entry and exit session high/low may have occurred before or after an intraday fill. The UI discloses this ambiguity.
2. Actual stop distance uses the slippage-adjusted entry fill minus the original planned stop. Planned risk per share remains separately available from the strategy plan.
3. Net realized R is net trade P&L after recorded buy/sell costs divided by actual initial risk capital (actual entry-to-stop risk multiplied by original quantity). It is undefined when initial risk is non-positive.
4. Post-exit returns use the final exit fill as the reference price and subsequent trading-session closes. They are descriptive only; a later recovery does not prove the exit was wrong.
5. Daily OHLC cannot establish the order in which a stop and target were touched within a bar. Existing execution semantics remain unchanged.
6. Corporate-action-adjusted historical prices are not yet available throughout the backtest pipeline. Corporate-action anomalies can distort MAE/MFE and post-exit returns and must be investigated before interpreting extreme observations.
7. This validation run has NIFTY benchmark/market-regime context, but does not yet have point-in-time sector breadth/rotation, FII/DII and promoter disclosures, fundamentals, or company news/regulatory events attached to each historical signal. These are explicitly reported as not captured; missing evidence is never treated as zero.

## UI

The existing Failure Intelligence panel includes a collapsed complete trade ledger, in addition to the existing summary cohorts and best/worst examples. The ledger displays signal-time features, planned and actual risk, MAE/MFE, net R, exit reason, rule-based assessment and post-exit returns for every closed OOS trade.

Legacy reports remain parseable: newly added fields are optional where older report payloads did not contain them, and `allTrades` defaults to an empty list.

## Validation

Unit tests cover stop-distance and realized-R calculations, entry/exit-session excursion inclusion, complete trade ordering, and factual assessments for stop and invalidation exits. CI additionally runs the full backend verification and UI format/lint/type-check/test/build pipeline.

## Consequences

- Strategy researchers can inspect all individual OOS trades rather than relying on aggregate metrics or a small sample.
- Evidence is separated into signal-time facts, trade-life observations, exit events and post-exit observations.
- The report supports hypotheses for further research but does not automatically change thresholds, approve a strategy, or deploy it to paper trading.
- Future sector, institutional, fundamental and news ingestion can be joined through the existing point-in-time context ledger without rewriting historical signal snapshots.
