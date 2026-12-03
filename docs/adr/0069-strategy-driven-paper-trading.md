# ADR 0069: Strategy-driven paper trading with per-trade attribution

- Status: Accepted (owner decisions 2026-12-03: bracket exits, section 4)
- Date: 2026-12-02, accepted 2026-12-03
- Related: ADR 0005 (paper first), 0024 (paper trading), 0038 (strategy module), 0041 (plan
  portfolio simulation), 0051 (validation lifecycle), 0053 (paper signal evidence), 0063 (account
  binding), 0074 (shadow paper accounts)

## Context

Strategies (ADR 0038) produce a `TradePlan` for each passing share. The plan has an entry type with
a no-chase limit and a validity window, a stop and its reason, targets in R, a trailing rule, an
invalidation level and a holding limit. The strategy gate (`GateRunService`, `PlanPortfolioSimulator`)
validates the plans by running them through `PlanExecutor`. Daily selection (`StockSelectionService`)
ranks them.

Paper trading does not use any of this. `PaperTradingService` runs the account's legacy screen (ADR
0020, `paper_account.screen`) and makes its own trade:

- The stop is `close - atr_multiple x ATR(14)`. The strategy's stop is not used.
- Entry is always at the next open. There is no buy-stop entry and no no-chase limit.
- Exits happen only on a stop breach seen at the close or at the holding limit. There are no
  targets, no trailing stop and no invalidation exit.
- A SELL always closes the whole position, so partial exits are impossible.

ADR 0063 binds an approved lifecycle row to a paper account. It also says plainly that the binding
does not change what the account runs.

So paper results do not measure what the gate validated. The go-live criterion "close to the
backtest" (ADR 0024) cannot be judged for a strategy.

Attribution is also missing. `paper_order` and `paper_trade` carry no strategy id, no version and
no plan. The only link is indirect: `paper_trade.account_id` → `paper_account.screen` (a screen
name, not a strategy), or the lifecycle row bound to the account. A changed screen, a re-deployment,
or a shared account would make trades unattributable after the fact. The signal snapshot (ADR 0053)
stores generic features, with no strategy identity.

## Decision

### 1. One account runs one frozen strategy version

- A paper account is either a **screen account** (today's engine, unchanged) or a **strategy
  account**. The kind is stored explicitly on `paper_account` (`engine` = `SCREEN` or
  `STRATEGY`). It is never inferred from whether a lifecycle row happens to be bound.
- A strategy account proposes entries only while its bound lifecycle row (ADR 0063) is in
  `PAPER_TRADING`. In `PAUSED` or `RETIRED` it proposes no new entries, but open positions keep
  being managed by their own frozen plans.
- At deployment the lifecycle row freezes what will run:
  - the strategy id and version;
  - the exact parameter values of the gate's selected setting, including the holding limit.

  These are stored as columns and JSON on the lifecycle row, not re-derived from the validation
  result later. The version hash (ADR 0063) covers them.
- The run fails closed: the account processes nothing and the job reports the reason when any of
  these hold:
  - the strategy id is missing from `StrategyRegistry`;
  - the frozen parameters no longer validate against the strategy's `ParameterSchema`;
  - the hash does not match.
- Account settings that the plan now owns (`atr_multiple`, `max_hold_sessions`, `regime_filter`)
  are not used by strategy accounts. The API and UI show them as "set by strategy". The capital,
  position and risk limits (`initial_capital`, `max_positions`, `risk_per_trade`, `max_position`,
  `slippage_bps`) still come from the account.

### 2. Entries come from the strategy, sized like the gate

- For session D, the paper job runs `StrategyEvaluator` for the frozen version over the same
  universe and data as the gate. Only `PASSED` evaluations qualify. They are ranked by score with
  ties broken by symbol, and the same per-day cap applies as in the gate (currently
  `GateRunService.KEEP_PER_DAY`).
- Market-regime handling is whatever the strategy and its parameters declare. The account's
  `regime_filter` is not applied a second time.
- Quantity uses the same rule as `PlanPortfolioSimulator.sizeFor`: risk budget over
  `plan.riskPerShare()`, capped by `max_position` and by cash after costs. The rule is extracted to
  one shared pure function so the two cannot drift apart.
- Each BUY proposal stores the frozen plan as JSON, plus the evaluation: conditions, score and
  explanation. The person approving it sees exactly what will be run.

### 3. Positions are managed by `PlanExecutor`, not by paper-specific rules

- Paper fills and exits are produced by `PlanExecutor`. There is no second implementation.
- Each night, for every working entry and open position, the job calls
  `PlanExecutor.execute(plan, bars from signal to D, signalIndex)`. It books only events dated D
  that are not already booked. This is replay, not a stored state machine:
  - the executor is pure and never looks ahead, so replaying it is deterministic;
  - it heals missed runs the same way `JobRunner` does.
- Slippage and costs are applied to each fill exactly as `PlanPortfolioSimulator` does.
- Partial exits from targets are real. A position can be sold in parts, each part becomes its own
  `paper_trade` row, and the stop never widens (`TradePlan` contract).
- A position under corporate-action review (`CorporateActionGuard`, ADR 0024 amendment) books no
  exit until a person reconciles it, as today.

### 4. Approval: the entry approval covers the plan's exits (bracket)

ADR 0005 requires a human to approve every trade. With this ADR:

- **Entries.** A person approves each BUY before the open, as today. An approved BUY_STOP stays
  working for the plan's `validSessions` without new approvals. It is cancelled if not filled by
  then.
- **Exits.** Approving the entry also approves the exits the plan states: stop, gap through the
  stop, targets, trailing stop, invalidation and holding limit. They work as a bracket order and
  are simulated on daily bars exactly as the gate simulates them.
  - These exits can only reduce or close the position. Nothing the model or news says can add one.
  - A person can still close a position early by hand. That is booked with exit reason `MANUAL`.

This is the one point where this ADR changes ADR 0024. Under ADR 0024 each exit is proposed for the
next open and approved separately. That cannot reproduce intraday stops or targets, and it makes
paper systematically worse than the gate, as ADR 0024 notes. **The owner agreed on 2026-12-03.** The rejected fallback is in the alternatives below.

### 5. Every order and trade carries its strategy

A forward-only migration (the next free number when this lands; V24 is taken by ADR 0074) adds:

- `paper_order`:
  - `strategy_lifecycle_id`, `strategy_id`, `strategy_version_hash`;
  - `plan` (JSONB, frozen at proposal);
  - `evaluation` (JSONB);
  - `parent_order_id` (an exit points at its entry);
  - widened `reason` values, mirroring `PlanExecutor.ExitReason` plus `ENTRY`, `MANUAL` and the
    existing ones.
- `paper_position`: the same three attribution columns, the entry order id, the current (trailed)
  stop, and the remaining fraction.
- `paper_trade`: the same three attribution columns, the entry order id, and the fraction of the
  original quantity this row closed. Exit reasons match `PlanExecutor.ExitReason`.
- `paper_signal_snapshot`: `strategy_id` and `strategy_version_hash`.

The attribution columns are NOT NULL on strategy accounts, enforced by a CHECK against the engine.
On screen accounts they are null, and existing rows are unchanged. The question "which strategy
made this trade?" is then answered by a column on the trade itself, not by joining through account
configuration that can change.

### 6. Account 1 stays as it is

`relative-strength-1` has run the screen engine since session 2026-11-26 against its go-live
criteria. Switching it would invalidate that record. It stays a screen account and serves as the
baseline. Each strategy deployment gets its own new account, which is opened with its own go-live
criteria, written before it starts (ADR 0005).

## Alternatives considered

- **Tags only (attribution columns, keep the screen engine).** Cheap, but paper would still not run
  the validated plan, so the go-live comparison stays meaningless. Rejected as the end state. It is
  acceptable as slice 1 below.
- **Several strategies in one account.** Gives realistic capital competition, but cash and slots
  are shared, so one strategy's results depend on the others. The per-trade attribution in section
  5 keeps this possible later. Deferred.
- **Incremental position state machine instead of replay.** Less computation, but it is a second
  implementation of the exit rules beside `PlanExecutor`, and those are exactly the rules that must
  not drift. Rejected. Replaying about 10 positions over at most a few hundred bars a night is
  cheap.
- **Keep per-exit approval (ADR 0024 as is).** Every exit is proposed after the close and fills at
  the next open. It keeps the strictest reading of ADR 0005, but paper becomes a different strategy
  from the gated one. If chosen, the gate must also be re-run in a "next-open exits" mode, so that
  paper and backtest compare like with like. That means adding the mode to `PlanExecutor` and
  re-gating every strategy.

## Consequences

- Paper results for a strategy account measure the gated plan. The "close to the backtest"
  criterion becomes checkable. A nightly shadow replay of the same version over the paper period
  can report the gap.
- Every paper order and trade is attributable to a strategy id and an exact version hash, even
  after re-deployment.
- `PlanExecutor` and the sizing rule become shared production code for the backtest and paper, so
  changes to them need tests on both paths.
- The paper job does more work per night: a strategy evaluation over the universe, plus replays.
  Its time should be measured against the 20:15 IST slot. Not yet measured.
- More schema and UI surface: plan and evaluation shown at approval, partial exits, `MANUAL` exits.

## Implementation slices

1. Migration with the attribution columns and `engine`. Freeze the version and parameters on
   deployment. Screen accounts unchanged. Fail-closed checks.
2. Strategy entries: evaluator, ranking and cap, shared sizing, plan and evaluation stored on the
   BUY. Approval UI shows the plan.
3. Fills and exits by `PlanExecutor` replay, partial `paper_trade` rows, bracket semantics (after
   the owner's decision on section 4).
4. Shadow-replay report comparing paper with the gate for the same version and period.

## Resolved points (2026-12-03)

- Section 4: bracket exits (owner decision). Strategy accounts have no per-exit approval queue.
- Version label: each `Strategy` declares `version()` since #118; the gate, selection and this
  ADR use it.
- Universe: the same as the gate for the deployed version, today all active equity shares that pass
  the screener guard. A version gated on another universe must be paper traded on that one.
- Research-only forward tests without any approval are shadow accounts (ADR 0074), not strategy
  accounts. A strategy account is opened only for a version that passed its gate (ADR 0063); until
  one passes, this ADR has nothing to deploy.
